package com.files.shatheitguy.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.Ox

/** Font names the editors offer, and the closest Android typeface for each. */
object OfficeFonts {
    val list = listOf(
        "Aptos", "Calibri", "Calibri Light", "Arial", "Arial Black", "Helvetica", "Segoe UI", "Roboto", "Verdana", "Tahoma",
        "Trebuchet MS", "Century Gothic", "Franklin Gothic", "Gill Sans", "Times New Roman", "Cambria", "Georgia", "Garamond",
        "Book Antiqua", "Palatino Linotype", "Constantia", "Courier New", "Consolas", "Lucida Console", "Comic Sans MS", "Impact",
    )
    val sizes = listOf(8f, 9f, 10f, 10.5f, 11f, 12f, 14f, 16f, 18f, 20f, 22f, 24f, 26f, 28f, 32f, 36f, 40f, 44f, 48f, 54f, 60f, 66f, 72f)

    private val serif = setOf(
        "times new roman", "times", "cambria", "georgia", "garamond", "book antiqua", "palatino linotype", "palatino", "constantia",
        "baskerville old face", "bookman old style", "century", "century schoolbook", "goudy old style", "perpetua", "rockwell",
        "sylfaen", "cambria math", "noto serif", "liberation serif", "droid serif", "minion pro", "aptos serif",
    )
    private val mono = setOf("courier new", "courier", "consolas", "lucida console", "cascadia code", "cascadia mono", "menlo", "monaco", "aptos mono", "roboto mono", "source code pro")
    private val cursive = setOf("comic sans ms", "segoe print", "segoe script", "brush script mt", "lucida handwriting", "bradley hand itc")

    private fun kind(name: String?): Int {
        val n = name?.trim()?.lowercase() ?: return 0
        return when {
            n in mono || n.contains("mono") || n.contains("courier") -> 2
            n in serif || n.contains("serif") && !n.contains("sans") -> 1
            n in cursive -> 3
            else -> 0
        }
    }

    fun family(name: String?): FontFamily? = when (kind(name)) {
        1 -> FontFamily.Serif; 2 -> FontFamily.Monospace; 3 -> FontFamily.Cursive
        else -> if (name == null) null else FontFamily.SansSerif
    }

    fun heavy(name: String?) = name?.lowercase()?.let { it.contains("black") || it == "impact" } == true

    fun typeface(name: String?, bold: Boolean, italic: Boolean): android.graphics.Typeface {
        val base = when (kind(name)) {
            1 -> android.graphics.Typeface.SERIF; 2 -> android.graphics.Typeface.MONOSPACE
            3 -> android.graphics.Typeface.create("cursive", android.graphics.Typeface.NORMAL)
            else -> android.graphics.Typeface.SANS_SERIF
        }
        val style = when { bold && italic -> android.graphics.Typeface.BOLD_ITALIC; bold -> android.graphics.Typeface.BOLD; italic -> android.graphics.Typeface.ITALIC; else -> android.graphics.Typeface.NORMAL }
        return android.graphics.Typeface.create(base, style)
    }

    /** Next size up or down the list, like Word's Grow / Shrink Font. */
    fun step(sz: Float, up: Boolean): Float =
        if (up) sizes.firstOrNull { it > sz + 0.01f } ?: (sz + 12f).coerceAtMost(1638f)
        else sizes.lastOrNull { it < sz - 0.01f } ?: (sz - 1f).coerceAtLeast(1f)

    fun fmt(sz: Float): String = if (sz % 1f == 0f) sz.toInt().toString() else ((sz * 10).toInt() / 10f).toString()
}

