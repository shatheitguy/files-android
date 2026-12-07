package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.Closeable
import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * PDF editing model. Everything here is in "page points as shown": origin at the top-left of the page
 * as the viewer draws it (page rotation already applied), y going down, 1 unit = 1/72 inch. That is the
 * same space PdfRenderer reports page sizes in, so the viewer can draw items with a single scale factor.
 * Converting to PDF user space (origin bottom-left, page /Rotate not applied) happens only in [Geo].
 */

/** PdfBox isn't thread-safe; every PdfBox call for a session goes through this one thread. */
@OptIn(ExperimentalCoroutinesApi::class)
val pdfBoxThread = Dispatchers.IO.limitedParallelism(1)

data class Pt(val x: Float, val y: Float)

data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
    fun contains(x: Float, y: Float, pad: Float = 0f) = x >= l - pad && x <= r + pad && y >= t - pad && y <= b + pad
    fun offset(dx: Float, dy: Float) = Box(l + dx, t + dy, r + dx, b + dy)
    fun union(o: Box) = Box(min(l, o.l), min(t, o.t), max(r, o.r), max(b, o.b))
    fun inset(d: Float) = Box(l + d, t + d, r - d, b - d)
    fun intersects(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    fun norm() = Box(min(l, r), min(t, b), max(l, r), max(t, b))

    companion object {
        fun of(pts: List<Pt>): Box = Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }
}

private fun mapPt(p: Pt, from: Box, to: Box) = Pt(
    to.l + (p.x - from.l) / from.w.coerceAtLeast(0.01f) * to.w,
    to.t + (p.y - from.t) / from.h.coerceAtLeast(0.01f) * to.h,
)

enum class MarkupKind { Highlight, Underline, Strike }
enum class ShapeKind { Rect, Ellipse, Line, Arrow }

/** The standard PDF fonts we can write without embedding anything. */
enum class PdfFont(val label: String) {
    Helvetica("Sans"), Times("Serif"), Courier("Mono");

    /** The closest Android typeface, for drawing on screen. */
    val typeface: Typeface get() = when (this) { Helvetica -> Typeface.SANS_SERIF; Times -> Typeface.SERIF; Courier -> Typeface.MONOSPACE }
}

object PdfIds {
    private val n = AtomicLong(1)
    fun next() = n.getAndIncrement()
}

/** Shared layout for text boxes, so what's on screen matches what is written. */
object TextLayout {
    fun pad(size: Float) = size * 0.3f
    fun lineH(size: Float) = size * 1.25f
    fun firstBaseline(size: Float) = pad(size) + size * 0.9f

    fun paint(font: PdfFont, bold: Boolean, italic: Boolean = false, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(font.typeface, when {
            bold && italic -> Typeface.BOLD_ITALIC; bold -> Typeface.BOLD; italic -> Typeface.ITALIC; else -> Typeface.NORMAL
        })
        textSize = size
    }

    /** Size of a text box holding [text], in points. */
    fun measure(text: String, size: Float, font: PdfFont, bold: Boolean): Pair<Float, Float> {
        val p = paint(font, bold, false, size)
        val lines = text.split('\n')
        val w = lines.maxOf { p.measureText(it) }
        return (w + pad(size) * 2 + size * 0.2f) to (lines.size * lineH(size) + pad(size) * 2 - size * 0.1f)
    }
}

/** Something added to (or loaded from) a page. [orig] is the annotation's index on its page in the saved file, or -1. */
sealed class PdfItem {
    abstract val id: Long
    abstract val page: Int
    abstract val orig: Int
    /** The item's frame, in page points as shown. */
    abstract fun frame(): Box
    open val movable get() = true
    open val resizable get() = true
    /** True when it is saved as a real PDF annotation (stays editable in Acrobat). */
    abstract val isAnnotation: Boolean
    open val tint: Int? get() = null
    abstract fun moved(dx: Float, dy: Float): PdfItem
    abstract fun fit(to: Box): PdfItem
    open fun recolor(c: Int): PdfItem = this

