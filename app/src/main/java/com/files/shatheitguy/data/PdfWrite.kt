package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.File
import java.util.Calendar
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One page in an Organize Pages result: [src] 0 = this PDF, -1 = a new blank page of [w]×[h] points, k = merged file k-1. */
data class PageRef(val key: Long, val src: Int, val index: Int, val rotate: Int = 0, val w: Float = 0f, val h: Float = 0f)

/** Everything to write on save. [baseline] is what was loaded from the file, so unchanged annotations stay untouched. */
class PdfPlan(
    val items: List<PdfItem>,
    val baseline: List<PdfItem>,
    val fields: Map<String, String> = emptyMap(),
    val pages: List<PageRef>? = null,
    val merged: List<File> = emptyList(),
)

object PdfWriter {
    private fun r(c: Int) = ((c shr 16) and 0xFF) / 255f
    private fun g(c: Int) = ((c shr 8) and 0xFF) / 255f
    private fun b(c: Int) = (c and 0xFF) / 255f
    private fun pdColor(c: Int) = PDColor(floatArrayOf(r(c), g(c), b(c)), PDDeviceRGB.INSTANCE)
    private fun PDPageContentStream.fillColor(c: Int) = setNonStrokingColor(r(c), g(c), b(c))
    private fun PDPageContentStream.strokeColor(c: Int) = setStrokingColor(r(c), g(c), b(c))

    private fun PDPageContentStream.ellipse(cx: Float, cy: Float, rx: Float, ry: Float) {
        val k = 0.5523f
        moveTo(cx + rx, cy)
        curveTo(cx + rx, cy + k * ry, cx + k * rx, cy + ry, cx, cy + ry)
        curveTo(cx - k * rx, cy + ry, cx - rx, cy + k * ry, cx - rx, cy)
        curveTo(cx - rx, cy - k * ry, cx - k * rx, cy - ry, cx, cy - ry)
        curveTo(cx + k * rx, cy - ry, cx + rx, cy - k * ry, cx + rx, cy)
        closePath()
    }

    /** Fonts for one document: standard 14 when the text fits their encoding, else an embedded Unicode font. */
    private class Fonts(val doc: PDDocument) {
        private var unicode: PDFont? = null
        private var triedUnicode = false

        fun std(f: PdfFont, bold: Boolean, italic: Boolean): PDType1Font = when (f) {
            PdfFont.Times -> when { bold && italic -> PDType1Font.TIMES_BOLD_ITALIC; bold -> PDType1Font.TIMES_BOLD; italic -> PDType1Font.TIMES_ITALIC; else -> PDType1Font.TIMES_ROMAN }
            PdfFont.Courier -> when { bold && italic -> PDType1Font.COURIER_BOLD_OBLIQUE; bold -> PDType1Font.COURIER_BOLD; italic -> PDType1Font.COURIER_OBLIQUE; else -> PDType1Font.COURIER }
            PdfFont.Helvetica -> when { bold && italic -> PDType1Font.HELVETICA_BOLD_OBLIQUE; bold -> PDType1Font.HELVETICA_BOLD; italic -> PDType1Font.HELVETICA_OBLIQUE; else -> PDType1Font.HELVETICA }
        }

        private fun fits(font: PDFont, s: String) = runCatching { font.encode(s) }.isSuccess

        /** The font to use for [s], and the text made safe for it. */
        fun pick(s: String, f: PdfFont, bold: Boolean, italic: Boolean): Pair<PDFont, String> {
            val clean = s.filter { it >= ' ' }
            val std = std(f, bold, italic)
            if (fits(std, clean)) return std to clean
            if (!triedUnicode) {
                triedUnicode = true
                unicode = runCatching {
                    PDFBoxResourceLoader.getStream("com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf").use { PDType0Font.load(doc, it) }
                }.getOrNull()
            }
            unicode?.let { u -> if (fits(u, clean)) return u to clean }
            val safe = clean.map { ch -> if (fits(std, ch.toString())) ch else '?' }.joinToString("")
            return std to safe
        }
    }

