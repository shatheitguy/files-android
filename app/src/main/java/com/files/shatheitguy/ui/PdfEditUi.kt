package com.files.shatheitguy.ui

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.Box
import com.files.shatheitguy.data.FieldKind
import com.files.shatheitguy.data.FieldWidget
import com.files.shatheitguy.data.FormField
import com.files.shatheitguy.data.MarkupKind
import com.files.shatheitguy.data.PageText
import com.files.shatheitguy.data.PdfFont
import com.files.shatheitguy.data.PdfIds
import com.files.shatheitguy.data.PdfItem
import com.files.shatheitguy.data.PdfWriter
import com.files.shatheitguy.data.Pt
import com.files.shatheitguy.data.ShapeKind
import com.files.shatheitguy.data.TextLayout
import com.files.shatheitguy.data.TextLine
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

// ---------- State ----------

internal enum class Cat(val label: String) { Comment("Comment"), EditText("Edit Text"), FillSign("Fill & Sign"), Pages("Pages"), More("More") }

internal enum class Tool(val label: String, val draws: Boolean = false) {
    Select("Select"),
    Highlight("Highlight", true), Underline("Underline", true), Strike("Strike", true),
    Pen("Draw", true), Eraser("Eraser", true), Shape("Shapes", true),
    Note("Note"), TextBox("Text Box"),
    EditText("Edit"), AddText("Add Text"),
    Fill("Fill"),
    Redact("Redact", true);

    val wantsText get() = this == Highlight || this == Underline || this == Strike || this == EditText
}

/** The items being edited, with undo/redo. [baseline] is what the saved file holds. */
internal class EditorModel {
    data class Snap(val items: List<PdfItem>, val fields: Map<String, String>)

    var items by mutableStateOf<List<PdfItem>>(emptyList())
    var fields by mutableStateOf<Map<String, String>>(emptyMap())
    var baseline: List<PdfItem> = emptyList()
        private set
    var formFields by mutableStateOf<List<FormField>>(emptyList())
        private set
    private val undoStack = mutableStateListOf<Snap>()
    private val redoStack = mutableStateListOf<Snap>()

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val dirty get() = fields.isNotEmpty() || items != baseline

    fun load(base: List<PdfItem>, form: List<FormField>) {
        baseline = base; items = base; fields = emptyMap(); formFields = form
        undoStack.clear(); redoStack.clear()
    }

    fun discard() {
        items = baseline; fields = emptyMap()
        undoStack.clear(); redoStack.clear()
    }

    fun checkpoint() {
        undoStack.add(Snap(items, fields))
        if (undoStack.size > 100) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun add(it: PdfItem) { checkpoint(); items = items + it }
    fun replace(it: PdfItem) { checkpoint(); items = items.map { x -> if (x.id == it.id) it else x } }
    fun remove(id: Long) { checkpoint(); items = items.filter { it.id != id } }
    /** Changes an item without an undo step (during a drag that already made one). */
    fun update(id: Long, f: (PdfItem) -> PdfItem) { items = items.map { if (it.id == id) f(it) else it } }
    fun setField(name: String, v: String) { checkpoint(); fields = fields + (name to v) }
    fun valueOf(f: FormField) = fields[f.name] ?: f.value

    fun undo() {
        if (undoStack.isEmpty()) return
        val s = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(Snap(items, fields))
        items = s.items; fields = s.fields
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val s = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(Snap(items, fields))
        items = s.items; fields = s.fields
    }
}

internal object Palette {
    val markup = listOf(0xFFFFE600, 0xFF7CE35B, 0xFF5AC8FA, 0xFFFF7EB9, 0xFFFFA64D).map { it.toInt() }
    val ink = listOf(0xFF000000, 0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00, 0xFF34C759, 0xFF007AFF, 0xFFAF52DE, 0xFFFFFFFF).map { it.toInt() }
    val note = listOf(0xFFFFCC00, 0xFF7CE35B, 0xFF5AC8FA, 0xFFFF7EB9, 0xFFFFA64D).map { it.toInt() }
}

internal data class TextSel(val page: Int, val a: Int, val b: Int)

/** Current options for each kind of tool. */
internal class ToolStyle {
    val colors = mutableStateMapOf(
        Tool.Highlight to Palette.markup[0], Tool.Underline to 0xFF34C759.toInt(), Tool.Strike to 0xFFFF3B30.toInt(),
        Tool.Pen to 0xFF007AFF.toInt(), Tool.Shape to 0xFFFF3B30.toInt(), Tool.Note to Palette.note[0],
        Tool.TextBox to 0xFF000000.toInt(), Tool.AddText to 0xFF000000.toInt(), Tool.EditText to 0xFF000000.toInt(),
    )
    var penWidth by mutableFloatStateOf(2f)
    var shapeWidth by mutableFloatStateOf(2f)
    var opacity by mutableFloatStateOf(1f)
    var fill by mutableStateOf(false)
    var shape by mutableStateOf(ShapeKind.Rect)
    var size by mutableFloatStateOf(12f)
    var font by mutableStateOf(PdfFont.Helvetica)
    var bold by mutableStateOf(false)

    fun color(t: Tool) = colors[t] ?: 0xFF000000.toInt()
}

/** Edit mode state shared by the viewer, the page overlays and the bars. */
internal class PdfEditorUi {
    val model = EditorModel()
    val style = ToolStyle()
    var editing by mutableStateOf(false)
    var cat by mutableStateOf<Cat?>(null)
    var tool by mutableStateOf(Tool.Select)
    var selected by mutableStateOf<Long?>(null)
    /** In-progress drawing, shown before it becomes an item. */
    var live by mutableStateOf<PdfItem?>(null)
    /** True while a finger is moving an item, so the viewer doesn't pan at the same time. */
    var dragging = false
    val texts = mutableStateMapOf<Int, PageText>()

    var onTapLine: (page: Int, line: TextLine?) -> Unit = { _, _ -> }
    var onEditItem: (PdfItem) -> Unit = {}
    var onNewNote: (page: Int, at: Pt) -> Unit = { _, _ -> }
    var onNewText: (page: Int, at: Pt, annot: Boolean) -> Unit = { _, _, _ -> }
    var onField: (FormField, FieldWidget) -> Unit = { _, _ -> }
    var onShowNote: (String) -> Unit = {}

    /** Text chosen with a long press in Select mode: glyphs [TextSel.a]..[TextSel.b] on [TextSel.page]. */
    var textSel by mutableStateOf<TextSel?>(null)

    val selectedItem get() = selected?.let { id -> model.items.firstOrNull { it.id == id } }

    fun reset() { cat = null; tool = Tool.Select; selected = null; live = null; dragging = false; textSel = null }
}

// ---------- Page overlay: drawing items and handling the tools ----------

private fun near(a: Pt, b: Pt, r: Float) = (a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) <= r * r

private fun segDist(p: Pt, a: Pt, b: Pt): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val l2 = dx * dx + dy * dy
    val t = if (l2 == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0f, 1f)
    val x = a.x + t * dx - p.x
    val y = a.y + t * dy - p.y
    return sqrt(x * x + y * y)
}