    data class Markup(
        override val id: Long, override val page: Int, val kind: MarkupKind, val boxes: List<Box>, val color: Int,
        val note: String = "", override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = boxes.reduce { a, b -> a.union(b) }
        override val movable get() = false
        override val resizable get() = false
        override val isAnnotation get() = true
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = this
        override fun fit(to: Box) = this
        override fun recolor(c: Int) = copy(color = c)
    }

    data class Ink(
        override val id: Long, override val page: Int, val strokes: List<List<Pt>>, val color: Int, val width: Float,
        val opacity: Float = 1f, override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = Box.of(strokes.flatten())
        override val isAnnotation get() = true
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = copy(strokes = strokes.map { s -> s.map { Pt(it.x + dx, it.y + dy) } })
        override fun fit(to: Box): PdfItem {
            val f = frame()
            return copy(strokes = strokes.map { s -> s.map { mapPt(it, f, to) } })
        }
        override fun recolor(c: Int) = copy(color = c)
    }

    data class Shape(
        override val id: Long, override val page: Int, val kind: ShapeKind, val a: Pt, val b: Pt, val color: Int,
        val fill: Int = 0, val width: Float = 2f, override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = Box(a.x, a.y, b.x, b.y).norm()
        override val isAnnotation get() = true
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = copy(a = Pt(a.x + dx, a.y + dy), b = Pt(b.x + dx, b.y + dy))
        override fun fit(to: Box): PdfItem {
            val f = frame()
            return copy(a = mapPt(a, f, to), b = mapPt(b, f, to))
        }
        override fun recolor(c: Int) = copy(color = c, fill = if (fill != 0) (c and 0x00FFFFFF) or (0x40 shl 24) else 0)
    }

    data class Note(
        override val id: Long, override val page: Int, val at: Pt, val text: String, val color: Int = 0xFFFFCC00.toInt(),
        override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = Box(at.x, at.y, at.x + SIZE, at.y + SIZE)
        override val resizable get() = false
        override val isAnnotation get() = true
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = copy(at = Pt(at.x + dx, at.y + dy))
        override fun fit(to: Box) = copy(at = Pt(to.l, to.t))
        override fun recolor(c: Int) = copy(color = c)
        companion object { const val SIZE = 20f }
    }

    /** Free text. As an annotation it's a FreeText comment; otherwise it is drawn into the page itself ("Add Text"). */
    data class TextBox(
        override val id: Long, override val page: Int, val box: Box, val text: String, val size: Float, val color: Int,
        val font: PdfFont = PdfFont.Helvetica, val bold: Boolean = false, val annot: Boolean, override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = box
        override val isAnnotation get() = annot
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = copy(box = box.offset(dx, dy))
        override fun fit(to: Box): PdfItem {
            val k = ((to.w / box.w.coerceAtLeast(1f) + to.h / box.h.coerceAtLeast(1f)) / 2).coerceIn(0.2f, 10f)
            val s = (size * k).coerceIn(4f, 144f)
            return withText(text, s).let { it.copy(box = Box(to.l, to.t, to.l + it.box.w, to.t + it.box.h)) }
        }
        override fun recolor(c: Int) = copy(color = c)
        /** Same box, re-measured for new text or style. */
        fun withText(t: String, s: Float = size, f: PdfFont = font, bo: Boolean = bold): TextBox {
            val (w, h) = TextLayout.measure(t, s, f, bo)
            return copy(text = t, size = s, font = f, bold = bo, box = Box(box.l, box.t, box.l + w, box.t + h))
        }
    }

