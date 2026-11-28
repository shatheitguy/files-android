package com.photos.files.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.photos.files.data.OfficeFiles
import com.photos.files.data.PBox
import com.photos.files.data.PDeck
import com.photos.files.data.PFill
import com.photos.files.data.PGeom
import com.photos.files.data.PLine
import com.photos.files.data.PPara
import com.photos.files.data.PPic
import com.photos.files.data.PShape
import com.photos.files.data.PSlide
import com.photos.files.data.PTable
import com.photos.files.data.PText
import com.photos.files.data.Pkg
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun PptxView(deck: PDeck, pkg: Pkg, host: OfficeHost) {
    val c = LocalIos.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var presenting by remember { mutableStateOf<Int?>(null) }
    var current by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val ratio = if (deck.cy > 0) deck.cx / deck.cy else 16f / 9f

    fun dirty() = deck.dirty

    fun finish(save: Boolean) {
        focus.clearFocus()
        if (save && dirty()) host.save({ deck.saveParts().mapValues { OfficeFiles.bytesWriter(it.value) } }) { editing = false }
        else if (!save && dirty()) { editing = false; host.reload() }
        else { deck.slides.forEach { s -> s.editables.forEach { it.edit = null } }; editing = false }
    }

    BackHandler(enabled = editing && presenting == null) { if (dirty()) ask = true else finish(false) }

    if (deck.slides.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("This presentation has no slides.", color = c.secondary, fontSize = 17.sp) }
        ScreenTopBar(host.title, true, onBack = host.onClose)
        return
    }

    val statusTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }

    if (!editing) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = statusTop + 72.dp, bottom = 40.dp, start = 14.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(deck.slides, key = { i, _ -> i }) { i, s ->
                Column {
                    SlideView(
                        s, deck, pkg,
                        Modifier.fillMaxWidth().aspectRatio(ratio).shadow(3.dp, RoundedCornerShape(4.dp))
                            .graphicsLayer { alpha = if (s.hidden) 0.5f else 1f }
                            .pointerInput(i) { detectTapGestures(onTap = { current = i }, onDoubleTap = { presenting = i }) },
                    )
                    Text("${i + 1}", color = c.secondary, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp))
                }
            }
        }
        ScreenTopBar(host.title, true, onBack = host.onClose) {
            GlassCircle(IosIcons.Play) { presenting = list.firstVisibleItemIndex }
            GlassCircle(IosIcons.Pencil) { current = list.firstVisibleItemIndex.coerceIn(0, deck.slides.lastIndex); editing = true }
            GlassCircle(IosIcons.Share) { host.share() }
            GlassCircle(IosIcons.More) { host.openElsewhere() }
        }
    } else {
        val slide = deck.slides[current.coerceIn(0, deck.slides.lastIndex)]
        val requesters = remember(slide) { slide.editables.associateWith { FocusRequester() } }
        Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
            ScreenTopBar(host.title, true, onBack = null, leading = {
                GlassPill("Cancel") { if (dirty()) ask = true else finish(false) }
            }) { GlassPill("Done", color = c.accent, enabled = !host.saving) { finish(true) } }
            SlideView(
                slide, deck, pkg,
                Modifier.padding(horizontal = 14.dp).fillMaxWidth().aspectRatio(ratio).shadow(3.dp, RoundedCornerShape(4.dp)),
                onShapeTap = { g -> requesters[g]?.let { runCatching { it.requestFocus() } } },
            )
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val eds = slide.editables
                if (eds.isEmpty()) item {
                    Text("This slide has no text to edit.", color = c.secondary, fontSize = 15.sp, modifier = Modifier.padding(8.dp))
                }
                itemsIndexed(eds, key = { i, _ -> "${slide.index}-$i" }) { _, g ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (c.dark) c.card else c.grouped).padding(12.dp)) {
                        Text(g.label.uppercase(), color = c.secondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        BasicTextField(
                            value = g.edit ?: g.originalText,
                            onValueChange = { g.edit = it },
                            textStyle = TextStyle(color = c.label, fontSize = 17.sp),
                            cursorBrush = SolidColor(c.accent),
                            visualTransformation = LineBreaks,
                            modifier = Modifier.fillMaxWidth().focusRequester(requesters.getValue(g)),
                        )
                    }
                }
            }
            LazyRow(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(deck.slides, key = { i, _ -> i }) { i, s ->
                    Box(
                        Modifier.height(54.dp).aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
                            .border(if (i == current) 2.5.dp else 0.5.dp, if (i == current) c.accent else c.separator, RoundedCornerShape(4.dp))
                            .tap { focus.clearFocus(); current = i },
                    ) { SlideView(s, deck, pkg, Modifier.fillMaxSize()) }
                }
            }
        }
    }

    presenting?.let { start -> Presenter(deck, pkg, start.coerceIn(0, deck.slides.lastIndex)) { presenting = null } }

    if (ask) SaveChangesDialog(
        onSave = { ask = false; finish(true) },
        onDiscard = { ask = false; finish(false) },
        onCancel = { ask = false },
    )
}