/** Office's colour picker: theme colours with lighter/darker shades, then the standard colours. */
object OfficeColors {
    val theme = listOf(0xFFFFFFFF, 0xFF000000, 0xFFE7E6E6, 0xFF44546A, 0xFF4472C4, 0xFFED7D31, 0xFFA5A5A5, 0xFFFFC000, 0xFF5B9BD5, 0xFF70AD47).map { it.toInt() }
    val standard = listOf(0xFFC00000, 0xFFFF0000, 0xFFFFC000, 0xFFFFFF00, 0xFF92D050, 0xFF00B050, 0xFF00B0F0, 0xFF0070C0, 0xFF002060, 0xFF7030A0).map { it.toInt() }
    private val shades = listOf(0.8f, 0.6f, 0.4f, -0.25f, -0.5f)
    val rows: List<List<Int>> = listOf(theme) + shades.map { t ->
        theme.mapIndexed { i, c ->
            // White gets darker shades and black lighter ones, as in Office.
            val tt = when (i) { 0 -> -kotlin.math.abs(t) * 0.5f; 1 -> kotlin.math.abs(t) * 0.75f; else -> t }
            Ox.tint(c, tt)
        }
    } + listOf(standard)

    fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)
}

/** The glyphs drawn on toolbar keys. */
enum class G {
    AlignL, AlignC, AlignR, AlignJ, Bullets, Numbers, IndentMore, IndentLess, Undo, Redo, Table, PageBreak, Picture, Find,
    LineSpacing, VTop, VMid, VBottom, Wrap, Merge, BorderAll, BorderOut, BorderNone, RowAdd, RowDel, ColAdd, ColDel,
    TextBox, Rect, RoundRect, Ellipse, Arrow, Line, Trash, SlideAdd, SlideDup, Up, Down, Paragraph, Clear, Range,
}