    /** Draws text lines with the first baseline at ([x], [y]) in shown y-down space; cs is already in shown y-up space. */
    private fun PDPageContentStream.text(fonts: Fonts, geo: Geo, text: String, x: Float, y: Float, size: Float, color: Int,
                                         font: PdfFont, bold: Boolean, italic: Boolean) {
        text.split('\n').forEachIndexed { i, line ->
            if (line.isEmpty()) return@forEachIndexed
            val (f, s) = fonts.pick(line, font, bold, italic)
            if (s.isEmpty()) return@forEachIndexed
            beginText()
            setFont(f, size)
            fillColor(color)
            newLineAtOffset(x, geo.dh - (y + i * TextLayout.lineH(size)))
            showText(s)
            endText()
        }
    }

    /** Builds an annotation appearance: [draw] runs in shown y-up space, clipped to [frame] (shown points). */
    private fun appearance(doc: PDDocument, geo: Geo, a: PDAnnotation, frame: Box, draw: PDPageContentStream.() -> Unit) {
        val rect = geo.userRect(frame)
        a.rectangle = rect
        val ap = PDAppearanceStream(doc)
        ap.bBox = rect
        ap.resources = PDResources()
        PDPageContentStream(doc, ap).use { cs ->
            cs.transform(geo.matrix())
            cs.draw()
        }
        a.appearance = PDAppearanceDictionary().apply { setNormalAppearance(ap) }
    }

    private fun gs(alpha: Float, multiply: Boolean = false) = PDExtendedGraphicsState().apply {
        if (alpha < 1f) { strokingAlphaConstant = alpha; nonStrokingAlphaConstant = alpha }
        if (multiply) setBlendMode(BlendMode.MULTIPLY)
    }

    private fun stamp(a: PDAnnotation, page: PDPage) {
        a.setPage(page)
        a.isPrinted = true
        a.setModifiedDate(Calendar.getInstance())
        if (a is PDAnnotationMarkup) a.creationDate = Calendar.getInstance()
    }