/** Line breaks inside a paragraph are stored as U+2028; show them as new lines. */
private object LineBreaks : VisualTransformation {
    override fun filter(text: AnnotatedString) =
        TransformedText(AnnotatedString(text.text.replace(' ', '\n')), OffsetMapping.Identity)
}

/** Full screen, one slide at a time: swipe or tap the right side for the next slide, the left side to go back. */
@Composable
private fun Presenter(deck: PDeck, pkg: Pkg, start: Int, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val slides = remember(deck) { deck.slides.filter { !it.hidden }.ifEmpty { deck.slides } }
    val first = slides.indexOfFirst { it.index >= start }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = first) { slides.size }
    var showCount by remember { mutableStateOf(true) }
    LaunchedEffect(pager.currentPage) { showCount = true; kotlinx.coroutines.delay(1500); showCount = false }
    DisposableEffect(Unit) {
        val w = (ctx as? Activity)?.window
        val ctl = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler { onExit() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).blockTouches()) {
        val wPx = constraints.maxWidth.toFloat()
        HorizontalPager(pager, Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures { pos ->
                scope.launch {
                    if (pos.x < wPx / 3) { if (pager.currentPage > 0) pager.animateScrollToPage(pager.currentPage - 1) }
                    else if (pager.currentPage < slides.lastIndex) pager.animateScrollToPage(pager.currentPage + 1)
                    else onExit()
                }
            }
        }) { page ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SlideView(slides[page], deck, pkg, Modifier.fillMaxSize().wrapContentSize().aspectRatio(deck.cx / deck.cy))
            }
        }
        AnimatedVisibility(showCount, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) {
            Text(
                "${pager.currentPage + 1} of ${slides.size}", color = Color.White, fontSize = 14.sp,
                modifier = Modifier.clip(CircleShape).background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
        Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp)) {
            Text("Done", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(CircleShape).background(Color(0x66000000)).tap(onClick = onExit).padding(horizontal = 16.dp, vertical = 9.dp))
        }
    }
}

// ---------- Slide drawing ----------

@Composable
fun SlideView(slide: PSlide, deck: PDeck, pkg: Pkg, modifier: Modifier, onShapeTap: ((PGeom) -> Unit)? = null) {
    BoxWithConstraints(modifier.clipToBounds().background(Color.White)) {
        val scale = constraints.maxWidth / deck.cx
        when (val bg = slide.bg) {
            is PFill.Solid -> Box(Modifier.fillMaxSize().background(Color(bg.color)))
            is PFill.Image -> PkgImage(pkg, bg.part, Modifier.fillMaxSize(), ContentScale.Crop)
            else -> {}
        }
        for (s in slide.layers) ShapeView(s, scale, pkg, null)
        for (s in slide.shapes) ShapeView(s, scale, pkg, onShapeTap)
    }
}