/** Whether a finger at [p] touches [it]; [tol] is the touch tolerance in points. */
private fun hits(it: PdfItem, p: Pt, tol: Float): Boolean = when (it) {
    is PdfItem.Ink -> it.strokes.any { s -> if (s.size == 1) near(s[0], p, tol + it.width) else s.zipWithNext().any { (a, b) -> segDist(p, a, b) <= tol + it.width / 2 } }
    is PdfItem.Shape -> if (it.kind == ShapeKind.Line || it.kind == ShapeKind.Arrow) segDist(p, it.a, it.b) <= tol + it.width
    else it.frame().contains(p.x, p.y, tol)
    is PdfItem.Markup -> it.boxes.any { b -> b.contains(p.x, p.y, tol / 3) }
    else -> it.frame().contains(p.x, p.y, tol / 2)
}

/** Expands glyph [i] to its whole word. */
private fun word(t: PageText, i: Int): Pair<Int, Int> {
    var a = i
    var b = i
    val line = t.glyphs[i].line
    while (a > 0 && t.glyphs[a - 1].line == line && t.glyphs[a - 1].text.isNotBlank()) a--
    while (b < t.glyphs.lastIndex && t.glyphs[b + 1].line == line && t.glyphs[b + 1].text.isNotBlank()) b++
    return a to b
}

