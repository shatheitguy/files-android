package com.photos.files.ui

import android.graphics.Paint
import android.graphics.Typeface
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
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photos.files.data.XBook
import com.photos.files.data.XRef
import com.photos.files.data.XSheet
import com.photos.files.data.XVal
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
    var scrollX by remember(sheet) { mutableFloatStateOf(0f) }
    var scrollY by remember(sheet) { mutableFloatStateOf(0f) }
    var zoom by remember(sheet) { mutableFloatStateOf(1f) }
    var viewW by remember { mutableFloatStateOf(1f) }
    var viewH by remember { mutableFloatStateOf(1f) }
    var bar by remember { mutableStateOf(TextFieldValue("")) }
    var barOrig by remember { mutableStateOf("") }
    val barFocus = remember { FocusRequester() }

    val dp = density.density
    val hdrW = 46f * dp
    val hdrH = 26f * dp
    fun unit() = dp * zoom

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

    /** Puts the edit bar's text into the selected cell. */
    fun commit(): Boolean {
        if (!editing || bar.text == barOrig) return true
        val err = book.setInput(sheet, selR, selC, bar.text)
        if (err != null) { Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show(); return false }
        dirty = true
        version++
        loadBar()
        return true
    }

    fun select(r: Int, col: Int) {
        if (!commit()) return
        selR = r.coerceIn(0, 1_048_575); selC = col.coerceIn(0, 16383)
        if (selR >= geo.nRows - 5) extraRows += 50
        if (selC >= geo.nCols - 3) extraCols += 10
        loadBar()
    }

    fun finish(save: Boolean) {
        if (save) commit()
        focus.clearFocus()
        if (save && dirty) host.save({ book.saveParts() }) { editing = false; dirty = false }
        else if (!save && dirty) { editing = false; dirty = false; host.reload() }
        else editing = false
    }

    BackHandler(enabled = editing) { if (dirty || bar.text != barOrig) ask = true else finish(false) }

    androidx.compose.runtime.LaunchedEffect(sheet, version) { loadBar() }

    val paints = remember {
        object {
            val text = Paint(Paint.ANTI_ALIAS_FLAG)
            val fill = Paint()
            val grid = Paint().apply { strokeWidth = 1f }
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
                Text(XRef.name(selR, selC), color = c.secondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 12.dp, end = 10.dp).widthIn(min = 40.dp))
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
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .onSizeChanged { viewW = it.width.toFloat(); viewH = it.height.toFloat(); clampScroll() }
                .pointerInput(sheet, geo) {
                    val decay = splineBasedDecay<Float>(this)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val vt = VelocityTracker()
                        vt.addPosition(down.uptimeMillis, down.position)
                        var panning = false
                        var pinched = false
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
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
                .pointerInput(sheet, geo, editing) {
                    detectTapGestures(
                        onTap = { pos ->
                            if (pos.x < hdrW || pos.y < hdrH) return@detectTapGestures
                            val u = unit()
                            val col = geo.find(geo.colX, (scrollX + pos.x - hdrW) / u)
                            val row = geo.find(geo.rowY, (scrollY + pos.y - hdrH) / u)
                            select(row, col)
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
                fun cx(col: Int) = hdrW + geo.colX[col] * u - scrollX
                fun ry(row: Int) = hdrH + geo.rowY[row] * u - scrollY
                drawIntoCanvas { cv ->
                    val nc = cv.nativeCanvas
                    nc.drawColor(cellBg.toArgb())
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
                    // Text.
                    val tp = paints.text
                    for (r in r0..r1) {
                        val rh = (geo.rowY[r + 1] - geo.rowY[r]) * u
                        if (rh <= 0.5f) continue
                        for (col in c0..c1) {
                            val cell = sheet.get(r, col) ?: continue
                            if (cell.v == XVal.Empty) continue
                            val st = book.style(cell.s)
                            val s = book.display(cell)
                            if (s.isEmpty()) continue
                            tp.textSize = st.sizePt * 4f / 3f * u
                            tp.typeface = Typeface.create(Typeface.DEFAULT, when {
                                st.bold && st.italic -> Typeface.BOLD_ITALIC; st.bold -> Typeface.BOLD; st.italic -> Typeface.ITALIC; else -> Typeface.NORMAL
                            })
                            tp.isUnderlineText = st.underline
                            tp.isStrikeThruText = st.strike
                            val fg = st.color
                            tp.color = if (fg == null || (dark && st.fill == null && isDarkColor(fg))) defText.toArgb() else fg
                            if (st.fill != null && fg == null) tp.color = android.graphics.Color.BLACK
                            val left = cx(col); var right = cx(col + 1)
                            val numeric = cell.v is XVal.Num
                            val align = st.hAlign ?: when (cell.v) { is XVal.Num -> "right"; is XVal.Bool, is XVal.Err -> "center"; else -> "left" }
                            if (align == "left" || align == "general" || align == "fill" || align == "justify") {
                                // Text spills into empty cells on the right, like Excel.
                                var k = col + 1
                                while (!numeric && k < geo.nCols && k <= c1 + 6 && tp.measureText(s) > right - left - 6f && sheet.get(r, k)?.v.let { it == null || it == XVal.Empty }) {
                                    right = cx(k + 1); k++
                                }
                            }
                            val pad = 3f * u
                            val tw = tp.measureText(s)
                            val shown = if (numeric && tw > right - left - pad) "#".repeat(maxOf(1, ((right - left - pad) / tp.measureText("#")).toInt())) else s
                            val tw2 = tp.measureText(shown)
                            val x = when (align) {
                                "right" -> right - pad - tw2
                                "center", "centerContinuous" -> (left + right - tw2) / 2
                                else -> left + pad
                            }
                            val top = ry(r); val bottom = ry(r + 1)
                            val fm = tp.fontMetrics
                            val y = bottom - (rh - (fm.descent - fm.ascent)).coerceAtLeast(0f) / 2 - fm.descent
                            nc.save()
                            nc.clipRect(left, top, right, bottom)
                            nc.drawText(shown, x, y, tp)
                            nc.restore()
                        }
                    }
                    // Selection.
                    if (selR in r0..r1 && selC in c0..c1) {
                        paints.sel.color = c.accent.toArgb()
                        paints.sel.strokeWidth = 2.2f * dp
                        nc.drawRect(cx(selC), ry(selR), cx(selC + 1), ry(selR + 1), paints.sel)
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
                        if (col == selC) { paints.fill.color = hdrSel.toArgb(); nc.drawRect(l, 0f, r, hdrH, paints.fill) }
                        ht.typeface = if (col == selC) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        nc.drawText(XRef.colName(col), (l + r) / 2, hdrH / 2 + ht.textSize * 0.35f, ht)
                        nc.drawLine(r, 0f, r, hdrH, paints.grid)
                    }
                    nc.restore()
                    nc.save()
                    nc.clipRect(0f, hdrH, hdrW, h)
                    for (r in r0..r1) {
                        val t = ry(r); val b = ry(r + 1)
                        if (b - t < 1f) continue
                        if (r == selR) { paints.fill.color = hdrSel.toArgb(); nc.drawRect(0f, t, hdrW, b, paints.fill) }
                        ht.typeface = if (r == selR) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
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

        // Sheet tabs, and in edit mode quick row/column adding.
        Row(
            Modifier.fillMaxWidth().background(c.bg).navigationBarsPadding().padding(vertical = 8.dp).horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (editing) {
                GlassPill("+ Row", height = 36.dp) { select(maxOf(sheet.maxRow + 1, 0), 0); reveal() }
                GlassPill("+ Column", height = 36.dp) { select(0, maxOf(sheet.maxCol + 1, 0)); reveal() }
                if (book.input(sheet.get(selR, selC)).isNotEmpty()) GlassPill("Clear", height = 36.dp, color = c.red) {
                    bar = TextFieldValue(""); commit()
                }
            }
            if (visible.size > 1 || !editing) visible.forEachIndexed { i, sh ->
                val on = sh === sheet
                Text(
                    sh.name, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) c.accent else c.label, maxLines = 1,
                    modifier = Modifier.clip(CircleShape).background(if (on) c.accent.copy(alpha = 0.15f) else c.fill)
                        .tap { if (commit()) sheetIdx = i }.padding(horizontal = 14.dp, vertical = 8.dp),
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