private fun DrawScope.glyph(g: G, col: Color) {
    val w = size.width; val h = size.height
    val s = Stroke(width = w * 0.085f, cap = StrokeCap.Round)
    val thin = Stroke(width = w * 0.065f, cap = StrokeCap.Round)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, st: Stroke = s) = drawLine(col, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), st.width, StrokeCap.Round)
    fun rows(xs: List<Pair<Float, Float>>) { val n = xs.size; xs.forEachIndexed { i, (a, b) -> val y = 0.2f + 0.6f * i / (n - 1); line(a, y, b, y) } }
    fun path(vararg pts: Pair<Float, Float>, close: Boolean = false, fill: Boolean = false) {
        val p = Path(); pts.forEachIndexed { i, (x, y) -> if (i == 0) p.moveTo(x * w, y * h) else p.lineTo(x * w, y * h) }
        if (close) p.close()
        if (fill) drawPath(p, col) else drawPath(p, col, style = s)
    }
    fun box(l: Float, t: Float, r: Float, b: Float, st: Stroke = thin) = drawRect(col, Offset(l * w, t * h), Size((r - l) * w, (b - t) * h), style = st)
    when (g) {
        G.AlignL -> rows(listOf(0.1f to 0.9f, 0.1f to 0.6f, 0.1f to 0.9f, 0.1f to 0.6f))
        G.AlignC -> rows(listOf(0.1f to 0.9f, 0.25f to 0.75f, 0.1f to 0.9f, 0.25f to 0.75f))
        G.AlignR -> rows(listOf(0.1f to 0.9f, 0.4f to 0.9f, 0.1f to 0.9f, 0.4f to 0.9f))
        G.AlignJ -> rows(listOf(0.1f to 0.9f, 0.1f to 0.9f, 0.1f to 0.9f, 0.1f to 0.6f))
        G.Bullets -> for (i in 0..2) { val y = 0.22f + 0.28f * i; drawCircle(col, w * 0.07f, Offset(0.15f * w, y * h)); line(0.35f, y, 0.9f, y) }
        G.Numbers -> for (i in 0..2) {
            val y = 0.22f + 0.28f * i
            line(0.12f, y - 0.08f, 0.17f, y - 0.11f, thin); line(0.17f, y - 0.11f, 0.17f, y + 0.09f, thin)
            line(0.35f, y, 0.9f, y)
        }
        G.IndentMore, G.IndentLess -> {
            rows(listOf(0.1f to 0.9f, 0.45f to 0.9f, 0.45f to 0.9f, 0.1f to 0.9f))
            if (g == G.IndentMore) path(0.1f to 0.33f, 0.28f to 0.5f, 0.1f to 0.67f) else path(0.3f to 0.33f, 0.12f to 0.5f, 0.3f to 0.67f)
        }
        G.Undo, G.Redo -> {
            val flip = g == G.Redo
            fun x(v: Float) = if (flip) 1f - v else v
            val p = Path()
            p.moveTo(x(0.25f) * w, 0.42f * h)
            p.lineTo(x(0.62f) * w, 0.42f * h)
            p.cubicTo(x(0.95f) * w, 0.42f * h, x(0.95f) * w, 0.85f * h, x(0.62f) * w, 0.85f * h)
            p.lineTo(x(0.4f) * w, 0.85f * h)
            drawPath(p, col, style = s)
            path(x(0.42f) to 0.22f, x(0.2f) to 0.42f, x(0.42f) to 0.62f)
        }
        G.Table -> { box(0.1f, 0.15f, 0.9f, 0.85f, s); line(0.1f, 0.42f, 0.9f, 0.42f, thin); line(0.1f, 0.63f, 0.9f, 0.63f, thin); line(0.37f, 0.15f, 0.37f, 0.85f, thin); line(0.63f, 0.15f, 0.63f, 0.85f, thin) }
        G.PageBreak -> { path(0.2f to 0.1f, 0.2f to 0.35f, 0.8f to 0.35f, 0.8f to 0.1f); path(0.2f to 0.9f, 0.2f to 0.65f, 0.8f to 0.65f, 0.8f to 0.9f); for (i in 0..3) line(0.08f + i * 0.25f, 0.5f, 0.18f + i * 0.25f, 0.5f, thin) }
        G.Picture -> { box(0.1f, 0.18f, 0.9f, 0.82f, s); path(0.15f to 0.75f, 0.4f to 0.45f, 0.58f to 0.65f, 0.7f to 0.52f, 0.86f to 0.75f); drawCircle(col, w * 0.07f, Offset(0.68f * w, 0.35f * h)) }
        G.Find -> { drawCircle(col, w * 0.25f, Offset(0.42f * w, 0.42f * h), style = s); line(0.6f, 0.6f, 0.88f, 0.88f) }
        G.LineSpacing -> { rows(listOf(0.45f to 0.92f, 0.45f to 0.92f, 0.45f to 0.92f)); line(0.2f, 0.15f, 0.2f, 0.85f, thin); path(0.08f to 0.3f, 0.2f to 0.15f, 0.32f to 0.3f); path(0.08f to 0.7f, 0.2f to 0.85f, 0.32f to 0.7f) }
        G.VTop -> { line(0.1f, 0.12f, 0.9f, 0.12f); line(0.5f, 0.3f, 0.5f, 0.88f, thin); path(0.32f to 0.48f, 0.5f to 0.3f, 0.68f to 0.48f) }
        G.VMid -> { line(0.1f, 0.5f, 0.9f, 0.5f); line(0.5f, 0.08f, 0.5f, 0.35f, thin); line(0.5f, 0.65f, 0.5f, 0.92f, thin); path(0.35f to 0.2f, 0.5f to 0.35f, 0.65f to 0.2f); path(0.35f to 0.8f, 0.5f to 0.65f, 0.65f to 0.8f) }
        G.VBottom -> { line(0.1f, 0.88f, 0.9f, 0.88f); line(0.5f, 0.12f, 0.5f, 0.7f, thin); path(0.32f to 0.52f, 0.5f to 0.7f, 0.68f to 0.52f) }
        G.Wrap -> { line(0.1f, 0.2f, 0.9f, 0.2f); val p = Path(); p.moveTo(0.1f * w, 0.5f * h); p.lineTo(0.7f * w, 0.5f * h); p.cubicTo(0.95f * w, 0.5f * h, 0.95f * w, 0.8f * h, 0.7f * w, 0.8f * h); p.lineTo(0.45f * w, 0.8f * h); drawPath(p, col, style = s); path(0.55f to 0.68f, 0.43f to 0.8f, 0.55f to 0.92f); line(0.1f, 0.8f, 0.28f, 0.8f) }
        G.Merge -> { box(0.08f, 0.2f, 0.92f, 0.8f, s); path(0.22f to 0.38f, 0.38f to 0.5f, 0.22f to 0.62f); path(0.78f to 0.38f, 0.62f to 0.5f, 0.78f to 0.62f); line(0.08f, 0.5f, 0.38f, 0.5f, thin); line(0.62f, 0.5f, 0.92f, 0.5f, thin) }
        G.BorderAll -> { box(0.12f, 0.12f, 0.88f, 0.88f, s); line(0.5f, 0.12f, 0.5f, 0.88f, s); line(0.12f, 0.5f, 0.88f, 0.5f, s) }
        G.BorderOut -> { box(0.12f, 0.12f, 0.88f, 0.88f, s); for (i in 0..3) { line(0.5f, 0.2f + i * 0.2f, 0.5f, 0.26f + i * 0.2f, thin); line(0.2f + i * 0.2f, 0.5f, 0.26f + i * 0.2f, 0.5f, thin) } }
        G.BorderNone -> { for (i in 0..4) { val v = 0.12f + i * 0.19f; line(v, 0.12f, v + 0.05f, 0.12f, thin); line(v, 0.88f, v + 0.05f, 0.88f, thin); line(0.12f, v, 0.12f, v + 0.05f, thin); line(0.88f, v, 0.88f, v + 0.05f, thin) } }
        G.RowAdd, G.RowDel -> { box(0.08f, 0.15f, 0.65f, 0.85f, thin); line(0.08f, 0.38f, 0.65f, 0.38f, thin); line(0.08f, 0.62f, 0.65f, 0.62f, thin); line(0.72f, 0.5f, 0.98f, 0.5f); if (g == G.RowAdd) line(0.85f, 0.37f, 0.85f, 0.63f) }
        G.ColAdd, G.ColDel -> { box(0.15f, 0.08f, 0.85f, 0.65f, thin); line(0.38f, 0.08f, 0.38f, 0.65f, thin); line(0.62f, 0.08f, 0.62f, 0.65f, thin); line(0.37f, 0.85f, 0.63f, 0.85f); if (g == G.ColAdd) line(0.5f, 0.72f, 0.5f, 0.98f) }
        G.TextBox -> { box(0.08f, 0.15f, 0.92f, 0.85f, thin); line(0.3f, 0.32f, 0.7f, 0.32f); line(0.5f, 0.32f, 0.5f, 0.7f) }
        G.Rect -> box(0.1f, 0.22f, 0.9f, 0.78f, s)
        G.RoundRect -> drawRoundRect(col, Offset(0.1f * w, 0.22f * h), Size(0.8f * w, 0.56f * h), androidx.compose.ui.geometry.CornerRadius(0.16f * w), style = s)
        G.Ellipse -> drawOval(col, Offset(0.1f * w, 0.2f * h), Size(0.8f * w, 0.6f * h), style = s)
        G.Arrow -> path(0.08f to 0.38f, 0.55f to 0.38f, 0.55f to 0.2f, 0.92f to 0.5f, 0.55f to 0.8f, 0.55f to 0.62f, 0.08f to 0.62f, close = true)
        G.Line -> line(0.12f, 0.85f, 0.88f, 0.15f)
        G.Trash -> { line(0.15f, 0.25f, 0.85f, 0.25f); path(0.25f to 0.25f, 0.3f to 0.9f, 0.7f to 0.9f, 0.75f to 0.25f); line(0.4f, 0.12f, 0.6f, 0.12f) }
        G.SlideAdd -> { box(0.05f, 0.2f, 0.75f, 0.72f, thin); line(0.8f, 0.72f, 0.8f, 0.98f); line(0.67f, 0.85f, 0.93f, 0.85f) }
        G.SlideDup -> { box(0.25f, 0.12f, 0.92f, 0.6f, thin); box(0.08f, 0.35f, 0.75f, 0.85f, s) }
        G.Up -> path(0.2f to 0.62f, 0.5f to 0.32f, 0.8f to 0.62f)
        G.Down -> path(0.2f to 0.38f, 0.5f to 0.68f, 0.8f to 0.38f)
        G.Paragraph -> { line(0.55f, 0.12f, 0.55f, 0.88f); line(0.75f, 0.12f, 0.75f, 0.88f); line(0.45f, 0.12f, 0.85f, 0.12f); drawArc(col, 90f, 180f, true, Offset(0.25f * w, 0.12f * h), Size(0.6f * w, 0.4f * h)) }
        G.Clear -> { line(0.2f, 0.2f, 0.65f, 0.2f); line(0.42f, 0.2f, 0.32f, 0.8f); line(0.6f, 0.55f, 0.9f, 0.85f, thin); line(0.9f, 0.55f, 0.6f, 0.85f, thin) }
        G.Range -> { box(0.1f, 0.1f, 0.9f, 0.9f, thin); drawRect(col.copy(alpha = 0.35f), Offset(0.1f * w, 0.1f * h), Size(0.5f * w, 0.5f * h)); drawCircle(col, w * 0.09f, Offset(0.6f * w, 0.6f * h)) }
    }
}