@Composable
internal fun PageOverlay(ui: PdfEditorUi, page: Int, pw: Float, ph: Float, modifier: Modifier) {
    val c = LocalIos.current
    val accent = c.accent
    val red = c.red
    Canvas(
        modifier.pointerInput(ui, page, pw) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val s = size.width / pw
                fun pt(o: Offset) = Pt(o.x / s, o.y / s)
                val p0 = pt(down.position)
                val slop = viewConfiguration.touchSlop
                val tol = 14.dp.toPx() / s
                val m = ui.model
                if (!ui.editing) {
                    val note = m.items.lastOrNull { it.page == page && it is PdfItem.Note && hits(it, p0, tol) } as? PdfItem.Note
                        ?: m.items.lastOrNull { it.page == page && it is PdfItem.Markup && it.note.isNotBlank() && hits(it, p0, tol) }
                    if (note == null) return@awaitEachGesture
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    if ((up.position - down.position).getDistance() < slop) {
                        up.consume()
                        ui.onShowNote(if (note is PdfItem.Note) note.text else (note as PdfItem.Markup).note)
                    }
                    return@awaitEachGesture
                }
                val tool = ui.tool
                if (tool.draws) {
                    down.consume()
                    ui.selected = null
                    val st = ui.style
                    val text = ui.texts[page]
                    val anchor = if (tool.wantsText && text != null) text.nearest(p0.x, p0.y) else -1
                    var last = p0
                    var moved = false
                    val pts = arrayListOf(p0)
                    var erased = false
                    fun erase(p: Pt) {
                        val hit = m.items.filter { it.page == page && it is PdfItem.Ink && hits(it, p, tol * 0.6f) }
                        if (hit.isEmpty()) return
                        if (!erased) { m.checkpoint(); erased = true }
                        val ids = hit.map { it.id }.toSet()
                        m.items = m.items.filter { it.id !in ids }
                    }
                    fun preview(p: Pt): PdfItem? = when (tool) {
                        Tool.Highlight, Tool.Underline, Tool.Strike -> {
                            val kind = when (tool) { Tool.Highlight -> MarkupKind.Highlight; Tool.Underline -> MarkupKind.Underline; else -> MarkupKind.Strike }
                            val boxes = if (anchor >= 0 && text != null) {
                                val b = text.nearest(p.x, p.y).takeIf { it >= 0 }
                                val (lo, hi) = if (!moved || b == null) word(text, anchor) else anchor to b
                                text.boxes(lo, hi)
                            } else listOf(Box(p0.x, p0.y, p.x, p.y).norm())
                            if (boxes.isEmpty()) null else PdfItem.Markup(-1, page, kind, boxes, st.color(tool))
                        }
                        Tool.Pen -> PdfItem.Ink(-1, page, listOf(pts.toList()), st.color(Tool.Pen), st.penWidth, st.opacity)
                        Tool.Shape -> {
                            val col = st.color(Tool.Shape)
                            val fill = if (st.fill && (st.shape == ShapeKind.Rect || st.shape == ShapeKind.Ellipse)) (col and 0x00FFFFFF) or (0x40 shl 24) else 0
                            PdfItem.Shape(-1, page, st.shape, p0, p, col, fill, st.shapeWidth)
                        }
                        Tool.Redact -> PdfItem.Redact(-1, page, Box(p0.x, p0.y, p.x, p.y).norm())
                        else -> null
                    }
                    if (tool == Tool.Eraser) erase(p0) else ui.live = preview(p0)
                    var cancelled = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.changes.count { it.pressed } > 1) { cancelled = true; break }
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val p = pt(ch.position)
                        if (!moved && (ch.position - down.position).getDistance() > slop / 2) moved = true
                        if (moved) {
                            if (tool == Tool.Pen && !near(p, pts.last(), 0.8f / s.coerceAtLeast(0.1f) + 0.3f)) pts += p
                            last = p
                            if (tool == Tool.Eraser) erase(p) else ui.live = preview(p)
                        }
                        ch.consume()
                    }
                    val done = ui.live
                    ui.live = null
                    if (cancelled || done == null || tool == Tool.Eraser) return@awaitEachGesture
                    val f = done.frame()
                    val ok = when (done) {
                        is PdfItem.Markup -> anchor >= 0 || (f.w > 3 && f.h > 3)
                        is PdfItem.Ink -> true
                        is PdfItem.Shape -> abs(last.x - p0.x) > 3 || abs(last.y - p0.y) > 3
                        is PdfItem.Redact -> f.w > 3 && f.h > 3
                        else -> false
                    }
                    if (ok) {
                        val item = when (done) {
                            is PdfItem.Markup -> done.copy(id = PdfIds.next())
                            is PdfItem.Ink -> done.copy(id = PdfIds.next())
                            is PdfItem.Shape -> done.copy(id = PdfIds.next())
                            is PdfItem.Redact -> done.copy(id = PdfIds.next())
                            else -> done
                        }
                        m.add(item)
                    }
                    return@awaitEachGesture
                }

                if (tool == Tool.Select) {
                    val sel = ui.selectedItem?.takeIf { it.page == page }
                    val handle = 18.dp.toPx() / s
                    if (sel != null) {
                        val f = sel.frame()
                        if (sel.resizable && near(p0, Pt(f.r, f.b), handle)) {
                            down.consume()
                            ui.dragging = true
                            m.checkpoint()
                            val orig = sel
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed || ev.changes.count { it.pressed } > 1) break
                                val p = pt(ch.position)
                                val nb = Box(f.l, f.t, max(f.l + 8f, f.r + p.x - p0.x), max(f.t + 8f, f.b + p.y - p0.y))
                                m.update(orig.id) { orig.fit(nb) }
                                ch.consume()
                            }
                            ui.dragging = false
                            return@awaitEachGesture
                        }
                        if (near(p0, Pt(f.l, f.t), handle)) {
                            down.consume()
                            val up = waitForUpOrCancellation()
                            if (up != null) { up.consume(); m.remove(sel.id); ui.selected = null }
                            return@awaitEachGesture
                        }
                    }
                    val hit = m.items.lastOrNull { it.page == page && hits(it, p0, tol) }
                    if (hit == null) {
                        // A tap clears the selection; a long press starts selecting text, and dragging extends it.
                        var ended = false
                        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            waitForUpOrCancellation().also { ended = true }
                        }
                        if (ended) {
                            if (up != null && (up.position - down.position).getDistance() < slop) { ui.selected = null; ui.textSel = null }
                            return@awaitEachGesture
                        }
                        val text = ui.texts[page] ?: return@awaitEachGesture
                        val at = text.nearest(p0.x, p0.y)
                        if (at < 0) return@awaitEachGesture
                        val (a, b) = word(text, at)
                        ui.selected = null
                        ui.textSel = TextSel(page, a, b)
                        ui.dragging = true
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            if (!ch.pressed) break
                            val p = pt(ch.position)
                            val k = text.nearest(p.x, p.y)
                            if (k >= 0) ui.textSel = if (k >= a) TextSel(page, a, max(k, b)) else TextSel(page, k, b)
                        }
                        ui.dragging = false
                        return@awaitEachGesture
                    }
                    down.consume()
                    val wasSelected = ui.selected == hit.id
                    ui.selected = hit.id
                    ui.dragging = true
                    var started = false
                    var prev = p0
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed || ev.changes.count { it.pressed } > 1) break
                        val p = pt(ch.position)
                        if (!started && (ch.position - down.position).getDistance() > slop) {
                            started = true
                            if (hit.movable) m.checkpoint()
                        }
                        if (started && hit.movable) {
                            val dx = p.x - prev.x
                            val dy = p.y - prev.y
                            m.update(hit.id) { it.moved(dx, dy) }
                            ch.consume()
                        }
                        prev = p
                    }
                    ui.dragging = false
                    if (!started && wasSelected) ui.onEditItem(hit)
                    return@awaitEachGesture
                }

                // Tap tools.
                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                if ((up.position - down.position).getDistance() >= slop) return@awaitEachGesture
                up.consume()
                when (tool) {
                    Tool.Note -> {
                        val hit = m.items.lastOrNull { it.page == page && it is PdfItem.Note && hits(it, p0, tol) }
                        if (hit != null) { ui.selected = hit.id; ui.onEditItem(hit) } else ui.onNewNote(page, p0)
                    }
                    Tool.TextBox, Tool.AddText -> {
                        val hit = m.items.lastOrNull { it.page == page && it is PdfItem.TextBox && hits(it, p0, tol) }
                        if (hit != null) { ui.selected = hit.id; ui.onEditItem(hit) } else ui.onNewText(page, p0, tool == Tool.TextBox)
                    }
                    Tool.EditText -> {
                        val hit = m.items.lastOrNull { it.page == page && it is PdfItem.TextEdit && hits(it, p0, 2f) }
                        if (hit != null) { ui.selected = hit.id; ui.onEditItem(hit) } else ui.onTapLine(page, ui.texts[page]?.lineAt(p0.x, p0.y))
                    }
                    Tool.Fill -> {
                        for (f in m.formFields) for (w in f.widgets) if (w.page == page && w.box.contains(p0.x, p0.y, 2f)) {
                            ui.onField(f, w); return@awaitEachGesture
                        }
                    }
                    else -> {}
                }
            }
        },
    ) {
        val s = size.width / pw
        val m = ui.model
        val editing = ui.editing
        // Form field values (most Android versions don't draw form fields themselves).
        for (f in m.formFields) {
            val v = m.valueOf(f)
            val edited = f.name in m.fields
            for (w in f.widgets) if (w.page == page) drawField(f, w, v, edited, editing && ui.tool == Tool.Fill, s)
        }
        if (editing && ui.tool == Tool.EditText) {
            ui.texts[page]?.lines?.forEach { l ->
                drawRect(Color(0x552E7BFF), Offset(l.box.l * s - 2, l.box.t * s - 2), Size(l.box.w * s + 4, l.box.h * s + 4), style = Stroke(1.dp.toPx()))
            }
        }
        for (it in m.items) if (it.page == page) drawItem(it, s, editing)
        if (editing) ui.textSel?.takeIf { it.page == page }?.let { ts ->
            ui.texts[page]?.boxes(ts.a, ts.b)?.forEach { b ->
                drawRect(accent.copy(alpha = 0.28f), Offset(b.l * s, b.t * s), Size(b.w * s, b.h * s))
            }
        }
        ui.live?.takeIf { it.page == page }?.let { drawItem(it, s, true) }
        val sel = if (editing) ui.selectedItem?.takeIf { it.page == page } else null
        if (sel != null) {
            val f = sel.frame()
            val pad = 3f
            drawRect(accent, Offset((f.l - pad) * s, (f.t - pad) * s), Size((f.w + pad * 2) * s, (f.h + pad * 2) * s), style = Stroke(1.5.dp.toPx()))
            val r = 11.dp.toPx()
            drawCircle(red, r, Offset(f.l * s, f.t * s))
            drawLine(Color.White, Offset(f.l * s - r * 0.45f, f.t * s), Offset(f.l * s + r * 0.45f, f.t * s), 2.dp.toPx(), StrokeCap.Round)
            if (sel.resizable) {
                drawCircle(Color.White, r, Offset(f.r * s, f.b * s))
                drawCircle(accent, r - 2.dp.toPx(), Offset(f.r * s, f.b * s))
            }
        }
    }
}

private fun smoothPath(pts: List<Pt>, s: Float): Path = Path().apply {
    moveTo(pts[0].x * s, pts[0].y * s)
    if (pts.size == 1) { lineTo(pts[0].x * s + 0.1f, pts[0].y * s); return@apply }
    for (k in 1 until pts.size) {
        val a = pts[k - 1]
        val b = pts[k]
        quadraticBezierTo(a.x * s, a.y * s, (a.x + b.x) / 2 * s, (a.y + b.y) / 2 * s)
    }
    lineTo(pts.last().x * s, pts.last().y * s)
}

