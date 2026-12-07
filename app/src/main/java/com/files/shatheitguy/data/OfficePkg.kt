package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Package-level edits shared by the Word, Excel and PowerPoint editors: content types, relationships,
 * new part names, namespace declarations, and checks that run before anything is saved.
 * Every change goes into the [Pkg] overlay, never into the file.
 */
object OPkg {
    const val CT = "[Content_Types].xml"
    const val RelNs = "http://schemas.openxmlformats.org/package/2006/relationships"
    const val CtNs = "http://schemas.openxmlformats.org/package/2006/content-types"
    const val RNs = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    const val ANs = "http://schemas.openxmlformats.org/drawingml/2006/main"
    const val RelBase = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
    const val RelImage = RelBase + "image"

    fun dom(pkg: Pkg, part: String): Document? = runCatching { pkg.dom(part) }.getOrNull()

    fun putDom(pkg: Pkg, part: String, doc: Document) = pkg.put(part, Ox.serialize(doc))

    fun newDom(xml: String): Document = Ox.dom(xml.toByteArray(Charsets.UTF_8))

    // ---------- Content types ----------

    private fun ctDom(pkg: Pkg): Document =
        dom(pkg, CT) ?: newDom("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"$CtNs\"/>")

    fun ensureDefault(pkg: Pkg, ext: String, mime: String) {
        val d = ctDom(pkg)
        val root = d.documentElement
        if (root.kids("Default").any { it.a("Extension")?.equals(ext, ignoreCase = true) == true }) return
        val e = d.createElement(root.pfx + "Default")
        e.setAttribute("Extension", ext)
        e.setAttribute("ContentType", mime)
        // Defaults go before Overrides.
        val first = root.kids().firstOrNull { it.ln == "Override" }
        if (first != null) root.insertBefore(e, first) else root.appendChild(e)
        putDom(pkg, CT, d)
    }

    fun ensureOverride(pkg: Pkg, part: String, mime: String) {
        val d = ctDom(pkg)
        val root = d.documentElement
        val name = "/" + part.trimStart('/')
        root.kids("Override").firstOrNull { it.a("PartName")?.equals(name, ignoreCase = true) == true }?.let {
            if (it.getAttribute("ContentType") == mime) return
            it.setAttribute("ContentType", mime); putDom(pkg, CT, d); return
        }
        val e = d.createElement(root.pfx + "Override")
        e.setAttribute("PartName", name)
        e.setAttribute("ContentType", mime)
        root.appendChild(e)
        putDom(pkg, CT, d)
    }

    fun removeOverride(pkg: Pkg, part: String) {
        val d = dom(pkg, CT) ?: return
        val root = d.documentElement
        val name = "/" + part.trimStart('/')
        val hits = root.kids("Override").filter { it.a("PartName")?.equals(name, ignoreCase = true) == true }
        if (hits.isEmpty()) return
        hits.forEach { root.removeChild(it) }
        putDom(pkg, CT, d)
    }

    fun overrideOf(pkg: Pkg, part: String): String? {
        val root = dom(pkg, CT)?.documentElement ?: return null
        val name = "/" + part.trimStart('/')
        return root.kids("Override").firstOrNull { it.a("PartName")?.equals(name, ignoreCase = true) == true }?.a("ContentType")
    }

    // ---------- Relationships ----------

    fun relsDom(pkg: Pkg, part: String): Document =
        dom(pkg, Ox.relsPartOf(part)) ?: newDom("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"$RelNs\"/>")

    /** Adds a relationship from [fromPart] to [toPart] (a part name); returns its new id. */
    fun addRel(pkg: Pkg, fromPart: String, type: String, toPart: String): String {
        val d = relsDom(pkg, fromPart)
        val root = d.documentElement
        val used = root.kids("Relationship").mapNotNull { it.getAttribute("Id") }.toSet()
        var n = used.size + 1
        while ("rId$n" in used) n++
        val id = "rId$n"
        val e = d.createElement(root.pfx + "Relationship")
        e.setAttribute("Id", id)
        e.setAttribute("Type", type)
        e.setAttribute("Target", relTarget(fromPart, toPart))
        root.appendChild(e)
        putDom(pkg, Ox.relsPartOf(fromPart), d)
        return id
    }

    fun removeRel(pkg: Pkg, fromPart: String, id: String) {
        val d = dom(pkg, Ox.relsPartOf(fromPart)) ?: return
        val root = d.documentElement
        val hits = root.kids("Relationship").filter { it.getAttribute("Id") == id }
        if (hits.isEmpty()) return
        hits.forEach { root.removeChild(it) }
        putDom(pkg, Ox.relsPartOf(fromPart), d)
    }

    /** "ppt/slides/slide1.xml" → "ppt/media/image1.png" gives "../media/image1.png". */
    fun relTarget(fromPart: String, toPart: String): String {
        val from = fromPart.trimStart('/').split('/').dropLast(1)
        val to = toPart.trimStart('/').split('/')
        var k = 0
        while (k < from.size && k < to.size - 1 && from[k] == to[k]) k++
        return (List(from.size - k) { ".." } + to.drop(k)).joinToString("/")
    }