    /** Turns an item into PDF annotations (more than one for a note with its popup). */
    private fun annotations(doc: PDDocument, page: PDPage, geo: Geo, it: PdfItem, fonts: Fonts): List<PDAnnotation> {
        val Y = { y: Float -> geo.dh - y }
        return when (it) {
            is PdfItem.Markup -> {
                val sub = when (it.kind) {
                    MarkupKind.Highlight -> PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                    MarkupKind.Underline -> PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE
                    MarkupKind.Strike -> PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                }
                val a = PDAnnotationTextMarkup(sub)
                a.color = pdColor(it.color)
                if (it.note.isNotBlank()) a.contents = it.note
                val q = ArrayList<Float>()
                for (bx in it.boxes) {
                    for (p in listOf(geo.user(bx.l, bx.t), geo.user(bx.r, bx.t), geo.user(bx.l, bx.b), geo.user(bx.r, bx.b))) { q += p.x; q += p.y }
                }
                a.quadPoints = q.toFloatArray()
                appearance(doc, geo, a, it.frame().inset(-2f)) {
                    when (it.kind) {
                        MarkupKind.Highlight -> {
                            setGraphicsStateParameters(gs(1f, multiply = true))
                            fillColor(it.color)
                            for (bx in it.boxes) addRect(bx.l, Y(bx.b), bx.w, bx.h)
                            fill()
                        }
                        else -> {
                            strokeColor(it.color)
                            for (bx in it.boxes) {
                                val t = max(0.6f, bx.h * 0.07f)
                                setLineWidth(t)
                                val y = if (it.kind == MarkupKind.Underline) bx.b - bx.h * 0.1f else bx.cy
                                moveTo(bx.l, Y(y)); lineTo(bx.r, Y(y))
                            }
                            stroke()
                        }
                    }
                }
                listOf(a)
            }
            is PdfItem.Ink -> {
                val a = PDAnnotationMarkup()
                a.cosObject.setName(COSName.SUBTYPE, "Ink")
                a.color = pdColor(it.color)
                a.borderStyle = PDBorderStyleDictionary().apply { width = it.width }
                if (it.opacity < 1f) a.constantOpacity = it.opacity
                a.inkList = it.strokes.map { s -> s.flatMap { p -> geo.user(p.x, p.y).let { u -> listOf(u.x, u.y) } }.toFloatArray() }.toTypedArray()
                appearance(doc, geo, a, it.frame().inset(-(it.width / 2 + 2f))) {
                    if (it.opacity < 1f) setGraphicsStateParameters(gs(it.opacity))
                    strokeColor(it.color)
                    setLineWidth(it.width)
                    setLineCapStyle(1)
                    setLineJoinStyle(1)
                    for (s in it.strokes) {
                        if (s.isEmpty()) continue
                        moveTo(s[0].x, Y(s[0].y))
                        if (s.size == 1) lineTo(s[0].x + 0.01f, Y(s[0].y))
                        for (k in 1 until s.size) {
                            val p0 = s[k - 1]; val p1 = s[k]
                            curveTo(p0.x, Y(p0.y), p0.x, Y(p0.y), (p0.x + p1.x) / 2, Y((p0.y + p1.y) / 2))
                        }
                        lineTo(s.last().x, Y(s.last().y))
                    }
                    stroke()
                }
                listOf(a)
            }
            is PdfItem.Shape -> when (it.kind) {
                ShapeKind.Rect, ShapeKind.Ellipse -> {
                    val a = PDAnnotationSquareCircle(if (it.kind == ShapeKind.Rect) PDAnnotationSquareCircle.SUB_TYPE_SQUARE else PDAnnotationSquareCircle.SUB_TYPE_CIRCLE)
                    a.color = pdColor(it.color)
                    if (it.fill != 0) a.interiorColor = pdColor(it.fill)
                    a.borderStyle = PDBorderStyleDictionary().apply { width = it.width }
                    val f = it.frame()
                    appearance(doc, geo, a, f.inset(-(it.width / 2 + 1f))) {
                        val fillA = ((it.fill ushr 24) and 0xFF) / 255f
                        if (it.fill != 0) {
                            saveGraphicsState()
                            if (fillA < 1f) setGraphicsStateParameters(gs(fillA))
                            fillColor(it.fill)
                            if (it.kind == ShapeKind.Rect) addRect(f.l, Y(f.b), f.w, f.h) else ellipse(f.cx, Y(f.cy), f.w / 2, f.h / 2)
                            fill()
                            restoreGraphicsState()
                        }
                        strokeColor(it.color)
                        setLineWidth(it.width)
                        if (it.kind == ShapeKind.Rect) addRect(f.l, Y(f.b), f.w, f.h) else ellipse(f.cx, Y(f.cy), f.w / 2, f.h / 2)
                        stroke()
                    }
                    a.setRectDifferences(1f)
                    listOf(a)
                }
                ShapeKind.Line, ShapeKind.Arrow -> {
                    val a = PDAnnotationLine()
                    a.color = pdColor(it.color)
                    a.borderStyle = PDBorderStyleDictionary().apply { width = it.width }
                    val ua = geo.user(it.a.x, it.a.y)
                    val ub = geo.user(it.b.x, it.b.y)
                    a.line = floatArrayOf(ua.x, ua.y, ub.x, ub.y)
                    a.startPointEndingStyle = PDAnnotationLine.LE_NONE
                    a.endPointEndingStyle = if (it.kind == ShapeKind.Arrow) PDAnnotationLine.LE_OPEN_ARROW else PDAnnotationLine.LE_NONE
                    val head = max(it.width * 3.5f, 9f)
                    appearance(doc, geo, a, it.frame().inset(-(head + it.width + 2f))) {
                        strokeColor(it.color)
                        setLineWidth(it.width)
                        setLineCapStyle(1)
                        setLineJoinStyle(1)
                        moveTo(it.a.x, Y(it.a.y)); lineTo(it.b.x, Y(it.b.y))
                        if (it.kind == ShapeKind.Arrow) {
                            for ((hx, hy) in arrowHead(it.a, it.b, head)) { moveTo(it.b.x, Y(it.b.y)); lineTo(hx, Y(hy)) }
                        }
                        stroke()
                    }
                    listOf(a)
                }
            }
            is PdfItem.Note -> {
                val a = PDAnnotationText()
                a.name = PDAnnotationText.NAME_COMMENT
                a.contents = it.text
                a.color = pdColor(it.color)
                a.isNoZoom = true
                val f = it.frame()
                appearance(doc, geo, a, f) {
                    fillColor(it.color)
                    strokeColor(0xFF5A4A00.toInt())
                    setLineWidth(0.8f)
                    addRect(f.l + 1f, Y(f.b - 1f), f.w - 2f, f.h - 4f)
                    fillAndStroke()
                    moveTo(f.l + 5f, Y(f.b - 3f)); lineTo(f.l + 5f, Y(f.b + 1.5f)); lineTo(f.l + 9f, Y(f.b - 3f))
                    fillAndStroke()
                    setLineWidth(1f)
                    for (k in 0..2) { val y = f.t + 5.5f + k * 3.5f; moveTo(f.l + 4f, Y(y)); lineTo(f.r - 4f, Y(y)) }
                    stroke()
                }
                val popup = PDAnnotationPopup()
                popup.rectangle = geo.userRect(Box(f.r + 4f, f.t, f.r + 184f, f.t + 120f))
                popup.setOpen(false)
                popup.setParent(a)
                a.popup = popup
                stamp(popup, page)
                listOf(a, popup)
            }
            is PdfItem.TextBox -> {
                val a = PDAnnotationMarkup()
                a.cosObject.setName(COSName.SUBTYPE, "FreeText")
                a.contents = it.text
                val fontKey = when (it.font) {
                    PdfFont.Helvetica -> if (it.bold) "HeBo" else "Helv"
                    PdfFont.Times -> if (it.bold) "TiBo" else "TiRo"
                    PdfFont.Courier -> if (it.bold) "CoBo" else "Cour"
                }
                a.defaultAppearance = "/$fontKey %.1f Tf %.3f %.3f %.3f rg".format(java.util.Locale.US, it.size, r(it.color), g(it.color), b(it.color))
                a.defaultStyleString = "font: %s %.1fpt; color:#%06X".format(java.util.Locale.US,
                    when (it.font) { PdfFont.Helvetica -> "Helvetica"; PdfFont.Times -> "Times"; PdfFont.Courier -> "Courier" }, it.size, it.color and 0xFFFFFF)
                a.borderStyle = PDBorderStyleDictionary().apply { width = 0f }
                appearance(doc, geo, a, it.box) {
                    text(fonts, geo, it.text, it.box.l + TextLayout.pad(it.size), it.box.t + TextLayout.firstBaseline(it.size),
                        it.size, it.color, it.font, it.bold, false)
                }
                listOf(a)
            }
            else -> emptyList()
        }.onEach { a -> stamp(a, page) }
    }