private fun DrawScope.drawText(text: String, x: Float, y: Float, size: Float, color: Int, font: PdfFont, bold: Boolean, italic: Boolean, s: Float) {
    val p = TextLayout.paint(font, bold, italic, size * s).apply { this.color = color }
    drawIntoCanvas { cv ->
        text.split('\n').forEachIndexed { i, line ->
            cv.nativeCanvas.drawText(line, x * s, (y + i * TextLayout.lineH(size)) * s, p)
        }
    }
}

private fun DrawScope.drawItem(it: PdfItem, s: Float, editing: Boolean) {
    when (it) {
        is PdfItem.Markup -> for (b in it.boxes) when (it.kind) {
            MarkupKind.Highlight -> drawRect(Color(it.color).copy(alpha = 0.4f), Offset(b.l * s, b.t * s), Size(b.w * s, b.h * s))
            else -> {
                val y = if (it.kind == MarkupKind.Underline) b.b - b.h * 0.1f else b.cy
                drawLine(Color(it.color), Offset(b.l * s, y * s), Offset(b.r * s, y * s), max(0.6f, b.h * 0.07f) * s)
            }
        }
        is PdfItem.Ink -> for (st in it.strokes) if (st.isNotEmpty()) {
            drawPath(smoothPath(st, s), Color(it.color), alpha = it.opacity, style = Stroke(it.width * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is PdfItem.Shape -> {
            val f = it.frame()
            val col = Color(it.color)
            val stroke = Stroke(it.width * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (it.kind) {
                ShapeKind.Rect -> {
                    if (it.fill != 0) drawRect(Color(it.fill), Offset(f.l * s, f.t * s), Size(f.w * s, f.h * s))
                    drawRect(col, Offset(f.l * s, f.t * s), Size(f.w * s, f.h * s), style = stroke)
                }
                ShapeKind.Ellipse -> {
                    if (it.fill != 0) drawOval(Color(it.fill), Offset(f.l * s, f.t * s), Size(f.w * s, f.h * s))
                    drawOval(col, Offset(f.l * s, f.t * s), Size(f.w * s, f.h * s), style = stroke)
                }
                ShapeKind.Line, ShapeKind.Arrow -> {
                    drawLine(col, Offset(it.a.x * s, it.a.y * s), Offset(it.b.x * s, it.b.y * s), it.width * s, StrokeCap.Round)
                    if (it.kind == ShapeKind.Arrow) {
                        for ((hx, hy) in PdfWriter.arrowHead(it.a, it.b, max(it.width * 3.5f, 9f))) {
                            drawLine(col, Offset(it.b.x * s, it.b.y * s), Offset(hx * s, hy * s), it.width * s, StrokeCap.Round)
                        }
                    }
                }
            }
        }
        is PdfItem.Note -> {
            val f = it.frame()
            drawRoundRect(Color(it.color), Offset((f.l + 1) * s, f.t * s), Size((f.w - 2) * s, (f.h - 3) * s),
                androidx.compose.ui.geometry.CornerRadius(2 * s))
            drawRoundRect(Color(0xFF5A4A00), Offset((f.l + 1) * s, f.t * s), Size((f.w - 2) * s, (f.h - 3) * s),
                androidx.compose.ui.geometry.CornerRadius(2 * s), style = Stroke(0.8f * s))
            for (k in 0..2) {
                val y = f.t + 5.5f + k * 3.5f
                drawLine(Color(0xFF5A4A00), Offset((f.l + 4) * s, y * s), Offset((f.r - 4) * s, y * s), 1f * s)
            }
        }
        is PdfItem.TextBox -> {
            if (editing) drawRect(Color(0x66007AFF), Offset(it.box.l * s, it.box.t * s), Size(it.box.w * s, it.box.h * s), style = Stroke(1f))
            drawText(it.text, it.box.l + TextLayout.pad(it.size), it.box.t + TextLayout.firstBaseline(it.size), it.size, it.color, it.font, it.bold, false, s)
        }
        is PdfItem.TextEdit -> {
            val cb = it.cover.inset(-0.8f)
            drawRect(Color(it.bg), Offset(cb.l * s, cb.t * s), Size(cb.w * s, cb.h * s))
            drawText(it.text, it.x, it.baseline, it.size, it.color, it.font, it.bold, it.italic, s)
        }
        is PdfItem.Picture -> drawIntoCanvas { cv ->
            cv.nativeCanvas.drawBitmap(it.bmp, null, android.graphics.RectF(it.box.l * s, it.box.t * s, it.box.r * s, it.box.b * s),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        is PdfItem.Redact -> {
            val b = it.box
            drawRect(Color.Black.copy(alpha = 0.85f), Offset(b.l * s, b.t * s), Size(b.w * s, b.h * s))
            drawRect(Color(0xFFFF3B30), Offset(b.l * s, b.t * s), Size(b.w * s, b.h * s), style = Stroke(1.5f))
        }
    }
}

private fun DrawScope.drawField(f: FormField, w: FieldWidget, v: String, edited: Boolean, filling: Boolean, s: Float) {
    val b = w.box
    val o = Offset(b.l * s, b.t * s)
    val sz = Size(b.w * s, b.h * s)
    if (filling && !f.readOnly) drawRect(Color(0x332E6BFF), o, sz)
    val on = when (f.kind) {
        FieldKind.Check -> v.isNotEmpty() && v != "Off"
        FieldKind.Radio -> w.on != null && w.on == v
        else -> v.isNotEmpty()
    }
    if (!on) return
    drawRect(if (edited) Color(0xFFEAF1FF) else Color.White.copy(alpha = 0.92f), o, sz)
    when (f.kind) {
        FieldKind.Check -> {
            val p = Path().apply {
                moveTo((b.l + b.w * 0.22f) * s, (b.t + b.h * 0.52f) * s)
                lineTo((b.l + b.w * 0.42f) * s, (b.t + b.h * 0.74f) * s)
                lineTo((b.l + b.w * 0.8f) * s, (b.t + b.h * 0.26f) * s)
            }
            drawPath(p, Color.Black, style = Stroke(max(1f, b.h * 0.1f) * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        FieldKind.Radio -> drawCircle(Color.Black, minOf(b.w, b.h) * 0.25f * s, Offset(b.cx * s, b.cy * s))
        else -> {
            val size = if (f.multiline) 10f else (b.h * 0.68f).coerceIn(6f, 12f)
            val base = if (f.multiline) b.t + size * 1.05f else b.cy + size * 0.35f
            drawText(v, b.l + 2f, base, size, 0xFF000000.toInt(), PdfFont.Helvetica, false, false, s)
        }
    }
}

// ---------- Icons ----------

internal object PdfIcons {
    private fun stroked(name: String, width: Float = 1.8f, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round, pathBuilder = block)
        }.build()

    private fun PathBuilder.rect(l: Float, t: Float, r: Float, b: Float) { moveTo(l, t); lineTo(r, t); lineTo(r, b); lineTo(l, b); close() }
    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy); arcTo(r, r, 0f, true, true, cx + r, cy); arcTo(r, r, 0f, true, true, cx - r, cy); close()
    }

    val Comment by lazy { stroked("p-comment") { moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 16f); lineTo(11f, 16f); lineTo(7f, 20f); lineTo(7f, 16f); lineTo(4f, 16f); close() } }
    val EditText by lazy { stroked("p-edittext") { moveTo(4f, 6f); lineTo(14f, 6f); moveTo(9f, 6f); lineTo(9f, 19f); moveTo(18f, 8f); lineTo(18f, 20f); moveTo(16f, 8f); lineTo(20f, 8f); moveTo(16f, 20f); lineTo(20f, 20f) } }
    val Sign by lazy { stroked("p-sign") { moveTo(3f, 16f); quadTo(6f, 5f, 8.5f, 12f); quadTo(10.5f, 18f, 13f, 10f); quadTo(15f, 5f, 17f, 14f); quadTo(18f, 17f, 21f, 12.5f); moveTo(3f, 20f); lineTo(21f, 20f) } }
    val Pages by lazy { stroked("p-pages") { rect(4f, 7f, 15f, 21f); moveTo(8f, 7f); lineTo(8f, 3f); lineTo(19f, 3f); lineTo(19f, 17f); lineTo(15f, 17f) } }
    val Highlight by lazy { stroked("p-hl") { moveTo(6f, 16f); lineTo(12f, 3.5f); lineTo(18f, 16f); moveTo(8.2f, 11.5f); lineTo(15.8f, 11.5f); moveTo(3f, 20.5f); lineTo(21f, 20.5f) } }
    val Underline by lazy { stroked("p-ul") { moveTo(7f, 4f); lineTo(7f, 11f); quadTo(7f, 16f, 12f, 16f); quadTo(17f, 16f, 17f, 11f); lineTo(17f, 4f); moveTo(5f, 20f); lineTo(19f, 20f) } }
    val Strike by lazy { stroked("p-st") { moveTo(16.5f, 6f); quadTo(12f, 2.5f, 8f, 5.5f); quadTo(5.5f, 9f, 12f, 12f); quadTo(18.5f, 15f, 15.5f, 18.5f); quadTo(11.5f, 21.5f, 7f, 18f); moveTo(4f, 12f); lineTo(20f, 12f) } }
    val Pen by lazy { stroked("p-pen") { moveTo(15f, 4.5f); lineTo(19.5f, 9f); lineTo(9f, 19.5f); lineTo(4.5f, 19.5f); lineTo(4.5f, 15f); close(); moveTo(13f, 6.5f); lineTo(17.5f, 11f) } }
    val Eraser by lazy { stroked("p-eraser") { moveTo(4f, 15f); lineTo(13f, 6f); lineTo(19f, 12f); lineTo(12f, 19f); lineTo(8f, 19f); close(); moveTo(8.5f, 10.5f); lineTo(14.5f, 16.5f); moveTo(12f, 19f); lineTo(20f, 19f) } }
    val Shapes by lazy { stroked("p-shapes") { rect(3.5f, 3.5f, 13f, 13f); circle(15.5f, 15.5f, 5f) } }
    val Note by lazy { stroked("p-note") { moveTo(5f, 4f); lineTo(19f, 4f); lineTo(19f, 14f); lineTo(14f, 19f); lineTo(5f, 19f); close(); moveTo(19f, 14f); lineTo(14f, 14f); lineTo(14f, 19f); moveTo(8f, 8f); lineTo(16f, 8f); moveTo(8f, 11f); lineTo(13f, 11f) } }
    val TextBox by lazy { stroked("p-tbox") { rect(3f, 5f, 21f, 19f); moveTo(8f, 9f); lineTo(16f, 9f); moveTo(12f, 9f); lineTo(12f, 16f) } }
    val AddText by lazy { stroked("p-addtext") { moveTo(3f, 6f); lineTo(13f, 6f); moveTo(8f, 6f); lineTo(8f, 19f); moveTo(18f, 12f); lineTo(18f, 20f); moveTo(14f, 16f); lineTo(22f, 16f) } }
    val Redact by lazy { stroked("p-redact") { moveTo(4f, 6f); lineTo(20f, 6f); moveTo(4f, 18f); lineTo(14f, 18f); rect(4f, 9.5f, 20f, 14.5f); moveTo(6f, 12f); lineTo(18f, 12f) } }
    val Stamp by lazy { stroked("p-stamp") { moveTo(10f, 4f); lineTo(14f, 4f); lineTo(13f, 11f); lineTo(19f, 11f); lineTo(19f, 15f); lineTo(5f, 15f); lineTo(5f, 11f); lineTo(11f, 11f); close(); moveTo(5f, 19f); lineTo(19f, 19f) } }
    val Date by lazy { stroked("p-date") { rect(4f, 6f, 20f, 20f); moveTo(4f, 10f); lineTo(20f, 10f); moveTo(8f, 3.5f); lineTo(8f, 7.5f); moveTo(16f, 3.5f); lineTo(16f, 7.5f) } }
    val Fields by lazy { stroked("p-fields") { rect(3f, 7f, 21f, 17f); moveTo(7f, 10f); lineTo(7f, 14f) } }
    val Undo by lazy { stroked("p-undo") { moveTo(9f, 5f); lineTo(4f, 10f); lineTo(9f, 15f); moveTo(4f, 10f); lineTo(14f, 10f); quadTo(20f, 10f, 20f, 15f); quadTo(20f, 20f, 14f, 20f); lineTo(11f, 20f) } }
    val Redo by lazy { stroked("p-redo") { moveTo(15f, 5f); lineTo(20f, 10f); lineTo(15f, 15f); moveTo(20f, 10f); lineTo(10f, 10f); quadTo(4f, 10f, 4f, 15f); quadTo(4f, 20f, 10f, 20f); lineTo(13f, 20f) } }
    val Close by lazy { stroked("p-close", 2.1f) { moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f); moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f) } }
    val Plus by lazy { stroked("p-plus", 2f) { moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f) } }
    val Select by lazy { stroked("p-select") { moveTo(6f, 4f); lineTo(6f, 18f); lineTo(9.5f, 14.5f); lineTo(12f, 20f); lineTo(14.5f, 19f); lineTo(12f, 13.5f); lineTo(17f, 13.5f); close() } }
    val Blank by lazy { stroked("p-blank") { moveTo(6f, 3f); lineTo(14f, 3f); lineTo(18f, 7f); lineTo(18f, 21f); lineTo(6f, 21f); close(); moveTo(12f, 10f); lineTo(12f, 16f); moveTo(9f, 13f); lineTo(15f, 13f) } }
    val Merge by lazy { stroked("p-merge") { rect(3f, 4f, 11f, 15f); rect(13f, 9f, 21f, 20f); moveTo(7f, 18f); lineTo(7f, 20f); lineTo(10f, 20f) } }
    val Extract by lazy { stroked("p-extract") { moveTo(6f, 3f); lineTo(14f, 3f); lineTo(18f, 7f); lineTo(18f, 11f); moveTo(6f, 3f); lineTo(6f, 21f); lineTo(12f, 21f); moveTo(15f, 14f); lineTo(15f, 21f); moveTo(12f, 18f); lineTo(15f, 21f); lineTo(18f, 18f) } }
    val Left by lazy { stroked("p-left", 2f) { moveTo(14f, 5f); lineTo(7f, 12f); lineTo(14f, 19f); moveTo(7f, 12f); lineTo(20f, 12f) } }
    val Right by lazy { stroked("p-right", 2f) { moveTo(10f, 5f); lineTo(17f, 12f); lineTo(10f, 19f); moveTo(17f, 12f); lineTo(4f, 12f) } }
    val Copy by lazy { stroked("p-copy") { rect(8f, 8f, 20f, 20f); moveTo(16f, 8f); lineTo(16f, 4f); lineTo(4f, 4f); lineTo(4f, 16f); lineTo(8f, 16f) } }
}

// ---------- Bars ----------

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean = false, enabled: Boolean = true, width: Dp = 62.dp, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    val col = if (selected) c.accent else fg
    Column(
        Modifier.width(width).height(56.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) c.accent.copy(alpha = 0.14f) else Color.Transparent)
            .tap(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (enabled) col else col.copy(alpha = 0.3f), modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = if (enabled) col else col.copy(alpha = 0.3f), fontSize = 10.5.sp, maxLines = 1, fontWeight = FontWeight.Medium)
    }
}