@Composable
private fun ShapeView(s: PShape, scale: Float, pkg: Pkg, onTap: ((PGeom) -> Unit)?) {
    val density = LocalDensity.current
    val f = s.frame
    val wPx = max(f.w * scale, 1f)
    val hPx = max(f.h * scale, 1f)
    val mod = Modifier
        .offset { IntOffset((f.x * scale).roundToInt(), (f.y * scale).roundToInt()) }
        .requiredSize(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
        .graphicsLayer { rotationZ = f.rot }
    when (s) {
        is PGeom -> Box(
            mod.then(if (onTap != null && s.editable) Modifier.pointerInput(s) { detectTapGestures { onTap(s) } } else Modifier),
        ) {
            if (s.fill != null || s.line != null) Canvas(Modifier.fillMaxSize()) { drawGeom(s, scale) }
            val text = s.text
            if (text != null) TextBody(text, s.edit, scale, density)
        }
        is PPic -> Box(mod.graphicsLayer { scaleX = if (f.flipH) -1f else 1f; scaleY = if (f.flipV) -1f else 1f }) { SlidePicture(pkg, s) }
        is PLine -> Canvas(mod) {
            val sx = if (f.flipH) size.width else 0f; val ex = if (f.flipH) 0f else size.width
            val sy = if (f.flipV) size.height else 0f; val ey = if (f.flipV) 0f else size.height
            drawLine(Color(s.color), Offset(sx, sy), Offset(ex, ey), strokeWidth = max(1f, s.w * scale))
        }
        is PTable -> Column(mod) {
            val total = s.cols.sum().takeIf { it > 0f }
            for ((h, cells) in s.rows) {
                Row(Modifier.fillMaxWidth().height(with(density) { max(h * scale, 1f).toDp() })) {
                    var gi = 0
                    for (cell in cells) {
                        val w = (gi until gi + cell.span).sumOf { (s.cols.getOrNull(it) ?: 0f).toDouble() }.toFloat()
                        gi += cell.span
                        Box(
                            Modifier.weight(if (total != null && w > 0f) w else 1f).fillMaxHeight()
                                .background(cell.fill?.let { Color(it) } ?: Color.Transparent)
                                .border(0.5.dp, Color(0x55000000)),
                        ) { cell.text?.let { TextBody(it, null, scale, density) } }
                    }
                }
            }
        }
        is PBox -> Box(mod.background(Color(0x0F000000)).border(0.5.dp, Color(0x33000000)), contentAlignment = Alignment.Center) {
            Text(s.label, color = Color(0x99000000), fontSize = with(density) { (min(wPx, hPx) / 8f).coerceIn(6f, 60f).toSp() })
        }
    }
}

private fun DrawScope.drawGeom(g: PGeom, scale: Float) {
    val fill = (g.fill as? PFill.Solid)?.color?.let { Color(it) }
    val stroke = g.line?.let { Color(it) }
    val sw = max(1f, g.lineW * scale)
    val w = size.width; val h = size.height
    fun paint(block: (Boolean) -> Unit) { if (fill != null) block(true); if (stroke != null) block(false) }
    when (g.geom) {
        "ellipse", "circle" -> paint { isFill ->
            if (isFill) drawOval(fill!!, Offset.Zero, size) else drawOval(stroke!!, Offset(sw / 2, sw / 2), Size(w - sw, h - sw), style = Stroke(sw))
        }
        "roundRect", "snipRoundRect", "round2SameRect" -> {
            val r = min(w, h) * (g.adj ?: 0.16667f)
            paint { isFill ->
                if (isFill) drawRoundRect(fill!!, cornerRadius = CornerRadius(r, r))
                else drawRoundRect(stroke!!, Offset(sw / 2, sw / 2), Size(w - sw, h - sw), CornerRadius(r, r), style = Stroke(sw))
            }
        }
        "triangle", "rtTriangle", "diamond", "rightArrow", "leftArrow", "upArrow", "downArrow", "chevron", "homePlate", "pentagon", "hexagon" -> {
            val p = Path().apply {
                when (g.geom) {
                    "triangle" -> { moveTo(w / 2, 0f); lineTo(w, h); lineTo(0f, h) }
                    "rtTriangle" -> { moveTo(0f, 0f); lineTo(w, h); lineTo(0f, h) }
                    "diamond" -> { moveTo(w / 2, 0f); lineTo(w, h / 2); lineTo(w / 2, h); lineTo(0f, h / 2) }
                    "rightArrow" -> { moveTo(0f, h * 0.25f); lineTo(w - h / 2, h * 0.25f); lineTo(w - h / 2, 0f); lineTo(w, h / 2); lineTo(w - h / 2, h); lineTo(w - h / 2, h * 0.75f); lineTo(0f, h * 0.75f) }
                    "leftArrow" -> { moveTo(w, h * 0.25f); lineTo(h / 2, h * 0.25f); lineTo(h / 2, 0f); lineTo(0f, h / 2); lineTo(h / 2, h); lineTo(h / 2, h * 0.75f); lineTo(w, h * 0.75f) }
                    "upArrow" -> { moveTo(w * 0.25f, h); lineTo(w * 0.25f, w / 2); lineTo(0f, w / 2); lineTo(w / 2, 0f); lineTo(w, w / 2); lineTo(w * 0.75f, w / 2); lineTo(w * 0.75f, h) }
                    "downArrow" -> { moveTo(w * 0.25f, 0f); lineTo(w * 0.25f, h - w / 2); lineTo(0f, h - w / 2); lineTo(w / 2, h); lineTo(w, h - w / 2); lineTo(w * 0.75f, h - w / 2); lineTo(w * 0.75f, 0f) }
                    "chevron" -> { val k = min(h / 2, w / 2); moveTo(0f, 0f); lineTo(w - k, 0f); lineTo(w, h / 2); lineTo(w - k, h); lineTo(0f, h); lineTo(k, h / 2) }
                    "homePlate", "pentagon" -> { val k = min(h / 2, w / 2); moveTo(0f, 0f); lineTo(w - k, 0f); lineTo(w, h / 2); lineTo(w - k, h); lineTo(0f, h) }
                    else -> { val k = w / 4; moveTo(k, 0f); lineTo(w - k, 0f); lineTo(w, h / 2); lineTo(w - k, h); lineTo(k, h); lineTo(0f, h / 2) }
                }
                close()
            }
            paint { isFill -> if (isFill) drawPath(p, fill!!) else drawPath(p, stroke!!, style = Stroke(sw)) }
        }
        "line", "straightConnector1" -> if (stroke != null) drawLine(stroke, Offset.Zero, Offset(w, h), sw)
        else -> paint { isFill ->
            if (isFill) drawRect(fill!!) else drawRect(stroke!!, Offset(sw / 2, sw / 2), Size(w - sw, h - sw), style = Stroke(sw))
        }
    }
}

@Composable
private fun SlidePicture(pkg: Pkg, p: PPic) {
    val img = rememberPkgImage(pkg, p.part, 1400)
    if (img == null) { Box(Modifier.fillMaxSize().background(Color(0x0A000000))); return }
    val cr = p.crop
    if (cr.all { it == 0f }) { Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds); return }
    Canvas(Modifier.fillMaxSize()) {
        val l = (img.width * cr[0]).roundToInt().coerceIn(0, img.width - 1)
        val t = (img.height * cr[1]).roundToInt().coerceIn(0, img.height - 1)
        val r = (img.width * (1 - cr[2])).roundToInt().coerceIn(l + 1, img.width)
        val b = (img.height * (1 - cr[3])).roundToInt().coerceIn(t + 1, img.height)
        drawImage(img, IntOffset(l, t), IntSize(r - l, b - t), IntOffset.Zero, IntSize(size.width.roundToInt(), size.height.roundToInt()))
    }
}

