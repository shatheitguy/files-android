package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.util.LruCache
import android.util.Xml
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min

/**
 * Shared bits for Word, Excel and PowerPoint files (Office Open XML): reading the zip package,
 * parsing and writing XML without losing anything, and saving back where the file came from.
 *
 * XML is always parsed WITHOUT namespace processing, so element and attribute names stay exactly
 * as written ("w:p", "xmlns:w", "r:id"). That way nothing is lost or renamed on save; lookups match
 * on the local part of a name.
 */
object Ox {
    fun local(name: String): String = name.substring(name.indexOf(':') + 1)
    fun prefix(name: String): String = name.indexOf(':').let { if (it < 0) "" else name.substring(0, it + 1) }

    /** Android's parser; plain JVM unit tests (where android.* is a stub) fall back to the XmlPull factory. */
    private fun newParser(): XmlPullParser =
        runCatching { Xml.newPullParser() }.getOrNull() ?: org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser()

    fun pull(input: InputStream): XmlPullParser = newParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(input, null)
    }

    fun dom(input: InputStream): Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder().parse(input)

    fun dom(bytes: ByteArray): Document = dom(bytes.inputStream())

    fun escText(s: String, out: Appendable) {
        for (ch in s) when (ch) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            else -> if (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') {} else out.append(ch)
        }
    }

    fun escAttr(s: String, out: Appendable) {
        for (ch in s) when (ch) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            '\n' -> out.append("&#10;")
            '\r' -> out.append("&#13;")
            '\t' -> out.append("&#9;")
            else -> if (ch.code < 0x20) {} else out.append(ch)
        }
    }

    const val Decl = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\r\n"

    /** Writes a DOM back out exactly as parsed: same names, same attributes, same whitespace. */
    fun serialize(doc: Document): ByteArray {
        val bos = ByteArrayOutputStream()
        val w = BufferedWriter(OutputStreamWriter(bos, Charsets.UTF_8))
        w.write(Decl)
        var n = doc.firstChild
        while (n != null) { writeNode(n, w); n = n.nextSibling }
        w.flush()
        return bos.toByteArray()
    }

    private fun writeNode(n: Node, w: Writer) {
        when (n.nodeType) {
            Node.ELEMENT_NODE -> {
                w.write("<"); w.write(n.nodeName)
                val at = n.attributes
                for (i in 0 until at.length) {
                    val a = at.item(i)
                    w.write(" "); w.write(a.nodeName); w.write("=\""); escAttr(a.nodeValue ?: "", w); w.write("\"")
                }
                var c = n.firstChild
                if (c == null) { w.write("/>"); return }
                w.write(">")
                while (c != null) { writeNode(c, w); c = c.nextSibling }
                w.write("</"); w.write(n.nodeName); w.write(">")
            }
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> escText(n.nodeValue ?: "", w)
            Node.COMMENT_NODE -> { w.write("<!--"); w.write(n.nodeValue ?: ""); w.write("-->") }
            Node.PROCESSING_INSTRUCTION_NODE -> {
                val pi = n as org.w3c.dom.ProcessingInstruction
                w.write("<?"); w.write(pi.target); w.write(" "); w.write(pi.data ?: ""); w.write("?>")
            }
            Node.ENTITY_REFERENCE_NODE -> { var c = n.firstChild; while (c != null) { writeNode(c, w); c = c.nextSibling } }
            else -> {}
        }
    }

    /** "word/document.xml" + "media/a.png" → "word/media/a.png"; handles "../" and absolute "/x". */
    fun resolve(basePart: String, target: String): String {
        val t = target.replace('\\', '/')
        if (t.startsWith("/")) return t.trimStart('/')
        val parts = ArrayList(basePart.split('/').dropLast(1))
        for (seg in t.split('/')) when (seg) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts.add(seg)
        }
        return parts.joinToString("/")
    }

    fun relsPartOf(part: String): String {
        val i = part.lastIndexOf('/')
        return if (i < 0) "_rels/$part.rels" else part.substring(0, i) + "/_rels/" + part.substring(i + 1) + ".rels"
    }

    data class Rel(val id: String, val type: String, val target: String, val external: Boolean)

    fun rels(pkg: Pkg, part: String): Map<String, Rel> {
        val bytes = pkg.bytes(relsPartOf(part)) ?: return emptyMap()
        val out = HashMap<String, Rel>()
        runCatching {
            val p = pull(bytes.inputStream())
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && local(p.name) == "Relationship") {
                    val id = p.getAttributeValue(null, "Id") ?: continue
                    val ext = p.getAttributeValue(null, "TargetMode") == "External"
                    val tgt = p.getAttributeValue(null, "Target") ?: ""
                    out[id] = Rel(id, p.getAttributeValue(null, "Type") ?: "", if (ext) tgt else resolve(part, tgt), ext)
                }
            }
        }
        return out
    }

    /** The main part of the package (word/document.xml, xl/workbook.xml, ppt/presentation.xml). */
    fun mainPart(pkg: Pkg, fallback: String): String =
        rels(pkg, "").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target?.takeIf { pkg.has(it) } ?: fallback

    /** Attribute by local name: exact name first ("val"), then any prefixed one ("w:val"). */
    fun attr(p: XmlPullParser, local: String): String? {
        var pref: String? = null
        for (i in 0 until p.attributeCount) {
            val n = p.getAttributeName(i)
            if (n == local) return p.getAttributeValue(i)
            if (pref == null && n.endsWith(":$local") && !n.startsWith("xmlns")) pref = p.getAttributeValue(i)
        }
        return pref
    }

    fun parseColor(hex: String?): Int? {
        if (hex == null) return null
        val h = hex.trim().removePrefix("#")
        return when (h.length) {
            6 -> h.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
            8 -> h.toLongOrNull(16)?.let { (0xFF000000 or (it and 0xFFFFFF)).toInt() }
            else -> null
        }
    }

    /** Theme colours by name (dk1, lt1, dk2, lt2, accent1..6, hlink, folHlink). */
    fun themeColors(pkg: Pkg, themePart: String?): Map<String, Int> {
        val out = HashMap<String, Int>()
        val bytes = themePart?.let { pkg.bytes(it) } ?: return defaultTheme
        runCatching {
            val p = pull(bytes.inputStream())
            var inScheme = false
            var cur: String? = null
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> {
                        val n = local(p.name)
                        if (n == "clrScheme") inScheme = true
                        else if (inScheme && cur == null && n != "srgbClr" && n != "sysClr") cur = n
                        else if (inScheme && cur != null) {
                            val c = if (n == "srgbClr") parseColor(attr(p, "val")) else if (n == "sysClr") parseColor(attr(p, "lastClr")) else null
                            if (c != null && cur !in out) out[cur!!] = c
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val n = local(p.name)
                        if (n == "clrScheme") inScheme = false else if (n == cur) cur = null
                    }
                }
            }
        }
        return if (out.isEmpty()) defaultTheme else defaultTheme + out
    }

    /** Theme fonts: (major/headings, minor/body) Latin typefaces. */
    fun themeFonts(pkg: Pkg, themePart: String?): Pair<String?, String?> {
        val bytes = themePart?.let { pkg.bytes(it) } ?: return null to null
        var major: String? = null; var minor: String? = null
        runCatching {
            val p = pull(bytes.inputStream())
            var cur = ""
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG) when (local(p.name)) {
                    "majorFont" -> cur = "major"
                    "minorFont" -> cur = "minor"
                    "latin" -> {
                        val t = attr(p, "typeface")?.takeIf { it.isNotBlank() }
                        if (cur == "major" && major == null) major = t
                        if (cur == "minor" && minor == null) minor = t
                    }
                } else if (p.eventType == XmlPullParser.END_TAG && local(p.name).let { it == "majorFont" || it == "minorFont" }) cur = ""
            }
        }
        return major to minor
    }

    val defaultTheme = mapOf(
        "dk1" to 0xFF000000.toInt(), "lt1" to 0xFFFFFFFF.toInt(), "dk2" to 0xFF44546A.toInt(), "lt2" to 0xFFE7E6E6.toInt(),
        "accent1" to 0xFF4472C4.toInt(), "accent2" to 0xFFED7D31.toInt(), "accent3" to 0xFFA5A5A5.toInt(),
        "accent4" to 0xFFFFC000.toInt(), "accent5" to 0xFF5B9BD5.toInt(), "accent6" to 0xFF70AD47.toInt(),
        "hlink" to 0xFF0563C1.toInt(), "folHlink" to 0xFF954F72.toInt(),
    )

    // Colour maths for theme tints / lumMod / lumOff.
    fun toHsl(c: Int): FloatArray {
        val r = ((c shr 16) and 0xFF) / 255f; val g = ((c shr 8) and 0xFF) / 255f; val b = (c and 0xFF) / 255f
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return floatArrayOf(0f, 0f, l)
        val d = mx - mn
        val s = if (l > 0.5f) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6
        return floatArrayOf(h, s, l)
    }

    fun fromHsl(h: Float, s: Float, l: Float): Int {
        fun hue(p: Float, q: Float, t0: Float): Float {
            var t = t0; if (t < 0) t += 1; if (t > 1) t -= 1
            return when { t < 1f / 6 -> p + (q - p) * 6 * t; t < 0.5f -> q; t < 2f / 3 -> p + (q - p) * (2f / 3 - t) * 6; else -> p }
        }
        val (r, g, b) = if (s == 0f) Triple(l, l, l) else {
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            Triple(hue(p, q, h + 1f / 3), hue(p, q, h), hue(p, q, h - 1f / 3))
        }
        fun c(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    fun lum(c: Int, mod: Float, off: Float): Int { val h = toHsl(c); return fromHsl(h[0], h[1], (h[2] * mod + off).coerceIn(0f, 1f)) }

    /** Excel-style tint: negative darkens, positive lightens. */
    fun tint(c: Int, t: Float): Int {
        if (t == 0f) return c
        val h = toHsl(c)
        val l = if (t < 0) h[2] * (1 + t) else h[2] * (1 - t) + t
        return fromHsl(h[0], h[1], l.coerceIn(0f, 1f))
    }
}

// DOM helpers (names compared by their local part).
val Node.ln: String get() = Ox.local(nodeName)
val Element.pfx: String get() = Ox.prefix(nodeName)

fun Element.kids(): List<Element> {
    val out = ArrayList<Element>()
    var n = firstChild
    while (n != null) { if (n is Element) out.add(n); n = n.nextSibling }
    return out
}

fun Element.kid(local: String): Element? {
    var n = firstChild
    while (n != null) { if (n is Element && n.ln == local) return n; n = n.nextSibling }
    return null
}

fun Element.kids(local: String): List<Element> = kids().filter { it.ln == local }

fun Element.path(vararg locals: String): Element? {
    var e: Element? = this
    for (l in locals) e = e?.kid(l) ?: return null
    return e
}

/** First descendant (depth-first) with this local name. */
fun Element.find(local: String): Element? {
    var n = firstChild
    while (n != null) {
        if (n is Element) { if (n.ln == local) return n; n.find(local)?.let { return it } }
        n = n.nextSibling
    }
    return null
}

fun Element.findAll(local: String, out: MutableList<Element> = ArrayList()): MutableList<Element> {
    var n = firstChild
    while (n != null) {
        if (n is Element) { if (n.ln == local) out.add(n); n.findAll(local, out) }
        n = n.nextSibling
    }
    return out
}

/** Attribute by local name: exact ("val") first, then prefixed ("w:val"). */
fun Element.a(local: String): String? {
    if (hasAttribute(local)) return getAttribute(local)
    val at = attributes
    for (i in 0 until at.length) {
        val n = at.item(i).nodeName
        if (n.endsWith(":$local") && !n.startsWith("xmlns")) return at.item(i).nodeValue
    }
    return null
}

/** A prefixed attribute only ("r:id"), never a plain "id". */
fun Element.ap(local: String): String? {
    val at = attributes
    for (i in 0 until at.length) {
        val n = at.item(i).nodeName
        if (n.endsWith(":$local") && !n.startsWith("xmlns")) return at.item(i).nodeValue
    }
    return null
}

fun Element.removeKids() { while (firstChild != null) removeChild(firstChild) }

/**
 * The zip package, opened once for reading. Parts changed or added while editing live in an
 * overlay ([put] / [delete]) that every read sees first; the zip itself is never written.
 */
class Pkg(val file: File) : Closeable {
    private val zip = ZipFile(file)
    private val names: Map<String, String> = HashMap<String, String>().apply {
        for (e in zip.entries()) put(e.name.trimStart('/').lowercase(), e.name)
    }

    /** Changed parts by zip entry name; a null value means the part is removed. */
    private val overlay = LinkedHashMap<String, ByteArray?>()

    private fun entry(name: String): ZipEntry? {
        val n = name.trimStart('/')
        return zip.getEntry(n) ?: names[n.lowercase()]?.let { zip.getEntry(it) }
    }

    /** The entry name as stored in the zip ("word/_rels/document.xml.rels"), or the name itself for a new part. */
    fun realName(name: String): String {
        val n = name.trimStart('/')
        if (zip.getEntry(n) != null) return n
        names[n.lowercase()]?.let { return it }
        synchronized(overlay) { overlay.keys.firstOrNull { it.equals(n, ignoreCase = true) }?.let { return it } }
        return n
    }

    /** True when the part was in the file as opened. */
    fun original(name: String) = entry(name) != null

    private fun over(name: String): Pair<Boolean, ByteArray?> = synchronized(overlay) {
        if (overlay.isEmpty()) return false to null
        val k = realName(name)
        if (overlay.containsKey(k)) true to overlay[k] else false to null
    }

    fun put(name: String, bytes: ByteArray) { synchronized(overlay) { overlay[realName(name)] = bytes } }
    fun delete(name: String) { synchronized(overlay) { overlay[realName(name)] = null } }

    /** A copy of the overlay, for undo. Byte arrays are never changed in place, so sharing them is safe. */
    fun overlaySnapshot(): Map<String, ByteArray?> = synchronized(overlay) { LinkedHashMap(overlay) }
    fun overlayRestore(m: Map<String, ByteArray?>) { synchronized(overlay) { overlay.clear(); overlay.putAll(m) } }

    /** Every changed, added or removed part, ready for [OfficeFiles.rezip]. */
    fun edits(): Map<String, ((OutputStream) -> Unit)?> = synchronized(overlay) {
        overlay.mapValues { (_, b) -> b?.let { OfficeFiles.bytesWriter(it) } }
    }

    fun has(name: String): Boolean { val (o, b) = over(name); return if (o) b != null else entry(name) != null }
    fun stream(name: String): InputStream? {
        val (o, b) = over(name)
        if (o) return b?.inputStream()
        return entry(name)?.let { zip.getInputStream(it) }
    }
    fun bytes(name: String): ByteArray? = stream(name)?.use { it.readBytes() }

    /** Part names handed out for new parts this session (never reused, even after undo). */
    val claimed = HashSet<String>()

    /** Names of all parts, overlay included. */
    fun partNames(): List<String> = synchronized(overlay) {
        val out = LinkedHashSet<String>()
        for (e in zip.entries()) if (!e.isDirectory) out.add(e.name)
        for ((k, v) in overlay) if (v == null) out.remove(k) else out.add(k)
        out.toList()
    }
    fun dom(name: String): Document? = stream(name)?.use { Ox.dom(it) }

    /** Decodes an image from the package, scaled down to about [maxPx] on its long side. */
    fun bitmap(name: String, maxPx: Int = 1600): Bitmap? = runCatching {
        val b = bytes(name) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
        BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()

    val images by lazy {
        object : LruCache<String, Bitmap>(40 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }

    override fun close() { runCatching { zip.close() } }
}

object OfficeFiles {
    val wordExt = setOf("docx", "docm", "dotx", "dotm")
    val excelExt = setOf("xlsx", "xlsm", "xltx", "xltm")
    val pptExt = setOf("pptx", "pptm", "ppsx", "ppsm", "potx", "potm")
    val legacyExt = setOf("doc", "xls", "ppt", "dot", "xlt", "pps", "pot")
    val allExt = wordExt + excelExt + pptExt + legacyExt

    fun mimeFor(ext: String): String = when (ext.lowercase()) {
        in wordExt -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        in excelExt -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        in pptExt -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "doc", "dot" -> "application/msword"
        "xls", "xlt" -> "application/vnd.ms-excel"
        "ppt", "pps", "pot" -> "application/vnd.ms-powerpoint"
        else -> "application/octet-stream"
    }

    fun extForMime(mime: String?): String? = when {
        mime == null -> null
        mime.contains("wordprocessingml") -> "docx"
        mime.contains("spreadsheetml") -> "xlsx"
        mime.contains("presentationml") -> "pptx"
        mime == "application/msword" -> "doc"
        mime == "application/vnd.ms-excel" -> "xls"
        mime == "application/vnd.ms-powerpoint" -> "ppt"
        else -> null
    }

    /** A local file to read: the file itself, or a private copy of what another app handed over. */
    fun local(ctx: Context, uri: Uri, path: String?, ext: String): File {
        if (path != null) File(path).let { if (it.canRead()) return it }
        val dir = File(ctx.cacheDir, "office").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60_000) it.delete() }
        val f = File(dir, "view-${System.nanoTime()}.$ext")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    /**
     * Writes a new package: every entry of [src] copied unchanged, except those in [replace]
     * (null removes the entry; new names are added at the end).
     */
    fun rezip(src: File, out: File, replace: Map<String, ((OutputStream) -> Unit)?>) {
        ZipFile(src).use { z ->
            ZipOutputStream(out.outputStream().buffered()).use { zo ->
                val done = HashSet<String>()
                for (e in z.entries()) {
                    if (!done.add(e.name)) continue
                    if (replace.containsKey(e.name)) {
                        val wr = replace[e.name] ?: continue
                        zo.putNextEntry(ZipEntry(e.name)); wr(zo); zo.closeEntry()
                    } else {
                        zo.putNextEntry(ZipEntry(e.name))
                        if (!e.isDirectory) z.getInputStream(e).use { it.copyTo(zo) }
                        zo.closeEntry()
                    }
                }
                for ((k, wr) in replace) if (wr != null && k !in done) {
                    zo.putNextEntry(ZipEntry(k)); wr(zo); zo.closeEntry()
                }
            }
        }
    }

    /**
     * Saves edits back where the file came from: in place for a local file, through the content
     * address for a file another app opened. If neither can be written, a copy goes to Downloads
     * and its path is returned.
     */
    fun save(ctx: Context, uri: Uri, path: String?, name: String, src: File, replace: Map<String, ((OutputStream) -> Unit)?>): String? {
        val dir = File(ctx.cacheDir, "office").apply { mkdirs() }
        val out = File(dir, "save-${System.nanoTime()}.${name.substringAfterLast('.', "zip")}")
        try {
            rezip(src, out, replace)
            if (path != null) {
                val f = File(path)
                if (f.canWrite() && runCatching { out.copyTo(f, overwrite = true) }.isSuccess) {
                    FileStore.get(ctx).scan(listOf(path))
                    FileStore.get(ctx).changed()
                    return null
                }
            } else {
                val ok = runCatching {
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { o -> out.inputStream().use { it.copyTo(o) } }
                }.isSuccess
                if (ok) return null
            }
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            val target = FileStore.get(ctx).uniqueTarget(dl, name)
            out.copyTo(target)
            FileStore.get(ctx).scan(listOf(target.absolutePath))
            FileStore.get(ctx).changed()
            return target.absolutePath
        } finally {
            out.delete()
        }
    }

    fun bytesWriter(b: ByteArray): (OutputStream) -> Unit = { it.write(b) }
}