@Composable
fun Glyph(g: G, color: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) { glyph(g, color) }
}

/** The toolbar: one row of keys that scrolls sideways, on a bar the width of the screen. */
@Composable
fun RibbonBar(modifier: Modifier = Modifier, bottomInset: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val c = LocalIos.current
    val (bg, border, _) = glass()
    Column(modifier.fillMaxWidth().background(bg).blockTouches().then(if (bottomInset) Modifier.navigationBarsPadding() else Modifier)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(border))
        Row(
            Modifier.fillMaxWidth().height(52.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        @Suppress("UNUSED_EXPRESSION") c
    }
}

/** A toolbar key that may be on (highlighted), with any content. */
@Composable
fun RKey(on: Boolean = false, enabled: Boolean = true, width: Dp = 42.dp, onClick: () -> Unit, content: @Composable () -> Unit) {
    val c = LocalIos.current
    Box(Modifier.size(width = width, height = 48.dp).tap(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(
            Modifier.height(36.dp).widthIn(min = 36.dp).clip(RoundedCornerShape(9.dp))
                .background(if (on) c.accent.copy(alpha = 0.18f) else Color.Transparent).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.then(if (enabled) Modifier else Modifier.padding(0.dp)), contentAlignment = Alignment.Center) { content() }
        }
    }
}

@Composable
fun RGlyph(g: G, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    RKey(on, enabled, onClick = onClick) { Glyph(g, (if (on) c.accent else fg).copy(alpha = if (enabled) 1f else 0.3f)) }
}

/** A letter key such as B, I, U. */
@Composable
fun RLetter(
    label: String, on: Boolean = false, enabled: Boolean = true, weight: FontWeight? = null, style: FontStyle? = null,
    deco: TextDecoration? = null, shift: BaselineShift? = null, family: FontFamily? = null, onClick: () -> Unit,
) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    RKey(on, enabled, onClick = onClick) {
        Text(
            label, color = (if (on) c.accent else fg).copy(alpha = if (enabled) 1f else 0.3f), fontSize = 19.sp,
            fontWeight = weight ?: FontWeight.Medium, fontStyle = style, textDecoration = deco, fontFamily = family,
            style = androidx.compose.ui.text.TextStyle(baselineShift = shift),
        )
    }
}

