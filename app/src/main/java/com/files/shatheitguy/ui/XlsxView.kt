package com.files.shatheitguy.ui

import android.graphics.Paint
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.XBook
import com.files.shatheitguy.data.XFormat
import com.files.shatheitguy.data.XRange
import com.files.shatheitguy.data.XRef
import com.files.shatheitguy.data.XSheet
import com.files.shatheitguy.data.XShiftOp
import com.files.shatheitguy.data.XSnap
import com.files.shatheitguy.data.XStyle
import com.files.shatheitguy.data.XStyler
import com.files.shatheitguy.data.XVal
import com.files.shatheitguy.data.autoSum
import com.files.shatheitguy.data.clearRange
import com.files.shatheitguy.data.currentRegion
import com.files.shatheitguy.data.restore
import com.files.shatheitguy.data.restyle
import com.files.shatheitguy.data.shift
import com.files.shatheitguy.data.snapshot
import com.files.shatheitguy.data.sortRange
import com.files.shatheitguy.data.toggleMerge
import com.files.shatheitguy.data.usedPart
import kotlinx.coroutines.launch

/** Column x and row y positions (Excel pixels at 100%) for one sheet. */
private class Geo(sh: XSheet, extraRows: Int, extraCols: Int) {
    val nCols = minOf(16384, maxOf(sh.maxCol + 1, 0) + 12 + extraCols)
    val nRows = minOf(1_048_576, maxOf(sh.maxRow + 1, 0) + 60 + extraRows)
    val colX = FloatArray(nCols + 1).also { a -> for (c in 0 until nCols) a[c + 1] = a[c] + (sh.colW[c] ?: sh.defColW) }
    val rowY = FloatArray(nRows + 1).also { a -> for (r in 0 until nRows) a[r + 1] = a[r] + (sh.rowH[r] ?: sh.defRowH) }

    /** Index i with arr[i] <= v < arr[i+1]. */
    fun find(arr: FloatArray, v: Float): Int {
        var lo = 0; var hi = arr.size - 2
        if (hi < 0) return 0
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (arr[mid] <= v) lo = mid else hi = mid - 1
        }
        return lo
    }
}

private enum class XPanel { Font, Size, Color, Fill, Number, Borders }

private val numberFormats = listOf(
    "General" to "General", "0.00" to "Number", "#,##0" to "Thousands", "\"$\"#,##0.00" to "Currency",
    "0%" to "Percent", "0.00%" to "Percent 0.00", "m/d/yyyy" to "Date", "h:mm:ss" to "Time", "h:mm AM/PM" to "Time AM/PM",
    "0.00E+00" to "Scientific", "@" to "Text",
)