    /** A part name not used in the package: dir/base<N>.ext. */
    fun uniquePart(pkg: Pkg, dir: String, base: String, ext: String): String {
        val existing = pkg.partNames().map { it.lowercase() }.toHashSet()
        var n = 1
        val re = Regex("^" + Regex.escape("$dir/$base".lowercase()) + "(\\d+)\\.")
        for (e in existing) re.find(e)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it >= n) n = it + 1 }
        while (true) {
            val name = "$dir/$base$n.$ext"
            if (name.lowercase() !in existing && name !in pkg.claimed) { pkg.claimed.add(name); return name }
            n++
        }
    }

    // ---------- Namespaces ----------

    /** The prefix ("wp:") the root element binds to [uri]; declares [want] for it when missing. */
    fun ensureNs(root: Element, want: String, uri: String): String {
        val at = root.attributes
        for (i in 0 until at.length) {
            val n = at.item(i).nodeName
            if (n.startsWith("xmlns:") && at.item(i).nodeValue == uri) return n.removePrefix("xmlns:") + ":"
            if (n == "xmlns" && at.item(i).nodeValue == uri) return ""
        }
        var p = want
        var k = 1
        while (root.hasAttribute("xmlns:$p")) { p = want + k; k++ }
        root.setAttribute("xmlns:$p", uri)
        return "$p:"
    }

    fun nsPrefix(root: Element, uri: String): String? {
        val at = root.attributes
        for (i in 0 until at.length) {
            val n = at.item(i).nodeName
            if (n.startsWith("xmlns:") && at.item(i).nodeValue == uri) return n.removePrefix("xmlns:") + ":"
            if (n == "xmlns" && at.item(i).nodeValue == uri) return ""
        }
        return null
    }

    /** Puts a child into [parent] following the schema [order]; replaces any existing ones of that name. */
    fun setChild(parent: Element, local: String, order: List<String>, attrs: List<Pair<String, String>> = emptyList(), pfx: String = parent.pfx): Element {
        parent.kids(local).forEach { parent.removeChild(it) }
        val e = parent.ownerDocument.createElement(pfx + local)
        for ((k, v) in attrs) e.setAttribute(k, v)
        insertOrdered(parent, e, order)
        return e
    }

    fun insertOrdered(parent: Element, e: Element, order: List<String>) {
        val idx = order.indexOf(e.ln)
        val before = if (idx < 0) null else parent.kids().firstOrNull { val j = order.indexOf(it.ln); j > idx }
        if (before != null) parent.insertBefore(e, before) else parent.appendChild(e)
    }

    fun removeChild(parent: Element, local: String) { parent.kids(local).forEach { parent.removeChild(it) } }

    // ---------- Checks before saving ----------

    /** Throws when [bytes] isn't well-formed XML. */
    fun checkXml(name: String, bytes: ByteArray) {
        try {
            val p = Ox.pull(bytes.inputStream())
            while (p.next() != XmlPullParser.END_DOCUMENT) {}
        } catch (e: Exception) {
            throw IllegalStateException("Generated XML for $name isn't valid", e)
        }
    }

    /**
     * Before saving: every changed XML part is well-formed, every new part has a content type, and every
     * internal relationship in a changed .rels part points at a part that exists.
     */
    fun verify(pkg: Pkg, extra: Map<String, ByteArray> = emptyMap()) {
        val edits = pkg.overlaySnapshot()
        for ((k, v) in edits) if (v != null && (k.endsWith(".xml", true) || k.endsWith(".rels", true))) checkXml(k, v)
        for ((k, v) in extra) if (k.endsWith(".xml", true) || k.endsWith(".rels", true)) checkXml(k, v)
        val ct = dom(pkg, CT)?.documentElement ?: return
        val defaults = ct.kids("Default").mapNotNull { it.a("Extension")?.lowercase() }.toSet()
        val overrides = ct.kids("Override").mapNotNull { it.a("PartName")?.trimStart('/')?.lowercase() }.toSet()
        for ((k, v) in edits) {
            if (v == null || pkg.original(k) || k == CT) continue
            val ext = k.substringAfterLast('.', "").lowercase()
            if (k.lowercase() !in overrides && ext !in defaults) throw IllegalStateException("No content type for $k")
        }
        for ((k, v) in edits) {
            if (v == null || !k.endsWith(".rels", true)) continue
            val src = sourceOfRels(k)
            val root = runCatching { Ox.dom(v).documentElement }.getOrNull() ?: continue
            for (r in root.kids("Relationship")) {
                if (r.getAttribute("TargetMode") == "External") continue
                val t = Ox.resolve(src, r.getAttribute("Target"))
                if (!pkg.has(t)) throw IllegalStateException("Relationship ${r.getAttribute("Id")} in $k points at a missing part")
            }
        }
    }

    /** "ppt/slides/_rels/slide1.xml.rels" → "ppt/slides/slide1.xml"; "_rels/.rels" → "". */
    fun sourceOfRels(rels: String): String {
        val dir = rels.substringBeforeLast("_rels/", "")
        val name = rels.substringAfterLast('/').removeSuffix(".rels")
        return dir + name
    }
}

/** A picture picked from the device, ready to put into a document. */
class PickedImage(val bytes: ByteArray, val ext: String, val mime: String, val wPx: Int, val hPx: Int)

object OfficeImages {
    /** Reads a picture; anything other than a modest JPEG/PNG/GIF is re-encoded so Office can show it. */
    fun read(ctx: Context, uri: Uri): PickedImage? = runCatching {
        val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val mime = o.outMimeType ?: ""
        val keep = (mime == "image/jpeg" || mime == "image/png" || mime == "image/gif") && max(o.outWidth, o.outHeight) <= 4096 && raw.size < 12_000_000
        if (keep) {
            val ext = when (mime) { "image/png" -> "png"; "image/gif" -> "gif"; else -> "jpeg" }
            return PickedImage(raw, ext, mime, o.outWidth, o.outHeight)
        }
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > 2400) s *= 2
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val png = bmp.hasAlpha()
        val bos = ByteArrayOutputStream()
        bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, bos)
        val out = PickedImage(bos.toByteArray(), if (png) "png" else "jpeg", if (png) "image/png" else "image/jpeg", bmp.width, bmp.height)
        bmp.recycle()
        out
    }.getOrNull()
}