/** A colour key: a letter or glyph with a bar of the current colour under it. */
@Composable
fun RColor(label: String, color: Color?, enabled: Boolean = true, glyph: G? = null, onClick: () -> Unit) {
    val (_, border, fg) = glass()
    RKey(enabled = enabled, onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (glyph != null) Glyph(glyph, fg.copy(alpha = if (enabled) 1f else 0.3f), 18.dp)
            else Text(label, color = fg.copy(alpha = if (enabled) 1f else 0.3f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.padding(top = 1.dp).size(width = 22.dp, height = 4.dp).clip(RoundedCornerShape(1.dp)).background(color ?: Color.Transparent).border(0.5.dp, border, RoundedCornerShape(1.dp)))
        }
    }
}

/** A drop-down field such as the font name or size. */
@Composable
fun RDrop(text: String, width: Dp = 108.dp, enabled: Boolean = true, family: FontFamily? = null, onClick: () -> Unit) {
    val c = LocalIos.current
    Row(
        Modifier.padding(horizontal = 3.dp).height(34.dp).width(width).clip(RoundedCornerShape(8.dp)).background(c.fill)
            .tap(enabled = enabled, onClick = onClick).padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = c.label.copy(alpha = if (enabled) 1f else 0.3f), fontSize = 14.sp, fontFamily = family, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("▾", color = c.secondary, fontSize = 12.sp)
    }
}

