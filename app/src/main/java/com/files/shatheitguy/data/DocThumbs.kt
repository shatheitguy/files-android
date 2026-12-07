package com.files.shatheitguy.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.min

/**
 * Previews for documents. Office files often carry their own preview picture (docProps/thumbnail.*), which
 * is used when present; otherwise the first page of a Word file, the first rows of a sheet, the first slide's
 * text, or the first lines of a text file are drawn as a little page.
 */
object DocThumbs {
    private val ooxml = setOf("docx", "docm", "dotx", "xlsx", "xlsm", "xltx", "pptx", "pptm", "ppsx", "potx")
    /** OpenDocument files (LibreOffice, Google export…) carry a preview picture in Thumbnails/thumbnail.png. */
    private val odf = setOf("odt", "ods", "odp", "odg")
    private val plain = setOf("txt", "md", "log", "csv", "json", "xml", "kt", "kts", "java", "py", "js", "ts", "html", "css", "sh", "c", "cpp", "h", "yml", "yaml")

    fun canThumb(ext: String) = ext in ooxml || ext in odf || ext in plain

    fun make(f: File, ext: String, px: Int): Bitmap? {
        if (f.length() <= 0L) return null
        return when (ext) {
            in ooxml -> ZipFile(f).use { z ->
                embedded(z, px) ?: when {
                    ext.startsWith("doc") || ext == "dotx" -> page(px, title = null, lines = wordLines(z))
                    ext.startsWith("xl") -> sheet(px, sheetRows(z))
                    else -> slide(px, slideLines(z))
                }
            }
            in odf -> ZipFile(f).use { z -> embedded(z, px) }
            in plain -> {
                val text = f.inputStream().use { input ->
                    val buf = ByteArray(6000); val n = input.read(buf).coerceAtLeast(0); String(buf, 0, n, Charsets.UTF_8)
                }
                if (ext == "csv") sheet(px, text.lines().take(14).map { it.split(',', ';', '\t').take(6) })
                else page(px, title = null, lines = text.lines().take(40), mono = ext !in setOf("txt", "md", "log"))
            }
            else -> null
        }
    }

    // ---------- Reading ----------

    private fun embedded(z: ZipFile, px: Int): Bitmap? {
        val e = listOf("docProps/thumbnail.jpeg", "docProps/thumbnail.jpg", "docProps/thumbnail.png", "Thumbnails/thumbnail.png").firstNotNullOfOrNull { z.getEntry(it) } ?: return null
        val bytes = z.getInputStream(e).use { it.readBytes() }
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val k = px.toFloat() / maxOf(b.width, b.height)
        return if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
    }