/** Glass rounded bar that scrolls sideways when its content is wider than the screen. */
@Composable
private fun GlassBar(content: @Composable () -> Unit) {
    val (bg, border, _) = glass()
    Box(
        Modifier.widthIn(max = 640.dp).padding(horizontal = 12.dp).shadow(8.dp, RoundedCornerShape(22.dp), clip = false)
            .clip(RoundedCornerShape(22.dp)).background(bg).border(0.5.dp, border, RoundedCornerShape(22.dp)).blockTouches(),
    ) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

@Composable
private fun ColorDot(color: Int, selected: Boolean, onClick: () -> Unit) {
    val c = LocalIos.current
    Box(Modifier.size(38.dp).tap(onClick = onClick), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(if (selected) 30.dp else 26.dp).clip(CircleShape).background(Color(color))
                .border(if (selected) 2.5.dp else 0.5.dp, if (selected) c.accent else c.separator, CircleShape),
        )
    }
}

@Composable
private fun PdfChip(text: String, selected: Boolean, bold: Boolean = false, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    Text(
        text, color = if (selected) Color.White else fg, fontSize = 14.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
        modifier = Modifier.padding(horizontal = 3.dp).clip(CircleShape).background(if (selected) c.accent else c.fill)
            .tap(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun WidthDot(w: Float, selected: Boolean, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(if (selected) c.accent.copy(alpha = 0.18f) else Color.Transparent).tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size((3 + w * 1.6f).coerceAtMost(20f).dp).clip(CircleShape).background(fg)) }
}

@Composable
private fun Sep() {
    Box(Modifier.padding(horizontal = 6.dp).width(0.5.dp).height(26.dp).background(LocalIos.current.separator))
}

@Composable
private fun Hint(text: String) {
    Text(text, color = LocalIos.current.secondary, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
}

/** Actions the bottom bars need from the viewer. */
internal class EditActions(
    val signature: () -> Unit,
    val stamp: () -> Unit,
    val image: () -> Unit,
    val date: () -> Unit,
    val fields: () -> Unit,
    val pages: () -> Unit,
    val saveCopy: () -> Unit,
    val hasForm: () -> Boolean,
)

/** Options for the current tool, or for the selected item. Changes apply to both. */
@Composable
private fun OptionsRow(ui: PdfEditorUi) {
    val ts = ui.textSel
    if (ts != null) { TextSelRow(ui, ts); return }
    val st = ui.style
    val sel = ui.selectedItem
    val m = ui.model
    val kind: Tool? = when (sel) {
        is PdfItem.Markup -> when (sel.kind) { MarkupKind.Highlight -> Tool.Highlight; MarkupKind.Underline -> Tool.Underline; else -> Tool.Strike }
        is PdfItem.Ink -> Tool.Pen
        is PdfItem.Shape -> Tool.Shape
        is PdfItem.Note -> Tool.Note
        is PdfItem.TextBox -> if (sel.annot) Tool.TextBox else Tool.AddText
        is PdfItem.TextEdit -> Tool.EditText
        is PdfItem.Picture, is PdfItem.Redact -> null
        null -> ui.tool
    }
    fun applyColor(t: Tool, col: Int) {
        st.colors[t] = col
        if (sel != null) m.replace(sel.recolor(col))
    }
    @Composable
    fun palette(t: Tool, colors: List<Int>) {
        val cur = sel?.tint ?: st.color(t)
        colors.forEach { col -> ColorDot(col, cur == col) { applyColor(t, col) } }
    }
    fun textSize(delta: Float) {
        val now = when (sel) { is PdfItem.TextBox -> sel.size; is PdfItem.TextEdit -> sel.size; else -> st.size }
        val n = (now + delta).coerceIn(4f, 96f)
        st.size = n
        when (sel) {
            is PdfItem.TextBox -> m.replace(sel.withText(sel.text, n))
            is PdfItem.TextEdit -> m.replace(sel.copy(size = n))
            else -> {}
        }
    }
    fun font(f: PdfFont) {
        st.font = f
        when (sel) {
            is PdfItem.TextBox -> m.replace(sel.withText(sel.text, f = f))
            is PdfItem.TextEdit -> m.replace(sel.copy(font = f))
            else -> {}
        }
    }
    fun bold(b: Boolean) {
        st.bold = b
        when (sel) {
            is PdfItem.TextBox -> m.replace(sel.withText(sel.text, bo = b))
            is PdfItem.TextEdit -> m.replace(sel.copy(bold = b))
            else -> {}
        }
    }
    val content: (@Composable () -> Unit)? = when (kind) {
        Tool.Highlight -> { { palette(Tool.Highlight, Palette.markup) } }
        Tool.Underline, Tool.Strike -> { { palette(kind, Palette.ink) } }
        Tool.Pen -> { {
            palette(Tool.Pen, Palette.ink)
            Sep()
            val w = (sel as? PdfItem.Ink)?.width ?: st.penWidth
            listOf(1f, 2f, 4f, 8f).forEach { x ->
                WidthDot(x, w == x) { st.penWidth = x; if (sel is PdfItem.Ink) m.replace(sel.copy(width = x)) }
            }
            Sep()
            val op = (sel as? PdfItem.Ink)?.opacity ?: st.opacity
            listOf(1f, 0.75f, 0.5f, 0.25f).forEach { n ->
                PdfChip("${(n * 100).toInt()}%", abs(op - n) < 0.01f) {
                    st.opacity = n
                    if (sel is PdfItem.Ink) m.replace(sel.copy(opacity = n))
                }
            }
        } }
        Tool.Eraser -> { { Hint("Drag over ink to erase it") } }
        Tool.Shape -> { {
            val shape = (sel as? PdfItem.Shape)?.kind ?: st.shape
            if (sel == null) {
                listOf(ShapeKind.Rect to "▢", ShapeKind.Ellipse to "◯", ShapeKind.Line to "╱", ShapeKind.Arrow to "→").forEach { (k, l) ->
                    PdfChip(l, shape == k) { st.shape = k }
                }
                Sep()
            }
            palette(Tool.Shape, Palette.ink)
            Sep()
            val w = (sel as? PdfItem.Shape)?.width ?: st.shapeWidth
            listOf(1f, 2f, 4f).forEach { x ->
                WidthDot(x, w == x) { st.shapeWidth = x; if (sel is PdfItem.Shape) m.replace(sel.copy(width = x)) }
            }
            if (shape == ShapeKind.Rect || shape == ShapeKind.Ellipse) {
                Sep()
                val filled = (sel as? PdfItem.Shape)?.let { it.fill != 0 } ?: st.fill
                PdfChip("Fill", filled) {
                    st.fill = !filled
                    if (sel is PdfItem.Shape) m.replace(sel.copy(fill = if (filled) 0 else (sel.color and 0x00FFFFFF) or (0x40 shl 24)))
                }
            }
        } }
        Tool.Note -> { {
            palette(Tool.Note, Palette.note)
            if (sel is PdfItem.Note) { Sep(); PdfChip("Edit", false) { ui.onEditItem(sel) } }
        } }
        Tool.TextBox, Tool.AddText, Tool.EditText -> { {
            if (kind == Tool.EditText && sel == null) Hint("Tap a line of text to edit it") else {
                palette(kind, Palette.ink)
                Sep()
                val size = when (sel) { is PdfItem.TextBox -> sel.size; is PdfItem.TextEdit -> sel.size; else -> st.size }
                PdfChip("−", false) { textSize(-1f) }
                Text("${size.toInt()} pt", color = glass().third, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
                PdfChip("+", false) { textSize(1f) }
                Sep()
                val f = when (sel) { is PdfItem.TextBox -> sel.font; is PdfItem.TextEdit -> sel.font; else -> st.font }
                PdfFont.entries.forEach { x -> PdfChip(x.label, f == x) { font(x) } }
                Sep()
                val b = when (sel) { is PdfItem.TextBox -> sel.bold; is PdfItem.TextEdit -> sel.bold; else -> st.bold }
                PdfChip("B", b, bold = true) { bold(!b) }
                if (sel != null) { Sep(); PdfChip("Edit", false) { ui.onEditItem(sel) } }
            }
        } }
        Tool.Fill -> { { Hint("Tap a form field to fill it") } }
        Tool.Redact -> { { Hint("Drag to black out. Those pages are saved as images.") } }
        else -> null
    }
    val canDelete = sel != null
    if (content == null && !canDelete) return
    GlassBar {
        content?.invoke()
        if (canDelete) {
            if (content != null) Sep()
            PdfChip("Delete", false) { m.remove(sel!!.id); ui.selected = null }
        }
    }
}

/** Actions for text chosen with a long press: mark it up or copy it. */
@Composable
private fun TextSelRow(ui: PdfEditorUi, ts: TextSel) {
    val clip = LocalClipboardManager.current
    val text = ui.texts[ts.page] ?: return
    GlassBar {
        for ((t, k) in listOf(Tool.Highlight to MarkupKind.Highlight, Tool.Underline to MarkupKind.Underline, Tool.Strike to MarkupKind.Strike)) {
            PdfChip(t.label, false) {
                val boxes = text.boxes(ts.a, ts.b)
                if (boxes.isNotEmpty()) ui.model.add(PdfItem.Markup(PdfIds.next(), ts.page, k, boxes, ui.style.color(t)))
                ui.textSel = null
            }
        }
        Sep()
        PdfChip("Copy", false) { clip.setText(AnnotatedString(text.textOf(ts.a, ts.b))); ui.textSel = null }
    }
}

@Composable
internal fun EditBars(ui: PdfEditorUi, act: EditActions, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OptionsRow(ui)
        val cat = ui.cat
        fun pick(t: Tool) { ui.selected = null; ui.tool = if (ui.tool == t) Tool.Select else t }
        GlassBar {
            if (cat == null) {
                ToolButton(PdfIcons.Comment, "Comment") { ui.cat = Cat.Comment; ui.tool = Tool.Select }
                ToolButton(PdfIcons.EditText, "Edit Text") { ui.cat = Cat.EditText; ui.selected = null; ui.tool = Tool.EditText }
                ToolButton(PdfIcons.Sign, "Fill & Sign", width = 70.dp) {
                    ui.cat = Cat.FillSign; ui.selected = null; ui.tool = if (act.hasForm()) Tool.Fill else Tool.Select
                }
                ToolButton(PdfIcons.Pages, "Pages") { act.pages() }
                ToolButton(IosIcons.More, "More") { ui.cat = Cat.More; ui.tool = Tool.Select }
            } else {
                ToolButton(PdfIcons.Close, "Back", width = 52.dp) { ui.reset() }
                Sep()
                when (cat) {
                    Cat.Comment -> {
                        ToolButton(PdfIcons.Select, "Select", ui.tool == Tool.Select) { pick(Tool.Select) }
                        ToolButton(PdfIcons.Highlight, "Highlight", ui.tool == Tool.Highlight) { pick(Tool.Highlight) }
                        ToolButton(PdfIcons.Underline, "Underline", ui.tool == Tool.Underline) { pick(Tool.Underline) }
                        ToolButton(PdfIcons.Strike, "Strike", ui.tool == Tool.Strike) { pick(Tool.Strike) }
                        ToolButton(PdfIcons.Pen, "Draw", ui.tool == Tool.Pen) { pick(Tool.Pen) }
                        ToolButton(PdfIcons.Eraser, "Eraser", ui.tool == Tool.Eraser) { pick(Tool.Eraser) }
                        ToolButton(PdfIcons.Shapes, "Shapes", ui.tool == Tool.Shape) { pick(Tool.Shape) }
                        ToolButton(PdfIcons.Note, "Note", ui.tool == Tool.Note) { pick(Tool.Note) }
                        ToolButton(PdfIcons.TextBox, "Text Box", ui.tool == Tool.TextBox) { pick(Tool.TextBox) }
                    }
                    Cat.EditText -> {
                        ToolButton(PdfIcons.Select, "Select", ui.tool == Tool.Select) { pick(Tool.Select) }
                        ToolButton(PdfIcons.EditText, "Edit Text", ui.tool == Tool.EditText, width = 68.dp) { pick(Tool.EditText) }
                        ToolButton(PdfIcons.AddText, "Add Text", ui.tool == Tool.AddText, width = 68.dp) { pick(Tool.AddText) }
                    }
                    Cat.FillSign -> {
                        if (act.hasForm()) {
                            ToolButton(PdfIcons.Fields, "Fill", ui.tool == Tool.Fill) { pick(Tool.Fill) }
                            ToolButton(IosIcons.ListIcon, "Fields") { act.fields() }
                        }
                        ToolButton(PdfIcons.Select, "Select", ui.tool == Tool.Select) { pick(Tool.Select) }
                        ToolButton(PdfIcons.Sign, "Signature") { act.signature() }
                        ToolButton(PdfIcons.AddText, "Text", ui.tool == Tool.AddText) { pick(Tool.AddText) }
                        ToolButton(PdfIcons.Date, "Date") { act.date() }
                        ToolButton(IosIcons.Photo, "Image") { act.image() }
                        ToolButton(PdfIcons.Stamp, "Stamp") { act.stamp() }
                    }
                    Cat.More -> {
                        ToolButton(PdfIcons.Select, "Select", ui.tool == Tool.Select) { pick(Tool.Select) }
                        ToolButton(PdfIcons.Redact, "Redact", ui.tool == Tool.Redact) { pick(Tool.Redact) }
                        ToolButton(PdfIcons.Copy, "Save Copy", width = 70.dp) { act.saveCopy() }
                    }
                    Cat.Pages -> {}
                }
            }
        }
    }
}

// ---------- Dialogs ----------

/** A text entry dialog in the app's iOS style. */
@Composable
internal fun PdfTextDialog(title: String, initial: String, confirm: String, multiline: Boolean = true, allowEmpty: Boolean = false,
                           onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val c = LocalIos.current
    var value by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); runCatching { focus.requestFocus() } }
    val ok = allowEmpty || value.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        text = {
            BasicTextField(
                value, { value = it },
                singleLine = !multiline,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, color = c.label),
                cursorBrush = SolidColor(c.label),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().heightIn(min = if (multiline) 90.dp else 0.dp, max = 220.dp).focusRequester(focus)
                    .clip(RoundedCornerShape(8.dp)).background(if (c.dark) Color(0xFF1C1C1E) else Color.White)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        },
        confirmButton = {
            Text(
                confirm, color = if (ok) c.accent else c.tertiary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.tap(enabled = ok) { onConfirm(value.text) }.padding(10.dp),
            )
        },
        dismissButton = {
            Text("Cancel", color = c.label, fontSize = 17.sp, modifier = Modifier.tap(onClick = onDismiss).padding(10.dp))
        },
    )
}