/** A short text button on the toolbar. */
@Composable
fun RText(text: String, on: Boolean = false, enabled: Boolean = true, color: Color? = null, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    Box(Modifier.height(48.dp).tap(enabled = enabled, onClick = onClick).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
        Text(
            text, color = (color ?: if (on) c.accent else fg).copy(alpha = if (enabled) 1f else 0.3f), fontSize = 15.sp, fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) c.accent.copy(alpha = 0.18f) else Color.Transparent).padding(horizontal = 9.dp, vertical = 7.dp),
        )
    }
}

@Composable
fun RSep() {
    val c = LocalIos.current
    Box(Modifier.padding(horizontal = 5.dp).width(0.5.dp).height(28.dp).background(c.separator))
}

/** A panel that opens above the toolbar for choices (fonts, colours…). It never takes the keyboard's focus. */
@Composable
fun RibbonPanel(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, maxHeight: Dp = 290.dp, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalIos.current
    val (bg, border, _) = glass()
    Column(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).shadow(14.dp, RoundedCornerShape(16.dp), clip = false)
            .clip(RoundedCornerShape(16.dp)).background(bg).border(0.5.dp, border, RoundedCornerShape(16.dp)).blockTouches()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = c.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("Done", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tap(onClick = onClose).padding(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()), content = content)
    }
}