    fun arrowHead(a: Pt, b: Pt, len: Float): List<Pair<Float, Float>> {
        val ang = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        val spread = Math.toRadians(28.0)
        return listOf(ang + Math.PI - spread, ang + Math.PI + spread).map { t ->
            (b.x + len * cos(t)).toFloat() to (b.y + len * sin(t)).toFloat()
        }
    }

    /** Writes [plan] onto a copy of [src] into [out]. [src] itself is only read. */
    fun write(ctx: Context, src: File, out: File, plan: PdfPlan) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        writeFile(src, out, plan)
    }

    /** [write] without the Android setup, so the PdfBox work can be tested on the JVM. Redaction needs Android. */
    internal fun writeFile(src: File, out: File, plan: PdfPlan) {
        PDDocument.load(src).use { doc ->
            if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
            val fonts = Fonts(doc)
            val others = ArrayList<PDDocument>()
            try {
                if (plan.fields.isNotEmpty()) fillForm(doc, plan.fields)

                val items = plan.items.groupBy { it.page }
                val base = plan.baseline.groupBy { it.page }
                val redactPages = items.filter { (_, l) -> l.any { it is PdfItem.Redact } }.keys.filter { it in 0 until doc.numberOfPages }
                if (redactPages.isNotEmpty()) rasterize(doc, src, redactPages, items)

                for (pi in 0 until doc.numberOfPages) {
                    val cur = items[pi].orEmpty()
                    val old = base[pi].orEmpty()
                    if (cur.isEmpty() && old.isEmpty()) continue
                    val page = doc.getPage(pi)
                    val geo = Geo(page)
                    updateAnnotations(doc, page, geo, cur, old, fonts)
                    drawContent(doc, page, geo, cur, fonts)
                }

                plan.pages?.let { refs ->
                    for (f in plan.merged) others += PDDocument.load(f).also { if (it.isEncrypted) it.isAllSecurityToBeRemoved = true }
                    reorganize(doc, refs, others)
                }
                doc.save(out)
            } finally {
                others.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun fillForm(doc: PDDocument, values: Map<String, String>) {
        // The default getAcroForm() adds missing default fonts (/Helv) so field appearances can be built.
        val form = runCatching { doc.documentCatalog.acroForm }.getOrNull() ?: doc.documentCatalog.getAcroForm(null) ?: return
        var needs = false
        for ((name, v) in values) {
            val f = form.getField(name) ?: continue
            runCatching {
                when (f) {
                    is PDCheckBox -> if (v.isNotEmpty() && v != "Off") f.check() else f.unCheck()
                    else -> f.setValue(v)
                }
            }.onFailure {
                // No usable font for the appearance: store the value and let viewers draw it.
                runCatching {
                    if (f is PDTextField || f is PDChoice) { f.cosObject.setString(COSName.V, v); needs = true }
                }
            }
        }
        if (needs) form.needAppearances = true
    }

    /** Replaces each annotation that was edited or deleted; keeps the rest exactly as they were. */
    private fun updateAnnotations(doc: PDDocument, page: PDPage, geo: Geo, cur: List<PdfItem>, old: List<PdfItem>, fonts: Fonts) {
        val annots = page.annotations
        val now = cur.associateBy { it.id }
        val drop = HashSet<Int>()
        val replace = HashMap<Int, List<PDAnnotation>>()
        for (o in old) {
            if (o.orig !in annots.indices) continue
            val n = now[o.id]
            if (n == null) drop += o.orig
            else if (n != o) { drop += o.orig; replace[o.orig] = annotations(doc, page, geo, n, fonts) }
        }
        val redacts = cur.filterIsInstance<PdfItem.Redact>().map { it.box }
        val added = cur.filter { it.orig < 0 && it.isAnnotation }
        if (drop.isEmpty() && redacts.isEmpty() && added.isEmpty()) return
        val dropped = drop.map { annots[it].cosObject }.toSet()
        val result = ArrayList<PDAnnotation>()
        annots.forEachIndexed { i, a ->
            if (i in drop) { replace[i]?.let(result::addAll); return@forEachIndexed }
            if (a.subtype == PDAnnotationPopup.SUB_TYPE && (a.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary) in dropped) return@forEachIndexed
            if (redacts.isNotEmpty() && a.rectangle != null) {
                val r = geo.shown(a.rectangle)
                if (redacts.any { it.intersects(r) }) {
                    if (a !is PDAnnotationWidget) return@forEachIndexed
                    // A form field under a redaction: drop its value and appearance and hide the widget. It stays in
                    // place so the form's structure isn't broken.
                    val field = if (a.cosObject.containsKey(COSName.T)) a.cosObject
                    else a.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary
                    field?.removeItem(COSName.V)
                    field?.removeItem(COSName.getPDFName("RV"))
                    a.cosObject.removeItem(COSName.AP)
                    a.isHidden = true
                }
            }
            result += a
        }
        for (n in added) result += annotations(doc, page, geo, n, fonts)
        page.annotations = result
    }

    /** Text edits, added text, pictures and redaction boxes, drawn into the page itself. */
    private fun drawContent(doc: PDDocument, page: PDPage, geo: Geo, cur: List<PdfItem>, fonts: Fonts) {
        val content = cur.filter { !it.isAnnotation }
        if (content.isEmpty()) return
        val Y = { y: Float -> geo.dh - y }
        val images = HashMap<Bitmap, PDImageXObject>()
        // "Edit Text" overlays rather than rewrites: the old line stays in the content stream, covered by a filled
        // box in its background colour, and the new text is drawn on top in a standard font.
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.transform(geo.matrix())
            for (t in content.filterIsInstance<PdfItem.TextEdit>()) {
                cs.fillColor(t.bg)
                val c = t.cover.inset(-0.8f)
                cs.addRect(c.l, Y(c.b), c.w, c.h)
                cs.fill()
                cs.text(fonts, geo, t.text, t.x, t.baseline, t.size, t.color, t.font, t.bold, t.italic)
            }
            for (t in content.filterIsInstance<PdfItem.TextBox>()) {
                cs.text(fonts, geo, t.text, t.box.l + TextLayout.pad(t.size), t.box.t + TextLayout.firstBaseline(t.size),
                    t.size, t.color, t.font, t.bold, false)
            }
            for (p in content.filterIsInstance<PdfItem.Picture>()) {
                val img = images.getOrPut(p.bmp) {
                    if (p.bmp.hasAlpha()) LosslessFactory.createFromImage(doc, p.bmp) else JPEGFactory.createFromImage(doc, p.bmp, 0.9f)
                }
                cs.drawImage(img, p.box.l, Y(p.box.b), p.box.w, p.box.h)
            }
            val red = content.filterIsInstance<PdfItem.Redact>()
            if (red.isNotEmpty()) {
                cs.fillColor(0xFF000000.toInt())
                for (x in red) cs.addRect(x.box.l, Y(x.box.b), x.box.w, x.box.h)
                cs.fill()
            }
        }
    }

    /**
     * Real redaction: each page with a redaction is re-rendered as an image with the areas blacked out, and
     * its old content and resources are dropped, so the hidden text can't be selected or extracted any more.
     */
    private fun rasterize(doc: PDDocument, src: File, pages: List<Int>, items: Map<Int, List<PdfItem>>) {
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (pi in pages) {
                    if (pi >= r.pageCount) continue
                    val page = doc.getPage(pi)
                    val geo = Geo(page)
                    val bmp = r.openPage(pi).use { p ->
                        val scale = min(200f / 72f, sqrt(14_000_000f / (p.width.toFloat() * p.height)))
                        val w = (p.width * scale).toInt().coerceAtLeast(1)
                        val h = (p.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val cv = Canvas(bmp)
                        val paint = Paint().apply { color = android.graphics.Color.BLACK }
                        val sx = w / p.width.toFloat()
                        val sy = h / p.height.toFloat()
                        for (x in items[pi].orEmpty().filterIsInstance<PdfItem.Redact>()) {
                            cv.drawRect(x.box.l * sx, x.box.t * sy, x.box.r * sx, x.box.b * sy, paint)
                        }
                        bmp
                    }
                    val img = JPEGFactory.createFromImage(doc, bmp, 0.92f)
                    bmp.recycle()
                    page.resources = PDResources()
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true, false).use { cs ->
                        cs.transform(geo.matrix())
                        cs.drawImage(img, 0f, 0f, geo.dw, geo.dh)
                    }
                }
            }
        }
    }

    private fun reorganize(doc: PDDocument, refs: List<PageRef>, others: List<PDDocument>) {
        val old = (0 until doc.numberOfPages).map { doc.getPage(it) }
        // Pin inherited attributes on each page before moving it, so nothing is lost with its old parent.
        for (p in old) {
            p.mediaBox = p.mediaBox
            p.cropBox = p.cropBox
            p.rotation = p.rotation
            p.resources?.let { p.resources = it }
        }
        for (p in old) doc.removePage(p)
        for (ref in refs) {
            val p = when {
                ref.src == 0 -> old.getOrNull(ref.index)?.also { doc.addPage(it) }
                ref.src < 0 -> PDPage(PDRectangle(ref.w.coerceAtLeast(36f), ref.h.coerceAtLeast(36f))).also { doc.addPage(it) }
                else -> others.getOrNull(ref.src - 1)?.let { o -> if (ref.index < o.numberOfPages) doc.importPage(o.getPage(ref.index)) else null }
            } ?: continue
            if (ref.rotate != 0) p.rotation = (((p.rotation + ref.rotate) % 360) + 360) % 360
        }
    }

    /** Writes the chosen pages of [src] into a new PDF at [target]. */
    fun extract(ctx: Context, src: File, refs: List<PageRef>, merged: List<File>, target: File) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        extractFile(src, refs, merged, target)
    }

    internal fun extractFile(src: File, refs: List<PageRef>, merged: List<File>, target: File) {
        PDDocument.load(src).use { doc ->
            if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
            val others = merged.map { PDDocument.load(it).also { d -> if (d.isEncrypted) d.isAllSecurityToBeRemoved = true } }
            try {
                PDDocument().use { nd ->
                    for (ref in refs) {
                        val p = when {
                            ref.src == 0 -> nd.importPage(doc.getPage(ref.index))
                            ref.src < 0 -> PDPage(PDRectangle(ref.w.coerceAtLeast(36f), ref.h.coerceAtLeast(36f))).also { nd.addPage(it) }
                            else -> nd.importPage(others[ref.src - 1].getPage(ref.index))
                        }
                        if (ref.rotate != 0) p.rotation = (((p.rotation + ref.rotate) % 360) + 360) % 360
                    }
                    nd.save(target)
                }
            } finally {
                others.forEach { runCatching { it.close() } }
            }
        }
    }
}