    /**
     * Replaces a line of existing page text. This does NOT rewrite the PDF content stream: on save the original
     * line area ([cover]) is painted over with [bg] and the new text is drawn on top in a standard font.
     */
    data class TextEdit(
        override val id: Long, override val page: Int, val cover: Box, val baseline: Float, val x: Float, val text: String,
        val original: String, val size: Float, val color: Int, val font: PdfFont, val bold: Boolean, val italic: Boolean,
        val bg: Int, override val orig: Int = -1,
    ) : PdfItem() {
        override fun frame() = cover
        override val movable get() = false
        override val resizable get() = false
        override val isAnnotation get() = false
        override val tint get() = color
        override fun moved(dx: Float, dy: Float) = this
        override fun fit(to: Box) = this
        override fun recolor(c: Int) = copy(color = c)
    }

    /** A signature, stamp or picture drawn into the page. */
    data class Picture(override val id: Long, override val page: Int, val box: Box, val bmp: Bitmap, override val orig: Int = -1) : PdfItem() {
        override fun frame() = box
        override val isAnnotation get() = false
        override fun moved(dx: Float, dy: Float) = copy(box = box.offset(dx, dy))
        override fun fit(to: Box): PdfItem {
            val w = to.w.coerceAtLeast(8f)
            return copy(box = Box(to.l, to.t, to.l + w, to.t + w * box.h / box.w.coerceAtLeast(0.01f)))
        }
    }

    /** A black-out area. Pages with one are rebuilt as images on save, so the text underneath is really gone. */
    data class Redact(override val id: Long, override val page: Int, val box: Box, override val orig: Int = -1) : PdfItem() {
        override fun frame() = box
        override val isAnnotation get() = false
        override fun moved(dx: Float, dy: Float) = copy(box = box.offset(dx, dy))
        override fun fit(to: Box) = copy(box = to.norm())
    }
}

enum class FieldKind { Text, Check, Radio, Choice }

data class FieldWidget(val page: Int, val box: Box, val on: String?)

data class FormField(
    val name: String, val label: String, val kind: FieldKind, val value: String, val options: List<String>,
    val readOnly: Boolean, val multiline: Boolean, val widgets: List<FieldWidget>,
)

data class Glyph(val box: Box, val text: String, val line: Int)

data class TextLine(
    val box: Box, val text: String, val baseline: Float, val x: Float, val size: Float, val font: PdfFont,
    val bold: Boolean, val italic: Boolean, val color: Int, val first: Int, val last: Int,
)

class PageText(val glyphs: List<Glyph>, val lines: List<TextLine>) {
    /** Selection boxes for glyphs [a]..[b], one per line. */
    fun boxes(a: Int, b: Int): List<Box> {
        if (glyphs.isEmpty()) return emptyList()
        val lo = min(a, b).coerceIn(0, glyphs.lastIndex)
        val hi = max(a, b).coerceIn(0, glyphs.lastIndex)
        val out = ArrayList<Box>()
        var cur: Box? = null
        var line = -1
        for (i in lo..hi) {
            val g = glyphs[i]
            if (g.text.isBlank() && cur == null) continue
            if (g.line != line) { cur?.let(out::add); cur = g.box; line = g.line } else cur = cur?.union(g.box) ?: g.box
        }
        cur?.let(out::add)
        return out
    }

    /** The text of glyphs [a]..[b], with a line break between lines. */
    fun textOf(a: Int, b: Int): String {
        if (glyphs.isEmpty()) return ""
        val lo = min(a, b).coerceIn(0, glyphs.lastIndex)
        val hi = max(a, b).coerceIn(0, glyphs.lastIndex)
        val sb = StringBuilder()
        for (i in lo..hi) {
            if (i > lo && glyphs[i].line != glyphs[i - 1].line) sb.append('\n')
            sb.append(glyphs[i].text)
        }
        return sb.toString().trim()
    }

    fun nearest(x: Float, y: Float): Int {
        var best = -1
        var bd = Float.MAX_VALUE
        glyphs.forEachIndexed { i, g ->
            val dx = max(0f, max(g.box.l - x, x - g.box.r))
            val dy = max(0f, max(g.box.t - y, y - g.box.b))
            val d = dx * dx + dy * dy * 4
            if (d < bd) { bd = d; best = i }
        }
        return if (bd <= 40f * 40f) best else -1
    }