/** The colour grid. [none] adds a first choice such as "Automatic" or "No Fill" that picks null. */
@Composable
fun ColorGrid(selected: Int?, none: String?, onPick: (Int?) -> Unit) {
    val c = LocalIos.current
    if (none != null) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(8.dp)).background(c.fill).tap { onPick(null) }.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(18.dp).clip(RoundedCornerShape(3.dp)).border(1.dp, c.secondary, RoundedCornerShape(3.dp)))
            Spacer(Modifier.width(10.dp))
            Text(none, color = c.label, fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (selected == null) Text("✓", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
    OfficeColors.rows.forEachIndexed { ri, row ->
        if (ri == OfficeColors.rows.lastIndex) {
            Text("Standard Colours", color = c.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(vertical = if (ri == 0) 0.dp else 1.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (col in row) Swatch(col, selected != null && (selected and 0xFFFFFF) == (col and 0xFFFFFF)) { onPick(col) }
        }
        if (ri == 0) Spacer(Modifier.height(6.dp))
    }
}

@Composable
fun Swatch(color: Int, on: Boolean, size: Dp = 28.dp, onClick: () -> Unit) {
    val c = LocalIos.current
    Box(
        Modifier.size(size).clip(RoundedCornerShape(5.dp)).background(Color(color))
            .border(if (on) 2.5.dp else 0.5.dp, if (on) c.accent else c.separator, RoundedCornerShape(5.dp)).tap(onClick = onClick),
    )
}

/** Font names, each shown in its own (closest) typeface. */
@Composable
fun FontList(current: String?, extra: List<String> = emptyList(), onPick: (String) -> Unit) {
    val c = LocalIos.current
    val names = (listOfNotNull(current) + extra + OfficeFonts.list).distinctBy { it.lowercase() }
    for (n in names) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap { onPick(n) }.padding(horizontal = 8.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                n, color = c.label, fontSize = 17.sp, fontFamily = OfficeFonts.family(n),
                fontWeight = if (OfficeFonts.heavy(n)) FontWeight.Black else null, modifier = Modifier.weight(1f),
            )
            if (n.equals(current, true)) Text("✓", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Font sizes as a grid of chips, plus a stepper. */
@Composable
fun SizeGrid(current: Float?, onPick: (Float) -> Unit) {
    val c = LocalIos.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        Chip("−", false) { onPick(OfficeFonts.step(current ?: 11f, false)) }
        Text(current?.let { OfficeFonts.fmt(it) + " pt" } ?: "—", color = c.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
        Chip("+", false) { onPick(OfficeFonts.step(current ?: 11f, true)) }
    }
    for (row in OfficeFonts.sizes.chunked(6)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in row) Box(Modifier.weight(1f)) { Chip(OfficeFonts.fmt(s), current != null && kotlin.math.abs(current - s) < 0.01f, fill = true) { onPick(s) } }
            repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
fun Chip(text: String, on: Boolean, fill: Boolean = false, onClick: () -> Unit) {
    val c = LocalIos.current
    Box(
        Modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).height(36.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) c.accent else c.fill).tap(onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (on) Color.White else c.label, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/** A list of text choices with a check by the current one. */
@Composable
fun ChoiceList(items: List<Pair<String, String>>, current: String?, onPick: (String) -> Unit) {
    val c = LocalIos.current
    for ((key, label) in items) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap { onPick(key) }.padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = c.label, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (key == current) Text("✓", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Pick a table size by tapping a cell of the grid. */
@Composable
fun TableSizePicker(onPick: (Int, Int) -> Unit) {
    val c = LocalIos.current
    var hr by remember { mutableIntStateOf(2) }
    var hc by remember { mutableIntStateOf(2) }
    Text("${hc + 1} × ${hr + 1} table — tap to choose, tap again to insert", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
    for (r in 0 until 8) {
        Row(Modifier.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (col in 0 until 8) {
                val on = r <= hr && col <= hc
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(4.dp)).background(if (on) c.accent.copy(alpha = 0.35f) else c.fill)
                        .border(0.5.dp, if (on) c.accent else c.separator, RoundedCornerShape(4.dp))
                        .tap { if (hr == r && hc == col) onPick(r + 1, col + 1) else { hr = r; hc = col } },
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.fillMaxWidth().clip(CircleShape).background(c.accent).tap { onPick(hr + 1, hc + 1) }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text("Insert ${hc + 1} × ${hr + 1} Table", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Undo history that keeps whole snapshots, dropping the oldest past [max] entries or [maxBytes]. */
class UndoStack<T>(private val max: Int = 40, private val maxBytes: Long = 64L shl 20, private val sizeOf: (T) -> Long = { 0L }) {
    private val undo = ArrayDeque<T>()
    private val redo = ArrayDeque<T>()
    var version by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    val canUndo get() = version.let { undo.isNotEmpty() }
    val canRedo get() = version.let { redo.isNotEmpty() }

    fun peekUndo(): T? = undo.lastOrNull()
    fun peekRedo(): T? = redo.lastOrNull()

    fun push(s: T) {
        undo.addLast(s)
        redo.clear()
        trim()
        version++
    }

    private fun trim() {
        while (undo.size > max) undo.removeFirst()
        var total = undo.sumOf { sizeOf(it) }
        while (undo.size > 1 && total > maxBytes) { total -= sizeOf(undo.removeFirst()) }
    }

    /** Steps back: [current] goes onto the redo list; returns the state to restore. */
    fun undo(current: T): T? {
        val s = undo.removeLastOrNull() ?: return null
        redo.addLast(current)
        version++
        return s
    }

    fun redo(current: T): T? {
        val s = redo.removeLastOrNull() ?: return null
        undo.addLast(current)
        trim()
        version++
        return s
    }

    fun clear() { undo.clear(); redo.clear(); version++ }
}