private fun paraText(p: PPara, scale: Float, density: Density, override: String?, bulletOn: Boolean): AnnotatedString {
    val b = AnnotatedString.Builder()
    fun sp(pt: Float) = with(density) { (pt * 12700f * scale).toSp() }
    val first = p.runs.firstOrNull()
    if (bulletOn && p.bullet != null) {
        val start = b.length
        b.append(p.bullet + "  ")
        b.addStyle(SpanStyle(color = Color(first?.color ?: p.emptyColor), fontSize = sp(first?.sizePt ?: p.emptySizePt)), start, b.length)
    }
    if (override != null) {
        val start = b.length
        b.append(override.replace(' ', '\n'))
        val r = first
        b.addStyle(
            SpanStyle(
                color = Color(r?.color ?: p.emptyColor), fontSize = sp(r?.sizePt ?: p.emptySizePt),
                fontWeight = if (r?.bold == true) FontWeight.Bold else null, fontStyle = if (r?.italic == true) FontStyle.Italic else null,
            ),
            start, b.length,
        )
        return b.toAnnotatedString()
    }
    for (r in p.runs) {
        val start = b.length
        b.append(r.text.replace(' ', '\n'))
        b.addStyle(
            SpanStyle(
                color = Color(r.color), fontSize = sp(r.sizePt),
                fontWeight = if (r.bold) FontWeight.Bold else null,
                fontStyle = if (r.italic) FontStyle.Italic else null,
                textDecoration = when {
                    r.underline && r.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                    r.underline -> TextDecoration.Underline; r.strike -> TextDecoration.LineThrough; else -> null
                },
            ),
            start, b.length,
        )
    }
    return b.toAnnotatedString()
}