    fun lineAt(x: Float, y: Float): TextLine? = lines.firstOrNull { it.box.contains(x, y, 2f) }
}

/** Maps between a page's PDF user space and the page as shown. */
class Geo(page: PDPage) {
    val box: PDRectangle = page.cropBox
    val rot = ((page.rotation % 360) + 360) % 360
    private val sideways = rot == 90 || rot == 270
    val dw: Float = if (sideways) box.height else box.width
    val dh: Float = if (sideways) box.width else box.height

    /** Shown point (top-left origin, y down) to user space. */
    fun user(x: Float, y: Float): Pt = when (rot) {
        90 -> Pt(box.lowerLeftX + y, box.lowerLeftY + x)
        180 -> Pt(box.upperRightX - x, box.lowerLeftY + y)
        270 -> Pt(box.upperRightX - y, box.upperRightY - x)
        else -> Pt(box.lowerLeftX + x, box.upperRightY - y)
    }

    /** User space point to shown point. */
    fun shown(ux: Float, uy: Float): Pt = when (rot) {
        90 -> Pt(uy - box.lowerLeftY, ux - box.lowerLeftX)
        180 -> Pt(box.upperRightX - ux, uy - box.lowerLeftY)
        270 -> Pt(box.upperRightY - uy, box.upperRightX - ux)
        else -> Pt(ux - box.lowerLeftX, box.upperRightY - uy)
    }

    fun shown(r: PDRectangle): Box {
        val a = shown(r.lowerLeftX, r.lowerLeftY)
        val b = shown(r.upperRightX, r.upperRightY)
        return Box(a.x, a.y, b.x, b.y).norm()
    }

    fun userRect(b: Box): PDRectangle {
        val p = listOf(user(b.l, b.t), user(b.r, b.t), user(b.l, b.b), user(b.r, b.b))
        val x0 = p.minOf { it.x }
        val y0 = p.minOf { it.y }
        return PDRectangle(x0, y0, p.maxOf { it.x } - x0, p.maxOf { it.y } - y0)
    }

    /**
     * Content-stream matrix from "shown, y up" space (origin bottom-left of the page as shown) to user space.
     * Drawing after cs.transform(matrix()) lands upright on the page whatever its /Rotate.
     */
    fun matrix(): Matrix = when (rot) {
        90 -> Matrix(0f, 1f, -1f, 0f, box.lowerLeftX + dh, box.lowerLeftY)
        180 -> Matrix(-1f, 0f, 0f, -1f, box.upperRightX, box.upperRightY)
        270 -> Matrix(0f, -1f, 1f, 0f, box.lowerLeftX, box.upperRightY)
        else -> Matrix(1f, 0f, 0f, 1f, box.lowerLeftX, box.lowerLeftY)
    }
}

/** Guesses a standard font (and bold/italic) from an embedded font name like "ABCDEF+TimesNewRomanPS-BoldMT". */
fun guessFont(raw: String?): Triple<PdfFont, Boolean, Boolean> {
    val n = (raw ?: "").substringAfter('+').lowercase()
    val font = when {
        listOf("courier", "mono", "consol", "menlo", "typewriter").any { it in n } -> PdfFont.Courier
        "sans" !in n && listOf("times", "serif", "roman", "georgia", "garamond", "cambria", "minion", "palatino", "book", "baskerville", "caslon", "century").any { it in n } -> PdfFont.Times
        else -> PdfFont.Helvetica
    }
    val bold = listOf("bold", "black", "heavy", "semibold", "demi").any { it in n }
    val italic = "italic" in n || "oblique" in n
    return Triple(font, bold, italic)
}

class PdfLockedException : Exception("This PDF is protected with a password.")