@Composable
fun XlsxView(book: XBook, host: OfficeHost) {
    val c = LocalIos.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val visible = remember(book) { book.sheets.filter { !it.hidden }.ifEmpty { book.sheets } }
    var sheetIdx by remember { mutableIntStateOf(0) }
    val sheet = visible[sheetIdx.coerceIn(0, visible.lastIndex)]
    var editing by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    var extraRows by remember(sheet) { mutableIntStateOf(0) }
    var extraCols by remember(sheet) { mutableIntStateOf(0) }
    val geo = remember(sheet, extraRows, extraCols, version) { Geo(sheet, extraRows, extraCols) }
    var selR by remember(sheet) { mutableIntStateOf(0) }
    var selC by remember(sheet) { mutableIntStateOf(0) }
    var selR2 by remember(sheet) { mutableIntStateOf(0) }
    var selC2 by remember(sheet) { mutableIntStateOf(0) }
    var rangeMode by remember { mutableStateOf(false) }
    var scrollX by remember(sheet) { mutableFloatStateOf(0f) }
    var scrollY by remember(sheet) { mutableFloatStateOf(0f) }
    var zoom by remember(sheet) { mutableFloatStateOf(1f) }
    var viewW by remember { mutableFloatStateOf(1f) }
    var viewH by remember { mutableFloatStateOf(1f) }
    var bar by remember { mutableStateOf(TextFieldValue("")) }
    var barOrig by remember { mutableStateOf("") }
    var panel by remember { mutableStateOf<XPanel?>(null) }
    val barFocus = remember { FocusRequester() }
    val history = remember(book) { UndoStack<XSnap>(50, 96L shl 20) { it.size } }
    val stylerBox = remember(book) { arrayOfNulls<XStyler>(1) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    fun styler(): XStyler = stylerBox[0] ?: XStyler(book).also { stylerBox[0] = it }

    val dp = density.density
    val hdrW = 46f * dp
    val hdrH = 26f * dp
    fun unit() = dp * zoom

    /** The selected cells, grown to cover any merged area they touch. */
    fun selection(): XRange {
        var r = XRange.of(selR, selC, selR2, selC2)
        if (sheet.merges.isNotEmpty()) {
            var grew = true
            var guard = 0
            while (grew && guard++ < 20) {
                grew = false
                for (m in sheet.merges) if (m.intersects(r)) {
                    val n = XRange.of(minOf(r.r1, m.r1), minOf(r.c1, m.c1), maxOf(r.r2, m.r2), maxOf(r.c2, m.c2))
                    if (n != r) { r = n; grew = true }
                }
            }
        }
        return r
    }

    fun clampScroll() {
        val maxX = (geo.colX[geo.nCols] * unit() - (viewW - hdrW)).coerceAtLeast(0f)
        val maxY = (geo.rowY[geo.nRows] * unit() - (viewH - hdrH)).coerceAtLeast(0f)
        scrollX = scrollX.coerceIn(0f, maxX)
        scrollY = scrollY.coerceIn(0f, maxY)
    }

    fun loadBar() {
        val s = book.input(sheet.get(selR, selC))
        bar = TextFieldValue(s, TextRange(s.length))
        barOrig = s
    }

    fun reveal() {
        val u = unit()
        val x0 = geo.colX[selC.coerceAtMost(geo.nCols - 1)] * u; val x1 = geo.colX[(selC + 1).coerceAtMost(geo.nCols)] * u
        val y0 = geo.rowY[selR.coerceAtMost(geo.nRows - 1)] * u; val y1 = geo.rowY[(selR + 1).coerceAtMost(geo.nRows)] * u
        val w = viewW - hdrW; val h = viewH - hdrH
        if (x0 < scrollX) scrollX = x0 else if (x1 > scrollX + w) scrollX = x1 - w
        if (y0 < scrollY) scrollY = y0 else if (y1 > scrollY + h) scrollY = y1 - h
        clampScroll()
    }

    // ---- Undo ----

    fun capture(areas: List<Pair<XSheet, XRange?>>): XSnap =
        XSnap(areas.map { (s, a) -> s.snapshot(a) }, selR, selC, selR2, selC2, sheetIdx)

    /** Saves the cells a change can touch; null area means the whole workbook (rows/columns moving). */
    fun checkpoint(area: XRange?) {
        val areas = if (area == null) book.sheets.map { it to null } else listOf(sheet to sheet.usedPart(area))
        if (area == null && book.sheets.sumOf { it.cells.size } > 300_000) {
            history.clear()
            toast("This change can't be undone on a sheet this large.")
            return
        }
        runCatching { history.push(capture(areas)) }
    }

    fun restoreSnap(s: XSnap) {
        s.parts.forEach { it.restore() }
        book.forget()
        book.recalc()
        sheetIdx = s.sheetIdx
        selR = s.selR; selC = s.selC; selR2 = s.selR2; selC2 = s.selC2
        dirty = true
        version++
        loadBar()
    }

    fun undo() {
        val top = history.peekUndo() ?: return
        runCatching {
            val cur = capture(top.parts.map { it.sheet to it.area })
            history.undo(cur)?.let { restoreSnap(it) }
        }.onFailure { toast("Couldn't undo.") }
    }

    fun redo() {
        val top = history.peekRedo() ?: return
        runCatching {
            val cur = capture(top.parts.map { it.sheet to it.area })
            history.redo(cur)?.let { restoreSnap(it) }
        }.onFailure { toast("Couldn't redo.") }
    }

    /** Puts the edit bar's text into the selected cell. */
    fun commit(): Boolean {
        if (!editing || bar.text == barOrig) return true
        checkpoint(XRange(selR, selC, selR, selC))
        val err = book.setInput(sheet, selR, selC, bar.text)
        if (err != null) { toast(err); return false }
        dirty = true
        version++
        loadBar()
        return true
    }

    fun select(r: Int, col: Int, extend: Boolean = false) {
        if (!commit()) return
        val rr = r.coerceIn(0, 1_048_575); val cc = col.coerceIn(0, 16383)
        if (extend) { selR2 = rr; selC2 = cc; return }
        val m = sheet.mergeAt(rr, cc)
        if (m != null) { selR = m.r1; selC = m.c1; selR2 = m.r2; selC2 = m.c2 }
        else { selR = rr; selC = cc; selR2 = rr; selC2 = cc }
        if (selR >= geo.nRows - 5) extraRows += 50
        if (selC >= geo.nCols - 3) extraCols += 10
        loadBar()
    }

    /** Runs a change to the selection as one undo step. */
    fun op(area: XRange?, block: () -> Unit) {
        if (!commit()) return
        checkpoint(area)
        runCatching(block).onFailure { toast("That change couldn't be made.") }
        dirty = true
        version++
        loadBar()
    }

    fun styleOp(
        key: String, font: ((org.w3c.dom.Element) -> Unit)? = null, fill: ((org.w3c.dom.Element) -> Unit)? = null,
        align: ((org.w3c.dom.Element) -> Unit)? = null, numFmt: String? = null,
    ) {
        val sel = selection()
        op(sel) {
            val st = styler()
            book.restyle(sheet, sel) { _, _, s -> st.derive(s, key, font = font, fill = fill, align = align, numFmt = numFmt) }
            st.commit()
        }
    }

    fun borders(kind: String) {
        val sel = selection()
        op(sel) {
            val st = styler()
            val a = sheet.usedPart(sel)
            book.restyle(sheet, a) { r, col, s ->
                when (kind) {
                    "all" -> st.derive(s, "ball", border = st.sides(listOf("left", "right", "top", "bottom"), true))
                    "none" -> st.derive(s, "bnone", border = st.sides(listOf("left", "right", "top", "bottom"), false))
                    else -> {
                        val sides = ArrayList<String>()
                        if (r == a.r1 && (kind == "outline" || kind == "top")) sides.add("top")
                        if (r == a.r2 && (kind == "outline" || kind == "bottom")) sides.add("bottom")
                        if (col == a.c1 && (kind == "outline" || kind == "left")) sides.add("left")
                        if (col == a.c2 && (kind == "outline" || kind == "right")) sides.add("right")
                        if (sides.isEmpty()) s else st.derive(s, "b+" + sides.joinToString(","), border = st.sides(sides, true))
                    }
                }
            }
            st.commit()
        }
    }

    fun rowsCols(rows: Boolean, insert: Boolean) {
        val sel = selection()
        val at = if (rows) sel.r1 else sel.c1
        val span = if (rows) sel.rows else sel.cols
        val n = if (span > 1000) 1 else span
        op(null) { book.shift(sheet, XShiftOp(rows, at, if (insert) n else -n)) }
        if (!insert) { selR2 = selR; selC2 = selC }
    }

    fun finish(save: Boolean) {
        if (save) commit()
        focus.clearFocus()
        panel = null
        if (save && dirty) host.save({ book.saveParts() }) { editing = false; dirty = false }
        else if (!save && dirty) { editing = false; dirty = false; host.reload() }
        else editing = false
    }

    BackHandler(enabled = editing) { if (panel != null) panel = null else if (dirty || bar.text != barOrig) ask = true else finish(false) }

    androidx.compose.runtime.LaunchedEffect(sheet, version) { loadBar() }

    val paints = remember {
        object {
            val text = Paint(Paint.ANTI_ALIAS_FLAG)
            val fill = Paint()
            val grid = Paint().apply { strokeWidth = 1f }
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.SQUARE }
            val sel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val hdrText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        }
    }
    val dark = c.dark
    val hdrBg = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val hdrSel = c.accent.copy(alpha = 0.22f)
    val gridCol = if (dark) Color(0xFF3A3A3C) else Color(0xFFDCDCE0)
    val cellBg = if (dark) Color(0xFF000000) else Color.White
    val defText = if (dark) Color(0xFFF2F2F7) else Color.Black

    val cur: XStyle = book.style(sheet.get(selR, selC)?.s ?: 0).also { @Suppress("UNUSED_EXPRESSION") version }

    Column(Modifier.fillMaxSize().background(cellBg).imePadding()) {
        // Top bar and the cell bar.
        Column(Modifier.fillMaxWidth().background(c.bg)) {
            if (editing) {
                ScreenTopBar(host.title, true, onBack = null, leading = {
                    GlassPill("Cancel") { if (dirty || bar.text != barOrig) ask = true else finish(false) }
                }) { GlassPill("Done", color = c.accent, enabled = !host.saving) { finish(true) } }
            } else {
                ScreenTopBar(host.title, true, onBack = host.onClose) {
                    GlassCircle(IosIcons.Pencil) { editing = true; loadBar() }
                    GlassCircle(IosIcons.Share) { host.share() }
                    GlassCircle(IosIcons.More) { host.openElsewhere() }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp).height(40.dp)
                    .clip(RoundedCornerShape(10.dp)).background(if (dark) Color(0xFF1C1C1E) else Color(0xFFEFEFF4)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val selRange = selection()
                Text(if (selRange.single) XRef.name(selR, selC) else selRange.ref(), color = c.secondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, modifier = Modifier.padding(start = 12.dp, end = 10.dp).widthIn(min = 40.dp, max = 120.dp))
                Box(Modifier.width(0.5.dp).height(22.dp).background(c.separator))
                Spacer(Modifier.width(10.dp))
                if (editing) {
                    BasicTextField(
                        value = bar, onValueChange = { bar = it },
                        singleLine = true,
                        textStyle = TextStyle(color = c.label, fontSize = 16.sp),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (commit()) { select(selR + 1, selC); reveal() } }),
                        modifier = Modifier.weight(1f).focusRequester(barFocus),
                    )
                    if (bar.text != barOrig) {
                        Text("✓", color = c.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.tap { if (commit()) { select(selR + 1, selC); reveal() } }.padding(horizontal = 12.dp))
                    }
                } else {
                    Text(bar.text, color = c.label, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 12.dp))
                }
            }
        }

        // The grid.
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Box(
                Modifier.fillMaxSize()
                    .onSizeChanged { viewW = it.width.toFloat(); viewH = it.height.toFloat(); clampScroll() }
                    .pointerInput(sheet, geo, editing) {
                        val decay = splineBasedDecay<Float>(this)
                        fun cellAt(p: Offset): Pair<Int, Int> {
                            val u = unit()
                            return geo.find(geo.rowY, ((scrollY + p.y - hdrH) / u).coerceAtLeast(0f)) to geo.find(geo.colX, ((scrollX + p.x - hdrW) / u).coerceAtLeast(0f))
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val vt = VelocityTracker()
                            vt.addPosition(down.uptimeMillis, down.position)
                            // Dragging the selection's corner handle (or a long press) selects a range.
                            val sel = selection()
                            val u = unit()
                            val hx = hdrW + geo.colX[(sel.c2 + 1).coerceAtMost(geo.nCols)] * u - scrollX
                            val hy = hdrH + geo.rowY[(sel.r2 + 1).coerceAtMost(geo.nRows)] * u - scrollY
                            var ranging = editing && (down.position - Offset(hx, hy)).getDistance() < 26f * dp
                            var panning = false
                            var pinched = false
                            val started = System.currentTimeMillis()
                            while (true) {
                                val wait = 450L - (System.currentTimeMillis() - started)
                                val ev = if (editing && !ranging && !panning && !pinched && wait > 0 && down.position.x > hdrW && down.position.y > hdrH)
                                    withTimeoutOrNull(wait) { awaitPointerEvent(PointerEventPass.Initial) }
                                else awaitPointerEvent(PointerEventPass.Initial)
                                if (ev == null) {
                                    // Long press: start a range at the pressed cell.
                                    if (commit()) {
                                        val (r, col) = cellAt(down.position)
                                        selR = r; selC = col; selR2 = r; selC2 = col
                                        loadBar()
                                        ranging = true
                                    }
                                    continue
                                }
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2) {
                                    pinched = true
                                    val z = ev.calculateZoom()
                                    val cen = ev.calculateCentroid(useCurrent = true)
                                    val old = zoom
                                    val new = (old * z).coerceIn(0.35f, 3f)
                                    val f = new / old
                                    zoom = new
                                    scrollX = (scrollX + cen.x - hdrW) * f - (cen.x - hdrW)
                                    scrollY = (scrollY + cen.y - hdrH) * f - (cen.y - hdrH)
                                    clampScroll()
                                    ev.changes.forEach { it.consume() }
                                } else if (ranging) {
                                    val ch = pressed[0]
                                    val (r, col) = cellAt(ch.position)
                                    if (r != selR2 || col != selC2) { selR2 = r; selC2 = col }
                                    // Scroll along when dragging near an edge.
                                    if (ch.position.x > viewW - 30f * dp) scrollX += 12f * dp else if (ch.position.x < hdrW + 10f * dp) scrollX -= 12f * dp
                                    if (ch.position.y > viewH - 30f * dp) scrollY += 12f * dp else if (ch.position.y < hdrH + 10f * dp) scrollY -= 12f * dp
                                    clampScroll()
                                    ch.consume()
                                } else if (!pinched) {
                                    val ch = pressed[0]
                                    vt.addPosition(ch.uptimeMillis, ch.position)
                                    if (!panning && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) panning = true
                                    if (panning) {
                                        val d = ch.position - ch.previousPosition
                                        scrollX -= d.x; scrollY -= d.y
                                        clampScroll()
                                        ch.consume()
                                    }
                                }
                            }
                            if (panning) {
                                val v = vt.calculateVelocity()
                                scope.launch {
                                    AnimationState(scrollX, -v.x).animateDecay(decay) {
                                        scrollX = value; clampScroll()
                                        if (scrollX != value) cancelAnimation()
                                    }
                                }
                                scope.launch {
                                    AnimationState(scrollY, -v.y).animateDecay(decay) {
                                        scrollY = value; clampScroll()
                                        if (scrollY != value) cancelAnimation()
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(sheet, geo, editing, rangeMode) {
                        detectTapGestures(
                            onTap = { pos ->
                                val u = unit()
                                val col = geo.find(geo.colX, ((scrollX + pos.x - hdrW) / u).coerceAtLeast(0f))
                                val row = geo.find(geo.rowY, ((scrollY + pos.y - hdrH) / u).coerceAtLeast(0f))
                                when {
                                    pos.x < hdrW && pos.y < hdrH -> {}
                                    pos.y < hdrH -> if (commit()) { selR = 0; selC = col; selR2 = 1_048_575; selC2 = col; loadBar() }
                                    pos.x < hdrW -> if (commit()) { selR = row; selC = 0; selR2 = row; selC2 = 16383; loadBar() }
                                    else -> select(row, col, extend = editing && rangeMode)
                                }
                            },
                            onDoubleTap = { pos ->
                                if (pos.x < hdrW || pos.y < hdrH) return@detectTapGestures
                                val u = unit()
                                select(geo.find(geo.rowY, (scrollY + pos.y - hdrH) / u), geo.find(geo.colX, (scrollX + pos.x - hdrW) / u))
                                if (!editing) { editing = true; loadBar() }
                                runCatching { barFocus.requestFocus() }
                            },
                        )
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    @Suppress("UNUSED_EXPRESSION") version
                    val u = unit()
                    val w = size.width; val h = size.height
                    val c0 = geo.find(geo.colX, scrollX / u)
                    val r0 = geo.find(geo.rowY, scrollY / u)
                    var c1 = c0
                    while (c1 < geo.nCols - 1 && geo.colX[c1 + 1] * u - scrollX < w - hdrW) c1++
                    var r1 = r0
                    while (r1 < geo.nRows - 1 && geo.rowY[r1 + 1] * u - scrollY < h - hdrH) r1++
                    fun cx(col: Int) = hdrW + geo.colX[col.coerceIn(0, geo.nCols)] * u - scrollX
                    fun ry(row: Int) = hdrH + geo.rowY[row.coerceIn(0, geo.nRows)] * u - scrollY
                    val view = XRange(r0, c0, r1, c1)
                    val merges = sheet.merges.filter { it.intersects(view) }
                    fun inMerge(r: Int, col: Int) = merges.isNotEmpty() && merges.any { it.contains(r, col) }
                    val sel = selection()
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        // Only the grid's own area: drawColor would paint over the top bar too.
                        paints.fill.color = cellBg.toArgb()
                        nc.drawRect(0f, 0f, w, h, paints.fill)
                        nc.save()
                        nc.clipRect(hdrW, hdrH, w, h)
                        // Fills.
                        for (r in r0..r1) for (col in c0..c1) {
                            val cell = sheet.get(r, col) ?: continue
                            val fill = book.style(cell.s).fill ?: continue
                            paints.fill.color = fill
                            nc.drawRect(cx(col), ry(r), cx(col + 1), ry(r + 1), paints.fill)
                        }
                        // Grid lines.
                        paints.grid.color = gridCol.toArgb()
                        for (col in c0..c1 + 1) { val x = cx(col); nc.drawLine(x, hdrH, x, h, paints.grid) }
                        for (r in r0..r1 + 1) { val y = ry(r); nc.drawLine(hdrW, y, w, y, paints.grid) }
                        // Merged areas cover the lines inside them.
                        for (m in merges) {
                            val st = book.style(sheet.get(m.r1, m.c1)?.s ?: 0)
                            paints.fill.color = st.fill ?: cellBg.toArgb()
                            nc.drawRect(cx(m.c1) + 0.5f, ry(m.r1) + 0.5f, cx(m.c2 + 1) - 0.5f, ry(m.r2 + 1) - 0.5f, paints.fill)
                        }
                        // Text.
                        val tp = paints.text
                        fun drawCellText(cellR: Int, cellC: Int, left0: Float, top: Float, right0: Float, bottom: Float, spill: Boolean) {
                            val cell = sheet.get(cellR, cellC) ?: return
                            if (cell.v == XVal.Empty) return
                            val st = book.style(cell.s)
                            val s = book.display(cell)
                            if (s.isEmpty()) return
                            val rh = bottom - top
                            if (rh <= 0.5f) return
                            tp.textSize = st.sizePt * 4f / 3f * u
                            tp.typeface = OfficeFonts.typeface(st.font, st.bold, st.italic)
                            tp.isUnderlineText = st.underline
                            tp.isStrikeThruText = st.strike
                            val fg = st.color
                            tp.color = if (fg == null || (dark && st.fill == null && isDarkColor(fg))) defText.toArgb() else fg
                            if (st.fill != null && fg == null) tp.color = android.graphics.Color.BLACK
                            val left = left0; var right = right0
                            val numeric = cell.v is XVal.Num
                            val align = st.hAlign ?: when (cell.v) { is XVal.Num -> "right"; is XVal.Bool, is XVal.Err -> "center"; else -> "left" }
                            val pad = 3f * u
                            val fm = tp.fontMetrics
                            val lineH = fm.descent - fm.ascent
                            if (st.wrap && !numeric) {
                                // Wrapped text: break into lines that fit the cell.
                                val lines = ArrayList<String>()
                                for (para in s.split('\n')) {
                                    var rest = para
                                    if (rest.isEmpty()) lines.add("")
                                    while (rest.isNotEmpty() && lines.size < 200) {
                                        var n = tp.breakText(rest, true, (right - left - 2 * pad).coerceAtLeast(4f), null).coerceAtLeast(1)
                                        if (n < rest.length) { val sp = rest.lastIndexOf(' ', n); if (sp > 0) n = sp + 1 }
                                        lines.add(rest.substring(0, n).trimEnd()); rest = rest.substring(n)
                                    }
                                }
                                val total = lines.size * lineH
                                var y = when (st.vAlign) { "top" -> top + pad; "center" -> top + (rh - total) / 2; else -> bottom - pad - total } - fm.ascent
                                nc.save(); nc.clipRect(left, top, right, bottom)
                                for (ln in lines) {
                                    val tw = tp.measureText(ln)
                                    val x = when (align) { "right" -> right - pad - tw; "center", "centerContinuous" -> (left + right - tw) / 2; else -> left + pad }
                                    nc.drawText(ln, x, y, tp)
                                    y += lineH
                                }
                                nc.restore()
                                return
                            }
                            if (spill && (align == "left" || align == "general" || align == "fill" || align == "justify")) {
                                // Text spills into empty cells on the right, like Excel.
                                var k = cellC + 1
                                while (!numeric && k < geo.nCols && k <= c1 + 6 && tp.measureText(s) > right - left - 6f && sheet.get(cellR, k)?.v.let { it == null || it == XVal.Empty } && !inMerge(cellR, k)) {
                                    right = cx(k + 1); k++
                                }
                            }
                            val tw = tp.measureText(s)
                            val shown = if (numeric && tw > right - left - pad) "#".repeat(maxOf(1, ((right - left - pad) / tp.measureText("#")).toInt())) else s
                            val tw2 = tp.measureText(shown)
                            val x = when (align) {
                                "right" -> right - pad - tw2
                                "center", "centerContinuous" -> (left + right - tw2) / 2
                                else -> left + pad
                            }
                            val y = when (st.vAlign) {
                                "top" -> top + pad - fm.ascent
                                "center", "distributed", "justify" -> top + (rh - lineH) / 2 - fm.ascent
                                else -> bottom - pad.coerceAtMost((rh - lineH).coerceAtLeast(0f)) - fm.descent
                            }
                            nc.save()
                            nc.clipRect(left, top, right, bottom)
                            nc.drawText(shown, x, y, tp)
                            nc.restore()
                        }
                        for (r in r0..r1) for (col in c0..c1) {
                            if (inMerge(r, col)) continue
                            drawCellText(r, col, cx(col), ry(r), cx(col + 1), ry(r + 1), true)
                        }
                        for (m in merges) drawCellText(m.r1, m.c1, cx(m.c1), ry(m.r1), cx(m.c2 + 1), ry(m.r2 + 1), false)
                        // Borders.
                        val bp = paints.border
                        for (r in r0..r1) for (col in c0..c1) {
                            val cell = sheet.get(r, col) ?: continue
                            val b = book.style(cell.s).border ?: continue
                            val l = cx(col); val t = ry(r); val rr = cx(col + 1); val bb = ry(r + 1)
                            for (i in 0..3) {
                                val side = b[i] ?: continue
                                bp.color = if (dark && isDarkColor(side.color)) 0xFFAAAAAA.toInt() else side.color
                                bp.strokeWidth = (side.w * u).coerceAtLeast(1f)
                                bp.pathEffect = if (side.dashed) android.graphics.DashPathEffect(floatArrayOf(4f * u, 3f * u), 0f) else null
                                when (i) {
                                    0 -> nc.drawLine(l, t, l, bb, bp)
                                    1 -> nc.drawLine(l, t, rr, t, bp)
                                    2 -> nc.drawLine(rr, t, rr, bb, bp)
                                    else -> nc.drawLine(l, bb, rr, bb, bp)
                                }
                            }
                        }
                        // Selection.
                        if (sel.intersects(view)) {
                            val sl = cx(sel.c1); val st = ry(sel.r1); val sr = cx(minOf(sel.c2 + 1, geo.nCols)); val sb = ry(minOf(sel.r2 + 1, geo.nRows))
                            if (!sel.single && sheet.mergeAt(sel.r1, sel.c1) != sel) {
                                paints.fill.color = c.accent.copy(alpha = 0.12f).toArgb()
                                nc.drawRect(sl, st, sr, sb, paints.fill)
                            }
                            paints.sel.color = c.accent.toArgb()
                            paints.sel.strokeWidth = 2.2f * dp
                            nc.drawRect(sl, st, sr, sb, paints.sel)
                            if (editing) {
                                paints.fill.color = c.accent.toArgb()
                                nc.drawCircle(sr, sb, 5.5f * dp, paints.fill)
                                paints.fill.color = cellBg.toArgb()
                                nc.drawCircle(sr, sb, 3f * dp, paints.fill)
                            }
                        }
                        nc.restore()

                        // Headers (always on screen).
                        paints.fill.color = hdrBg.toArgb()
                        nc.drawRect(0f, 0f, w, hdrH, paints.fill)
                        nc.drawRect(0f, 0f, hdrW, h, paints.fill)
                        val ht = paints.hdrText
                        ht.textSize = 12f * dp
                        ht.color = c.secondary.toArgb()
                        nc.save()
                        nc.clipRect(hdrW, 0f, w, hdrH)
                        for (col in c0..c1) {
                            val l = cx(col); val r = cx(col + 1)
                            if (r - l < 1f) continue
                            val on = col in sel.c1..sel.c2
                            if (on) { paints.fill.color = hdrSel.toArgb(); nc.drawRect(l, 0f, r, hdrH, paints.fill) }
                            ht.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                            nc.drawText(XRef.colName(col), (l + r) / 2, hdrH / 2 + ht.textSize * 0.35f, ht)
                            nc.drawLine(r, 0f, r, hdrH, paints.grid)
                        }
                        nc.restore()
                        nc.save()
                        nc.clipRect(0f, hdrH, hdrW, h)
                        for (r in r0..r1) {
                            val t = ry(r); val b = ry(r + 1)
                            if (b - t < 1f) continue
                            val on = r in sel.r1..sel.r2
                            if (on) { paints.fill.color = hdrSel.toArgb(); nc.drawRect(0f, t, hdrW, b, paints.fill) }
                            ht.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                            nc.drawText((r + 1).toString(), hdrW / 2, (t + b) / 2 + ht.textSize * 0.35f, ht)
                            nc.drawLine(0f, b, hdrW, b, paints.grid)
                        }
                        nc.restore()
                        nc.drawLine(hdrW, 0f, hdrW, h, paints.grid)
                        nc.drawLine(0f, hdrH, w, hdrH, paints.grid)
                    }
                }
                if (sheet.truncated) {
                    Text(
                        "This sheet is very large; only the first part is shown.", color = c.secondary, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).clip(CircleShape).background(c.bar).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            // Choices for the toolbar open over the bottom of the grid.
            if (editing && panel != null) Box(Modifier.align(Alignment.BottomCenter)) {
                val close = { panel = null }
                when (panel!!) {
                    XPanel.Font -> RibbonPanel("Font", close) { FontList(cur.font) { f -> styleOp("font:$f", font = styler().fontName(f)); panel = null } }
                    XPanel.Size -> RibbonPanel("Font Size", close) { SizeGrid(cur.sizePt) { s -> styleOp("sz:$s", font = styler().size(s)) } }
                    XPanel.Color -> RibbonPanel("Font Colour", close) {
                        ColorGrid(cur.color, "Automatic") { col -> styleOp("fc:$col", font = styler().fontColor(col)); panel = null }
                    }
                    XPanel.Fill -> RibbonPanel("Fill Colour", close) {
                        ColorGrid(cur.fill, "No Fill") { col -> styleOp("fill:$col", fill = styler().fillColor(col)); panel = null }
                    }
                    XPanel.Number -> RibbonPanel("Number Format", close) {
                        val cell = sheet.get(selR, selC)
                        for ((code, label) in numberFormats) {
                            val sample = cell?.v?.takeIf { it is XVal.Num }?.let { XFormat.format(it, code, book.date1904) } ?: ""
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap { styleOp("nf:$code", numFmt = code); panel = null }.padding(horizontal = 8.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(label, color = c.label, fontSize = 16.sp, modifier = Modifier.weight(1f))
                                Text(sample, color = c.secondary, fontSize = 14.sp, maxLines = 1)
                                if (cur.numFmt == code) Text("  ✓", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    XPanel.Borders -> RibbonPanel("Borders", close) {
                        for ((k, label, g) in listOf(Triple("all", "All Borders", G.BorderAll), Triple("outline", "Outside Borders", G.BorderOut), Triple("none", "No Border", G.BorderNone))) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap { borders(k); panel = null }.padding(horizontal = 8.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { Glyph(g, c.label); Spacer(Modifier.width(12.dp)); Text(label, color = c.label, fontSize = 16.sp) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            for ((k, l) in listOf("top" to "Top", "bottom" to "Bottom", "left" to "Left", "right" to "Right")) Box(Modifier.weight(1f)) { Chip(l, false, fill = true) { borders(k); panel = null } }
                        }
                    }
                }
            }
        }

        if (editing) {
            val has = true
            RibbonBar(bottomInset = false) {
                RGlyph(G.Undo, enabled = history.canUndo) { undo() }
                RGlyph(G.Redo, enabled = history.canRedo) { redo() }
                RGlyph(G.Range, on = rangeMode) { rangeMode = !rangeMode; if (rangeMode) toast("Tap another cell to select a range. Or drag the corner handle.") }
                RSep()
                RDrop(cur.font ?: "Calibri", width = 116.dp, family = OfficeFonts.family(cur.font)) { panel = if (panel == XPanel.Font) null else XPanel.Font }
                RDrop(OfficeFonts.fmt(cur.sizePt), width = 56.dp) { panel = if (panel == XPanel.Size) null else XPanel.Size }
                RSep()
                RLetter("B", cur.bold, has, FontWeight.Bold) { styleOp("b:${!cur.bold}", font = styler().flag("b", !cur.bold)) }
                RLetter("I", cur.italic, has, style = FontStyle.Italic, family = FontFamily.Serif) { styleOp("i:${!cur.italic}", font = styler().flag("i", !cur.italic)) }
                RLetter("U", cur.underline, has, deco = TextDecoration.Underline) { styleOp("u:${!cur.underline}", font = styler().flag("u", !cur.underline)) }
                RLetter("S", cur.strike, has, deco = TextDecoration.LineThrough) { styleOp("s:${!cur.strike}", font = styler().flag("strike", !cur.strike)) }
                RColor("A", cur.color?.let { Color(it) } ?: Color.Black) { panel = if (panel == XPanel.Color) null else XPanel.Color }
                RColor("", cur.fill?.let { Color(it) }, glyph = G.Rect) { panel = if (panel == XPanel.Fill) null else XPanel.Fill }
                RSep()
                val ha = cur.hAlign
                RGlyph(G.AlignL, ha == "left") { styleOp("ha:left", align = styler().alignAttr("horizontal", if (ha == "left") null else "left")) }
                RGlyph(G.AlignC, ha == "center") { styleOp("ha:center", align = styler().alignAttr("horizontal", if (ha == "center") null else "center")) }
                RGlyph(G.AlignR, ha == "right") { styleOp("ha:right", align = styler().alignAttr("horizontal", if (ha == "right") null else "right")) }
                val va = cur.vAlign
                RGlyph(G.VTop, va == "top") { styleOp("va:top", align = styler().alignAttr("vertical", "top")) }
                RGlyph(G.VMid, va == "center") { styleOp("va:center", align = styler().alignAttr("vertical", "center")) }
                RGlyph(G.VBottom, va == null || va == "bottom") { styleOp("va:bottom", align = styler().alignAttr("vertical", null)) }
                RGlyph(G.Wrap, cur.wrap) { styleOp("wrap:${!cur.wrap}", align = styler().alignAttr("wrapText", if (cur.wrap) null else "1")) }
                RSep()
                RDrop(numberFormats.firstOrNull { it.first == cur.numFmt }?.second ?: if (cur.numFmt == "General") "General" else "Custom", width = 100.dp) {
                    panel = if (panel == XPanel.Number) null else XPanel.Number
                }
                RGlyph(G.BorderAll) { panel = if (panel == XPanel.Borders) null else XPanel.Borders }
                RGlyph(G.Merge, on = sheet.merges.any { it.intersects(selection()) }) {
                    val sel = selection()
                    if (!commit()) return@RGlyph
                    checkpoint(sel)
                    val msg = runCatching { book.toggleMerge(sheet, sel, styler()) }.getOrElse { "That change couldn't be made." }
                    if (msg != null) toast(msg)
                    dirty = true; version++; loadBar()
                }
                RSep()
                RGlyph(G.RowAdd) { rowsCols(rows = true, insert = true) }
                RGlyph(G.RowDel) { rowsCols(rows = true, insert = false) }
                RGlyph(G.ColAdd) { rowsCols(rows = false, insert = true) }
                RGlyph(G.ColDel) { rowsCols(rows = false, insert = false) }
                RSep()
                for (asc in listOf(true, false)) RText(if (asc) "A→Z" else "Z→A") {
                    if (!commit()) return@RText
                    val sel = selection()
                    val area = if (sel.single) sheet.currentRegion(sel.r1, sel.c1) else sheet.usedPart(sel)
                    checkpoint(area)
                    val msg = runCatching { book.sortRange(sheet, sel, selC, asc) }.getOrElse { "That change couldn't be made." }
                    if (msg != null) toast(msg)
                    dirty = true; version++; loadBar()
                }
                RText("Σ") {
                    val sel = selection()
                    if (!commit()) return@RText
                    checkpoint(XRange(sel.r1, sel.c1, minOf(sel.r2 + 1, 1_048_575), minOf(sel.c2 + 1, 16383)))
                    val at = runCatching { book.autoSum(sheet, sel) }.getOrNull()
                    if (at == null) toast("Select the numbers to add up, or the cell below them.")
                    else { dirty = true; selR = at.first; selC = at.second; selR2 = selR; selC2 = selC; version++; loadBar(); reveal() }
                }
                RText("Clear", color = c.red) { val sel = selection(); op(sel) { book.clearRange(sheet, sel) } }
            }
        }

        // Sheet tabs.
        Row(
            Modifier.fillMaxWidth().background(c.bg).navigationBarsPadding().padding(vertical = 8.dp).horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (editing) {
                GlassPill("+ Row", height = 36.dp) { select(maxOf(sheet.maxRow + 1, 0), 0); reveal() }
                GlassPill("+ Column", height = 36.dp) { select(0, maxOf(sheet.maxCol + 1, 0)); reveal() }
            }
            if (visible.size > 1 || !editing) visible.forEachIndexed { i, sh ->
                val on = sh === sheet
                Text(
                    sh.name, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) c.accent else c.label, maxLines = 1,
                    modifier = Modifier.clip(CircleShape).background(if (on) c.accent.copy(alpha = 0.15f) else c.fill)
                        .tap { if (commit()) { sheetIdx = i; panel = null } }.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (ask) SaveChangesDialog(
        onSave = { ask = false; finish(true) },
        onDiscard = { ask = false; finish(false) },
        onCancel = { ask = false },
    )
}

private fun isDarkColor(c: Int): Boolean {
    val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
    return r * 0.299 + g * 0.587 + b * 0.114 < 60
}