@Composable
private fun TextBody(t: PText, edit: String?, scale: Float, density: Density) {
    fun px(emu: Float) = with(density) { (emu * scale).toDp() }
    Box(
        Modifier.fillMaxSize().padding(start = px(t.insets[0]), top = px(t.insets[1]), end = px(t.insets[2]), bottom = px(t.insets[3])),
    ) {
        val align = when (t.anchor) { 1 -> Alignment.Center; 2 -> Alignment.BottomCenter; else -> Alignment.TopCenter }
        Column(Modifier.fillMaxWidth().wrapContentHeight(align = when (t.anchor) { 1 -> Alignment.CenterVertically; 2 -> Alignment.Bottom; else -> Alignment.Top }, unbounded = true).align(align)) {
            val lines: List<Pair<PPara, String?>> = if (edit != null) {
                val parts = edit.split('\n')
                parts.mapIndexedNotNull { i, s -> (t.paras.getOrNull(i) ?: t.paras.lastOrNull())?.let { it to s } }
            } else t.paras.map { it to null }
            for ((p, ov) in lines) {
                val text = paraText(p, scale, density, ov, ov == null || ov.isNotBlank())
                val empty = text.isEmpty()
                val align2 = when (p.align) { 1 -> TextAlign.Center; 2 -> TextAlign.End; 3 -> TextAlign.Justify; else -> TextAlign.Start }
                Text(
                    if (empty) AnnotatedString(" ") else text,
                    style = TextStyle(
                        textAlign = align2,
                        fontSize = with(density) { (p.emptySizePt * 12700f * scale).toSp() },
                        lineHeight = with(density) { ((p.runs.maxOfOrNull { it.sizePt } ?: p.emptySizePt) * 1.18f * 12700f * scale).toSp() },
                    ),
                    softWrap = true,
                    modifier = Modifier.fillMaxWidth().padding(start = px(p.indentEmu.coerceAtMost(3_000_000f) * 0.6f)),
                )
            }
        }
    }
}