/**
 * An editing session: a private working copy of the PDF, opened with PdfBox for reading text, annotations and
 * form fields. The original file is never touched until a save. All calls must run on [pdfBoxThread].
 */
class PdfSession private constructor(val work: File, private val doc: PDDocument) : Closeable {
    val pageCount = doc.numberOfPages
    val annotations: List<PdfItem> = runCatching { loadAnnotations() }.getOrDefault(emptyList())
    val fields: List<FormField> = runCatching { loadFields() }.getOrDefault(emptyList())
    // getAcroForm(null): read the form as it is, without PdfBox adding default fonts (not needed for reading).
    val xfa: Boolean = runCatching { doc.documentCatalog.getAcroForm(null)?.xfaIsDynamic() == true }.getOrDefault(false)
    val signed: Boolean = runCatching { doc.documentCatalog.getAcroForm(null)?.isSignaturesExist == true }.getOrDefault(false)
    private val texts = HashMap<Int, PageText>()

    fun text(page: Int): PageText = texts.getOrPut(page) {
        runCatching { extract(page) }.getOrElse { PageText(emptyList(), emptyList()) }
    }

    override fun close() {
        runCatching { doc.close() }
    }

    /** Closes and deletes the working copy. */
    fun discard() {
        close()
        work.delete()
    }

    private fun loadAnnotations(): List<PdfItem> {
        val out = ArrayList<PdfItem>()
        for (pi in 0 until doc.numberOfPages) {
            val page = doc.getPage(pi)
            val g = Geo(page)
            page.annotations.forEachIndexed { idx, a ->
                if (a.isHidden || a.isNoView) return@forEachIndexed
                runCatching { toItem(a, pi, idx, g) }.getOrNull()?.let(out::add)
            }
        }
        return out
    }

    private fun colorOf(a: PDAnnotation, fallback: Int): Int =
        runCatching { a.color?.let { 0xFF000000.toInt() or it.toRGB() } }.getOrNull() ?: fallback

    private fun borderWidth(a: PDAnnotation): Float {
        val bs = (a as? PDAnnotationMarkup)?.borderStyle
        if (bs != null && a.cosObject.containsKey(COSName.BS)) return bs.width
        val arr = a.border
        if (arr != null && arr.size() >= 3) (arr.getObject(2) as? COSNumber)?.let { return it.floatValue() }
        return 1f
    }