/** Save / Don't Save / Cancel, like leaving an edited document on iPhone. */
@Composable
internal fun SaveChangesDialog(name: String, onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit) {
    val c = LocalIos.current
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text("Save changes to “$name”?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        text = { Text("Your edits will be lost if you don't save them.", fontSize = 14.sp, color = c.secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Save", color = c.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth().tap(onClick = onSave).padding(12.dp), textAlign = TextAlign.Center)
                Text("Don't Save", color = c.red, fontSize = 17.sp,
                    modifier = Modifier.fillMaxWidth().tap(onClick = onDiscard).padding(12.dp), textAlign = TextAlign.Center)
                Text("Cancel", color = c.label, fontSize = 17.sp,
                    modifier = Modifier.fillMaxWidth().tap(onClick = onCancel).padding(12.dp), textAlign = TextAlign.Center)
            }
        },
    )
}

@Composable
internal fun NoteDialog(text: String, onDismiss: () -> Unit) {
    val c = LocalIos.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text("Comment", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = { Text(text.ifBlank { "(empty)" }, fontSize = 15.sp, color = c.label, modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { Text("Done", color = c.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tap(onClick = onDismiss).padding(10.dp)) },
    )
}

/** Choose one value from a list (radio groups and choice fields). */
@Composable
internal fun ChoiceDialog(title: String, options: List<String>, current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val c = LocalIos.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                options.forEach { o ->
                    Row(Modifier.fillMaxWidth().tap { onPick(o) }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(o, color = c.label, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (o == current) Icon(IosIcons.Check, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    }
                }
            }
        },
        confirmButton = { Text("Cancel", color = c.label, fontSize = 17.sp, modifier = Modifier.tap(onClick = onDismiss).padding(10.dp)) },
    )
}

/** All form fields in one list, for filling a form without hunting for each box. */
@Composable
internal fun FieldsList(ui: PdfEditorUi, onEdit: (FormField) -> Unit) {
    val c = LocalIos.current
    val m = ui.model
    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        m.formFields.forEach { f ->
            val v = m.valueOf(f)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (c.dark) c.card else Color.White)
                    .tap(enabled = !f.readOnly) {
                        if (f.kind == FieldKind.Check) m.setField(f.name, if (v.isNotEmpty() && v != "Off") "Off" else (f.widgets.firstOrNull()?.on ?: "Yes"))
                        else onEdit(f)
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(f.label, color = c.label, fontSize = 15.sp, maxLines = 1)
                    val shown = when (f.kind) {
                        FieldKind.Check -> if (v.isNotEmpty() && v != "Off") "Checked" else "Not checked"
                        FieldKind.Radio -> if (v.isEmpty() || v == "Off") "None" else v
                        else -> v.ifEmpty { "Empty" }
                    }
                    Text(shown, color = c.secondary, fontSize = 13.sp, maxLines = 2)
                }
                if (f.readOnly) Text("Read only", color = c.tertiary, fontSize = 13.sp)
                else if (f.kind == FieldKind.Check) SelectCircle(v.isNotEmpty() && v != "Off")
                else Icon(IosIcons.ChevronRight, null, tint = c.tertiary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

internal fun sampleBackground(bmp: Bitmap?, pw: Float, b: Box): Int {
    if (bmp == null) return 0xFFFFFFFF.toInt()
    val k = bmp.width / pw
    val samples = HashMap<Int, Int>()
    fun at(x: Float, y: Float) {
        val px = (x * k).toInt()
        val py = (y * k).toInt()
        if (px !in 0 until bmp.width || py !in 0 until bmp.height) return
        val col = runCatching { bmp.getPixel(px, py) }.getOrNull() ?: return
        val q = col and 0xF0F0F0
        samples[q] = (samples[q] ?: 0) + 1
    }
    for (i in 0..8) {
        val x = b.l + b.w * i / 8f
        at(x, b.t - 1.5f); at(x, b.b + 1.5f)
    }
    at(b.l - 2f, b.cy); at(b.r + 2f, b.cy)
    val best = samples.maxByOrNull { it.value }?.key ?: return 0xFFFFFFFF.toInt()
    // The bucket's centre is close enough to the real colour; white stays pure white.
    return if (best == 0xF0F0F0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() or (best + 0x080808)
}