object PdfSave {
    class Result(val newPath: String?, val work: File)

    /**
     * Writes the edits to a new file, checks it opens, then puts it in place of the original (or next to it /
     * in Downloads). The original is replaced only by a finished, readable file. Returns the new working file,
     * and a path when the result went somewhere other than the original.
     */
    fun save(ctx: Context, uri: Uri, path: String?, name: String, work: File, plan: PdfPlan, asCopy: Boolean): Result {
        val out = PdfSession.newWorkFile(ctx)
        try {
            PdfWriter.write(ctx, work, out, plan)
            PDDocument.load(out).use { check(it.numberOfPages > 0) }
        } catch (e: Throwable) {
            out.delete(); throw e
        }
        return Result(deliver(ctx, out, uri, path, name, asCopy), out)
    }

    private fun downloads() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }

    private fun pdfName(name: String) = if (name.endsWith(".pdf", true)) name else "$name.pdf"

    fun deliver(ctx: Context, out: File, uri: Uri, path: String?, name: String, asCopy: Boolean): String? {
        val store = FileStore.get(ctx)
        if (!asCopy) {
            if (path != null) {
                val f = File(path)
                if (f.canWrite() && replace(out, f)) {
                    store.scan(listOf(path)); store.changed()
                    return null
                }
            } else {
                val ok = runCatching {
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { o -> out.inputStream().use { it.copyTo(o) } }
                }.isSuccess
                if (ok) return null
            }
        }
        val parent = path?.let { File(it).parentFile }?.takeIf { asCopy && it.canWrite() }
        val dir = parent ?: downloads()
        val base = pdfName(name).dropLast(4)
        val target = store.uniqueTarget(dir, if (asCopy) "$base copy.pdf" else "$base.pdf")
        out.copyTo(target)
        store.scan(listOf(target.absolutePath)); store.changed()
        return target.absolutePath
    }

    /** Copies next to [f] first, then renames over it, so a failed copy never leaves a half-written original. */
    private fun replace(src: File, f: File): Boolean {
        val tmp = File(f.parentFile, ".${f.name}.saving")
        return try {
            src.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(f)) { src.copyTo(f, overwrite = true); tmp.delete() }
            true
        } catch (e: Exception) {
            tmp.delete(); false
        }
    }

    /** Extracts pages into "<name> (pages).pdf" next to the original, or in Downloads. Returns the new path. */
    fun extract(ctx: Context, path: String?, name: String, work: File, refs: List<PageRef>, merged: List<File>): String {
        val dir = path?.let { File(it).parentFile }?.takeIf { it.canWrite() } ?: downloads()
        val base = pdfName(name).dropLast(4)
        val tmp = PdfSession.newWorkFile(ctx)
        try {
            PdfWriter.extract(ctx, work, refs, merged, tmp)
            val target = FileStore.get(ctx).uniqueTarget(dir, "$base (pages).pdf")
            tmp.copyTo(target)
            FileStore.get(ctx).scan(listOf(target.absolutePath)); FileStore.get(ctx).changed()
            return target.absolutePath
        } finally {
            tmp.delete()
        }
    }
}