    private fun toItem(a: PDAnnotation, pi: Int, idx: Int, g: Geo): PdfItem? {
        val id = PdfIds.next()
        val rect = a.rectangle ?: return null
        return when (a.subtype) {
            PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT, PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE, PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT -> {
                val m = a as? PDAnnotationTextMarkup ?: return null
                val kind = when (a.subtype) {
                    PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT -> MarkupKind.Highlight
                    PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE -> MarkupKind.Underline
                    else -> MarkupKind.Strike
                }
                val q = m.quadPoints
                val boxes = if (q != null && q.size >= 8) q.toList().chunked(8).filter { it.size == 8 }.map { c ->
                    Box.of((0 until 4).map { k -> g.shown(c[k * 2], c[k * 2 + 1]) })
                } else listOf(g.shown(rect))
                PdfItem.Markup(id, pi, kind, boxes, colorOf(a, 0xFFFFE600.toInt()), m.contents ?: "", idx)
            }
            "Ink" -> {
                val m = a as? PDAnnotationMarkup ?: return null
                val list = m.inkList ?: return null
                val strokes = list.map { s -> s.toList().chunked(2).filter { it.size == 2 }.map { g.shown(it[0], it[1]) } }.filter { it.isNotEmpty() }
                if (strokes.isEmpty()) return null
                val op = m.constantOpacity.takeIf { it in 0.05f..1f } ?: 1f
                PdfItem.Ink(id, pi, strokes, colorOf(a, 0xFF000000.toInt()), borderWidth(a), op, idx)
            }
            PDAnnotationSquareCircle.SUB_TYPE_SQUARE, PDAnnotationSquareCircle.SUB_TYPE_CIRCLE -> {
                val m = a as? PDAnnotationSquareCircle ?: return null
                val w = borderWidth(a)
                val rd = runCatching { m.rectDifferences }.getOrNull()?.takeIf { it.size == 4 } ?: floatArrayOf(0f, 0f, 0f, 0f)
                val inner = PDRectangle(rect.lowerLeftX + rd[0], rect.lowerLeftY + rd[3],
                    rect.width - rd[0] - rd[2], rect.height - rd[1] - rd[3])
                val f = g.shown(inner).inset(w / 2)
                val fill = runCatching { m.interiorColor?.let { (0xFF000000.toInt() or it.toRGB()) } }.getOrNull() ?: 0
                PdfItem.Shape(id, pi, if (a.subtype == PDAnnotationSquareCircle.SUB_TYPE_SQUARE) ShapeKind.Rect else ShapeKind.Ellipse,
                    Pt(f.l, f.t), Pt(f.r, f.b), colorOf(a, 0xFF000000.toInt()), fill, w, idx)
            }
            PDAnnotationLine.SUB_TYPE -> {
                val m = a as? PDAnnotationLine ?: return null
                val l = m.line ?: return null
                if (l.size < 4) return null
                val end = m.endPointEndingStyle
                val arrow = end == PDAnnotationLine.LE_OPEN_ARROW || end == PDAnnotationLine.LE_CLOSED_ARROW
                PdfItem.Shape(id, pi, if (arrow) ShapeKind.Arrow else ShapeKind.Line, g.shown(l[0], l[1]), g.shown(l[2], l[3]),
                    colorOf(a, 0xFF000000.toInt()), 0, borderWidth(a), idx)
            }
            PDAnnotationText.SUB_TYPE -> {
                val r = g.shown(rect)
                PdfItem.Note(id, pi, Pt(r.l, r.t), a.contents ?: "", colorOf(a, 0xFFFFCC00.toInt()), idx)
            }
            "FreeText" -> {
                val m = a as? PDAnnotationMarkup ?: return null
                val da = m.defaultAppearance ?: ""
                val size = Regex("""([\d.]+)\s+Tf""").find(da)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0 } ?: 12f
                val rgb = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+rg""").find(da)?.groupValues
                val color = if (rgb != null) {
                    fun c(i: Int) = ((rgb[i].toFloatOrNull() ?: 0f).coerceIn(0f, 1f) * 255).toInt()
                    0xFF000000.toInt() or (c(1) shl 16) or (c(2) shl 8) or c(3)
                } else 0xFF000000.toInt()
                val fontName = Regex("""/(\S+)\s+[\d.]+\s+Tf""").find(da)?.groupValues?.get(1) ?: ""
                val font = when {
                    fontName.startsWith("Cour", true) -> PdfFont.Courier
                    fontName.startsWith("Ti", true) || fontName.startsWith("Times", true) -> PdfFont.Times
                    else -> PdfFont.Helvetica
                }
                val bold = fontName.contains("Bo", false) || fontName.contains("Bold", true)
                PdfItem.TextBox(id, pi, g.shown(rect), a.contents ?: "", size, color, font, bold, annot = true, orig = idx)
            }
            else -> null
        }
    }

    private fun loadFields(): List<FormField> {
        val form = doc.documentCatalog.getAcroForm(null) ?: return emptyList()
        val pageOf = HashMap<COSBase, Int>()
        for (pi in 0 until doc.numberOfPages) {
            val arr = doc.getPage(pi).cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            for (k in 0 until arr.size()) arr.getObject(k)?.let { pageOf[it] = pi }
        }
        val out = ArrayList<FormField>()
        for (f in form.fieldTree) {
            if (f is PDNonTerminalField || f is PDPushButton || f is PDSignatureField) continue
            val kind = when (f) {
                is PDTextField -> FieldKind.Text
                is PDCheckBox -> FieldKind.Check
                is PDRadioButton -> FieldKind.Radio
                is PDChoice -> FieldKind.Choice
                else -> continue
            }
            val widgets = f.widgets.mapNotNull { w ->
                val pi = pageOf[w.cosObject] ?: w.page?.let { p -> doc.pages.indexOf(p) } ?: -1
                if (pi < 0) return@mapNotNull null
                val r = w.rectangle ?: return@mapNotNull null
                val on = runCatching {
                    w.appearance?.normalAppearance?.takeIf { it.isSubDictionary }?.subDictionary?.keys
                        ?.firstOrNull { it.name != "Off" }?.name
                }.getOrNull()
                FieldWidget(pi, Geo(doc.getPage(pi)).shown(r), on)
            }
            if (widgets.isEmpty()) continue
            val value = runCatching {
                when (f) {
                    is PDCheckBox -> if (f.isChecked) f.onValue else "Off"
                    is PDRadioButton -> f.value ?: "Off"
                    is PDChoice -> f.value.firstOrNull() ?: ""
                    else -> f.valueAsString ?: ""
                }
            }.getOrDefault("")
            val options = runCatching {
                when (f) {
                    is PDRadioButton -> widgets.mapNotNull { it.on }.distinct().ifEmpty { f.onValues.toList() }
                    is PDChoice -> f.options
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
            val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: f.fullyQualifiedName ?: "Field"
            out += FormField(f.fullyQualifiedName ?: label, label, kind, value, options, f.isReadOnly,
                (f as? PDTextField)?.isMultiline == true, widgets)
        }
        return out
    }

    private fun extract(page: Int): PageText {
        val g = Geo(doc.getPage(page))
        val s = Collector(g)
        s.startPage = page + 1
        s.endPage = page + 1
        s.getText(doc)
        s.flush()
        return PageText(s.glyphs, s.lines)
    }

    /** Collects glyph boxes, grouped into lines, with each line's font, size and colour. */
    private class Collector(val g: Geo) : PDFTextStripper() {
        val glyphs = ArrayList<Glyph>()
        val lines = ArrayList<TextLine>()
        private val colors = IdentityHashMap<TextPosition, Int>()
        private val cur = ArrayList<TextPosition>()

        init {
            sortByPosition = true
            runCatching {
                addOperator(SetNonStrokingColorSpace())
                addOperator(SetNonStrokingColor())
                addOperator(SetNonStrokingColorN())
                addOperator(SetNonStrokingDeviceRGBColor())
                addOperator(SetNonStrokingDeviceGrayColor())
                addOperator(SetNonStrokingDeviceCMYKColor())
            }
        }

        override fun processTextPosition(text: TextPosition) {
            super.processTextPosition(text)
            runCatching { colors[text] = 0xFF000000.toInt() or graphicsState.nonStrokingColor.toRGB() }
        }

        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
            cur.addAll(textPositions)
        }

        override fun writeWordSeparator() {}
        override fun writeLineSeparator() = flush()
        override fun writeParagraphEnd() = flush()

        private class G(val box: Box, val text: String, val base: Float, val x: Float, val size: Float, val p: TextPosition)

        private fun glyph(p: TextPosition): G? {
            val m = p.textMatrix
            val ux = m.translateX + g.box.lowerLeftX
            val uy = m.translateY + g.box.lowerLeftY
            val ex = p.endX + g.box.lowerLeftX
            val ey = p.endY + g.box.lowerLeftY
            val c = m.shearX
            val d = m.scaleY
            val size = sqrt(c * c + d * d)
            if (size < 0.5f) return null
            val ux1 = c / size
            val uy1 = d / size
            val fd = runCatching { p.font.fontDescriptor }.getOrNull()
            val asc = (fd?.ascent?.div(1000f) ?: 0.8f).let { if (it <= 0.3f || it > 1.2f) 0.8f else it.coerceIn(0.7f, 0.95f) }
            val desc = (fd?.descent?.div(1000f) ?: -0.21f).let { if (it >= 0f || it < -0.6f) -0.21f else it.coerceIn(-0.3f, -0.1f) }
            val pts = listOf(
                g.shown(ux + ux1 * size * desc, uy + uy1 * size * desc),
                g.shown(ux + ux1 * size * asc, uy + uy1 * size * asc),
                g.shown(ex + ux1 * size * desc, ey + uy1 * size * desc),
                g.shown(ex + ux1 * size * asc, ey + uy1 * size * asc),
            )
            val origin = g.shown(ux, uy)
            return G(Box.of(pts), p.unicode ?: "", origin.y, origin.x, size, p)
        }

        fun flush() {
            if (cur.isEmpty()) return
            val gs = cur.mapNotNull { glyph(it) }
            cur.clear()
            if (gs.isEmpty()) return
            // Split a "line" where there's a wide gap (columns, tables), so each part edits on its own.
            var start = 0
            for (i in 1..gs.size) {
                val split = i == gs.size || (gs[i].box.l - gs[i - 1].box.r) > max(gs[i].size, gs[i - 1].size) * 2.5f ||
                    abs(gs[i].base - gs[i - 1].base) > gs[i].size * 0.6f
                if (split) { addLine(gs.subList(start, i)); start = i }
            }
        }

        private fun addLine(gs: List<G>) {
            val line = lines.size
            val first = glyphs.size
            val sb = StringBuilder()
            gs.forEachIndexed { i, x ->
                if (i > 0) {
                    val gap = x.box.l - gs[i - 1].box.r
                    if (gap > x.size * 0.2f && !sb.endsWith(" ") && !x.text.startsWith(" ")) {
                        sb.append(' ')
                        glyphs += Glyph(Box(gs[i - 1].box.r, x.box.t, x.box.l, x.box.b), " ", line)
                    }
                }
                sb.append(x.text)
                glyphs += Glyph(x.box, x.text, line)
            }
            val text = sb.toString().trimEnd()
            if (text.isBlank()) return
            val main = gs.groupBy { it.size }.maxByOrNull { it.value.size }!!.value.first()
            val (font, bold, italic) = guessFont(runCatching { main.p.font.name }.getOrNull())
            val box = gs.map { it.box }.reduce { a, b -> a.union(b) }
            lines += TextLine(box, text, main.base, gs.first().x, main.size, font, bold, italic,
                colors[main.p] ?: 0xFF000000.toInt(), first, glyphs.lastIndex)
        }
    }

    companion object {
        private fun dir(ctx: Context) = File(ctx.cacheDir, "pdf-edit").apply { mkdirs() }

        fun newWorkFile(ctx: Context) = File(dir(ctx), "work-${System.nanoTime()}.pdf")

        /** Copies the PDF into a private working file and opens it. */
        fun open(ctx: Context, uri: Uri, path: String?): PdfSession {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            // Clear working copies left behind by earlier sessions.
            dir(ctx).listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 6 * 3600_000L) it.delete() }
            val work = newWorkFile(ctx)
            if (path != null) File(path).copyTo(work, overwrite = true)
            else ctx.contentResolver.openInputStream(uri)!!.use { i -> work.outputStream().use { i.copyTo(it) } }
            return try { from(ctx, work) } catch (e: Exception) { work.delete(); throw e }
        }

        fun from(ctx: Context, work: File): PdfSession {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            return load(work)
        }

        /** Opens [work] without the Android setup (used by [from] and by JVM tests). */
        internal fun load(work: File): PdfSession {
            val doc = try { PDDocument.load(work) } catch (e: InvalidPasswordException) { throw PdfLockedException() }
            return try { PdfSession(work, doc) } catch (e: Exception) { doc.close(); throw e }
        }
    }
}