    /** Text of each element named [para], joining the text inside [text] elements, up to [max] items. */
    private fun texts(z: ZipFile, part: String, para: String, text: String, max: Int): List<String> {
        val e = z.getEntry(part) ?: return emptyList()
        val out = ArrayList<String>()
        z.getInputStream(e).use { input ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, null)
            val sb = StringBuilder()
            var inText = false
            while (true) {
                when (p.next()) {
                    XmlPullParser.START_TAG -> if (p.name == text) inText = true
                    XmlPullParser.TEXT -> if (inText) sb.append(p.text)
                    XmlPullParser.END_TAG -> {
                        if (p.name == text) inText = false
                        if (p.name == para) { out += sb.toString(); sb.clear(); if (out.size >= max) return out }
                    }
                    XmlPullParser.END_DOCUMENT -> break
                }
            }
        }
        return out
    }

    private fun wordLines(z: ZipFile) = texts(z, "word/document.xml", "w:p", "w:t", 60)

    private fun slideLines(z: ZipFile) = texts(z, "ppt/slides/slide1.xml", "a:p", "a:t", 12).filter { it.isNotBlank() }

    private fun sheetRows(z: ZipFile): List<List<String>> {
        val shared = texts(z, "xl/sharedStrings.xml", "si", "t", 4000)
        val e = z.getEntry("xl/worksheets/sheet1.xml") ?: return emptyList()
        val rows = ArrayList<List<String>>()
        z.getInputStream(e).use { input ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, null)
            var row = ArrayList<String>()
            var type: String? = null
            var col = 0
            var inV = false
            var v = StringBuilder()
            while (true) {
                when (p.next()) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "row" -> row = ArrayList()
                        "c" -> {
                            type = p.getAttributeValue(null, "t")
                            val ref = p.getAttributeValue(null, "r") ?: ""
                            col = ref.takeWhile { it.isLetter() }.fold(0) { a, ch -> a * 26 + (ch.uppercaseChar() - 'A' + 1) } - 1
                            v = StringBuilder()
                        }
                        "v", "t" -> inV = true
                    }
                    XmlPullParser.TEXT -> if (inV) v.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "v", "t" -> inV = false
                        "c" -> if (col in 0 until 6) {
                            while (row.size < col) row.add("")
                            val raw = v.toString()
                            row.add(if (type == "s") shared.getOrNull(raw.toIntOrNull() ?: -1) ?: "" else raw)
                        }
                        "row" -> { rows += row; if (rows.size >= 14) return rows }
                    }
                    XmlPullParser.END_DOCUMENT -> break
                }
            }
        }
        return rows
    }

    // ---------- Drawing ----------

    private val ink = Color.rgb(40, 40, 44)
    private val faint = Color.rgb(205, 205, 212)

    /** A white page (A4 shape) with lines of text, the first in bold like a title. */
    private fun page(px: Int, title: String?, lines: List<String>, mono: Boolean = false): Bitmap {
        val h = px; val w = (px * 0.76f).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val pad = w * 0.1f
        val size = w / 17f
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = size; typeface = if (mono) Typeface.MONOSPACE else Typeface.SERIF }
        val head = Paint(body).apply { textSize = size * 1.5f; typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF, Typeface.BOLD) }
        var y = pad + head.textSize
        val all = (listOfNotNull(title) + lines).map { it.trim() }.dropWhile { it.isEmpty() }
        var first = !mono
        for (ln in all) {
            if (y > h - pad) break
            if (ln.isEmpty()) { y += size * 0.7f; continue }
            val paint = if (first) head else body
            first = false
            // Wrap words to the page width.
            var rest = ln
            while (rest.isNotEmpty() && y <= h - pad) {
                var n = paint.breakText(rest, true, w - pad * 2, null).coerceAtLeast(1)
                if (n < rest.length && !mono) { val sp = rest.lastIndexOf(' ', n); if (sp > 0) n = sp + 1 }
                c.drawText(rest.substring(0, n).trimEnd(), pad, y, paint)
                rest = rest.substring(n)
                y += paint.textSize * 1.35f
            }
            y += size * 0.25f
        }
        if (all.isEmpty()) {
            // An empty document still looks like a page.
            val gray = Paint().apply { color = faint }
            var yy = pad
            while (yy < h * 0.6f) { c.drawRect(pad, yy, w - pad * (if (yy > pad) 1f else 2f), yy + size * 0.45f, gray); yy += size * 1.4f }
        }
        return b
    }

    /** The first rows and columns of a sheet as a little spreadsheet. */
    private fun sheet(px: Int, rows: List<List<String>>): Bitmap {
        val w = px; val h = (px * 0.8f).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val cols = (rows.maxOfOrNull { it.size } ?: 0).coerceIn(3, 5)
        val nRows = 12
        val hdr = h / 13f
        val rowH = (h - hdr) / nRows
        val hw = w / 9f
        val colW = (w - hw) / cols
        val head = Paint().apply { color = Color.rgb(236, 236, 240) }
        c.drawRect(0f, 0f, w.toFloat(), hdr, head)
        c.drawRect(0f, 0f, hw, h.toFloat(), head)
        val line = Paint().apply { color = faint; strokeWidth = 1f }
        for (i in 0..cols) c.drawLine(hw + i * colW, 0f, hw + i * colW, h.toFloat(), line)
        for (r in 0..nRows) c.drawLine(0f, hdr + r * rowH, w.toFloat(), hdr + r * rowH, line)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = rowH * 0.55f }
        val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        val green = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(29, 111, 66); textSize = hdr * 0.55f; textAlign = Paint.Align.CENTER }
        for (i in 0 until cols) c.drawText(('A' + i).toString(), hw + i * colW + colW / 2, hdr * 0.72f, green)
        for (r in 0 until min(nRows, rows.size)) {
            for ((i, v) in rows[r].take(cols).withIndex()) {
                if (v.isEmpty()) continue
                val p = if (r == 0) bold else text
                val x = hw + i * colW + colW * 0.08f
                c.save(); c.clipRect(hw + i * colW, hdr + r * rowH, hw + (i + 1) * colW, hdr + (r + 1) * rowH)
                val num = v.toDoubleOrNull()
                val shown = if (num != null && v.length > 8) "%.2f".format(num) else v
                if (num != null) { p.textAlign = Paint.Align.RIGHT; c.drawText(shown, hw + (i + 1) * colW - colW * 0.08f, hdr + (r + 1) * rowH - rowH * 0.3f, p); p.textAlign = Paint.Align.LEFT }
                else c.drawText(shown, x, hdr + (r + 1) * rowH - rowH * 0.3f, p)
                c.restore()
            }
        }
        return b
    }

    /** The first slide's text on a 16:9 slide. */
    private fun slide(px: Int, lines: List<String>): Bitmap {
        val w = px; val h = (px * 9f / 16f).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val accent = Paint().apply { color = Color.rgb(209, 71, 38) }
        c.drawRect(0f, h - h * 0.05f, w.toFloat(), h.toFloat(), accent)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = h / 7f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 118); textSize = h / 13f; textAlign = Paint.Align.CENTER }
        val t = lines.firstOrNull().orEmpty()
        val shownTitle = if (title.measureText(t) > w * 0.88f) t.take(title.breakText(t, true, w * 0.85f, null)).trimEnd() + "…" else t
        c.drawText(shownTitle, w / 2f, h * 0.45f, title)
        lines.drop(1).take(2).forEachIndexed { i, s ->
            val shown = if (sub.measureText(s) > w * 0.85f) s.take(sub.breakText(s, true, w * 0.82f, null)).trimEnd() + "…" else s
            c.drawText(shown, w / 2f, h * 0.62f + i * sub.textSize * 1.4f, sub)
        }
        if (lines.isEmpty()) {
            val r = RectF(w * 0.3f, h * 0.38f, w * 0.7f, h * 0.48f)
            c.drawRoundRect(r, 4f, 4f, Paint().apply { color = faint })
        }
        return b
    }
}
