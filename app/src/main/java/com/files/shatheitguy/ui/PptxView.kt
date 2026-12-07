package com.files.shatheitguy.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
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
import com.files.shatheitguy.data.OfficeImages
import com.files.shatheitguy.data.PBox
import com.files.shatheitguy.data.PCh
import com.files.shatheitguy.data.PDeck
import com.files.shatheitguy.data.PEff
import com.files.shatheitguy.data.PFill
import com.files.shatheitguy.data.PFrame
import com.files.shatheitguy.data.PGeom
import com.files.shatheitguy.data.PLine
import com.files.shatheitguy.data.PPara
import com.files.shatheitguy.data.PPic
import com.files.shatheitguy.data.PShape
import com.files.shatheitguy.data.PSlide
import com.files.shatheitguy.data.PTable
import com.files.shatheitguy.data.PText
import com.files.shatheitguy.data.PTextEdit
import com.files.shatheitguy.data.PXml
import com.files.shatheitguy.data.Pkg
import com.files.shatheitguy.data.clampTo
import com.files.shatheitguy.data.kids
import com.files.shatheitguy.data.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One step of undo: every changed part of the package, and the slide shown. */
private class PSnap(val parts: Map<String, ByteArray?>, val slide: Int) {
    val size: Long get() = parts.values.sumOf { (it?.size ?: 0).toLong() } + 256
}

/**
 * Editing state for a presentation. Shape and slide commands write straight into the package overlay
 * (see [PDeck]); text typed into a box is kept in a [PTextEdit] and written when the next command runs,
 * the box is left, or the file is saved.
 */
private class SlideEditor(first: PDeck, val pkg: Pkg, val msg: (String) -> Unit) {
    var deck by mutableStateOf(first)
    var cur by mutableIntStateOf(0)
    var dirty by mutableStateOf(false)
    /** The selected shape, by its element (shapes directly on the slide) or its text body (shapes in groups). */
    var selEl by mutableStateOf<Element?>(null)
    var selBody by mutableStateOf<Element?>(null)
    var te by mutableStateOf<PTextEdit?>(null)
    var textFocused by mutableStateOf(false)
    var tick by mutableIntStateOf(0)
    val history = UndoStack<PSnap>(50, 96L shl 20) { it.size }

    val slide: PSlide? get() = deck.slides.getOrNull(cur)
    val shape: PShape? get() { @Suppress("UNUSED_EXPRESSION") tick; return if (selEl == null && selBody == null) null else deck.find(cur, selEl, selBody) }

    private fun snap() = PSnap(pkg.overlaySnapshot(), cur)

    fun checkpoint() { runCatching { history.push(snap()) } }

    private fun restore(s: PSnap) {
        pkg.overlayRestore(s.parts)
        deck = PDeck.load(pkg)
        cur = s.slide.coerceIn(0, (deck.slides.size - 1).coerceAtLeast(0))
        clearSel()
        dirty = true
        tick++
    }

    fun undo() = runCatching { flushText(); history.undo(snap())?.let { restore(it) } }.onFailure { msg("Couldn't undo.") }
    fun redo() = runCatching { flushText(); history.redo(snap())?.let { restore(it) } }.onFailure { msg("Couldn't redo.") }

    fun clearSel() { selEl = null; selBody = null; te = null; textFocused = false }

    /** Writes typed text into the slide. */
    fun flushText() {
        val t = te ?: return
        if (!t.changed) return
        runCatching { t.writeTo(); deck.refresh(cur); dirty = true }.onFailure { msg("That change couldn't be made.") }
        sync()
    }

    /** Finds the selected shape again after the slide was read again, and rebuilds its text. */
    fun sync() {
        val sh = if (selEl == null && selBody == null) null else deck.find(cur, selEl, selBody)
        if (sh == null) { clearSel(); tick++; return }
        val body = (sh as? PGeom)?.txBody
        val text = (sh as? PGeom)?.text
        if (body != null && text != null) {
            val sel = te?.value?.selection
            val nt = PTextEdit(body, text)
            if (sel != null) nt.value = nt.value.copy(selection = sel.clampTo(nt.text.length))
            te = nt
            sh.te = nt
        } else te = null
        tick++
    }

    fun select(sh: PShape?) {
        flushText()
        if (sh == null) { clearSel(); tick++; return }
        selEl = sh.el
        selBody = (sh as? PGeom)?.txBody
        te = null
        textFocused = false
        sync()
    }

    fun goTo(i: Int) {
        flushText()
        clearSel()
        cur = i.coerceIn(0, (deck.slides.size - 1).coerceAtLeast(0))
        tick++
    }

    /** Runs a command as one undo step; anything that goes wrong is reported, never thrown. */
    fun cmd(block: () -> Unit) {
        flushText()
        checkpoint()
        runCatching(block).onFailure { msg("That change couldn't be made.") }
        dirty = true
        sync()
    }

    fun type(v: TextFieldValue) {
        val t = te ?: return
        if (v.text != t.text && !t.changed) checkpoint()
        t.edit(v)
        if (t.changed) dirty = true
    }

    // ----- text formatting -----

    private fun charRange(t: PTextEdit): IntRange {
        val s = t.value.selection
        return when {
            !textFocused -> 0 until t.text.length
            s.collapsed -> t.paraSpan(t.paraAt(s.start))
            else -> s.min until s.max
        }
    }

    fun fmt(f: (Element) -> Unit) {
        if (te == null) return
        cmd { val t = te ?: return@cmd; t.applyChars(charRange(t), f); t.writeTo(); deck.refresh(cur) }
    }

    fun para(f: (Element) -> Unit) {
        if (te == null) return
        cmd { val t = te ?: return@cmd; t.applyParas(charRange(t), f); t.writeTo(); deck.refresh(cur) }
    }

    /** The look at the start of the selection. */
    fun current(): PEff? {
        @Suppress("UNUSED_EXPRESSION") tick
        val t = te ?: return null
        @Suppress("UNUSED_EXPRESSION") t.rev
        val r = charRange(t)
        val txt = t.text
        val i = r.firstOrNull { it in txt.indices && txt[it] != '\n' && txt[it] != PTextEdit.LineBreak }
        val e = if (i != null) t.attrs[i].eff else t.paras.getOrNull(t.paraAt(r.first))?.def ?: return null
        return if (t.fontScale > 0f && t.fontScale != 1f) e.copy(sizePt = e.sizePt / t.fontScale) else e
    }

    fun all(test: (PEff) -> Boolean): Boolean {
        val t = te ?: return false
        @Suppress("UNUSED_EXPRESSION") t.rev
        val r = charRange(t)
        val txt = t.text
        val idx = r.filter { it in txt.indices && txt[it] != '\n' }
        return if (idx.isEmpty()) current()?.let(test) == true else idx.all { test(t.attrs[it].eff) }
    }

    /** The paragraph properties at the selection start. */
    fun paraAttr(name: String): String? {
        val t = te ?: return null
        @Suppress("UNUSED_EXPRESSION") t.rev
        return t.paras.getOrNull(t.paraAt(charRange(t).first))?.pPr?.getAttribute(name)?.ifEmpty { null }
    }

    fun paraAlign(): Int {
        val t = te ?: return -1
        @Suppress("UNUSED_EXPRESSION") t.rev
        val p = t.paras.getOrNull(t.paraAt(charRange(t).first)) ?: return -1
        return when (p.pPr?.getAttribute("algn")) { "ctr" -> 1; "r" -> 2; "just", "dist" -> 3; "l" -> 0; else -> p.src?.align ?: 0 }
    }

    fun listKind(): String? {
        val t = te ?: return null
        @Suppress("UNUSED_EXPRESSION") t.rev
        val p = t.paras.getOrNull(t.paraAt(charRange(t).first)) ?: return null
        val own = p.pPr?.kids()?.firstOrNull { it.ln == "buNone" || it.ln == "buChar" || it.ln == "buAutoNum" }
        return when (own?.ln) {
            "buNone" -> null; "buChar" -> "bullet"; "buAutoNum" -> "number"
            else -> p.src?.bullet?.let { if (it.firstOrNull()?.isDigit() == true || it.endsWith(".") && it.length > 1) "number" else "bullet" }
        }
    }

    // ----- shapes -----

    fun moveTo(sh: PShape, f: PFrame) {
        val el = sh.el ?: return
        cmd { deck.setFrame(cur, el, f) }
    }

    fun addShape(kind: String) {
        cmd {
            val e = deck.addShape(cur, kind)
            selEl = e; selBody = null
            (deck.find(cur, e) as? PGeom)?.let { selBody = it.txBody }
        }
    }

    fun deleteSel() {
        val el = selEl ?: return
        cmd { deck.delete(cur, el); clearSel() }
    }

    fun fill(color: Int?) { val el = selEl ?: return; cmd { deck.setFill(cur, el, color) } }
    fun outline(color: Int?) { val el = selEl ?: return; cmd { deck.setOutline(cur, el, color) } }
    fun background(color: Int?) = cmd { deck.setBackground(cur, color) }

    // ----- slides -----

    fun slideOp(block: (PDeck) -> Int?) {
        flushText()
        checkpoint()
        runCatching {
            val ni = block(deck) ?: return@runCatching
            deck = PDeck.load(pkg)
            cur = ni.coerceIn(0, (deck.slides.size - 1).coerceAtLeast(0))
        }.onFailure {
            // Put the package back as it was.
            history.peekUndo()?.let { s -> pkg.overlayRestore(s.parts); runCatching { deck = PDeck.load(pkg) } }
            msg("That change couldn't be made.")
        }
        clearSel()
        dirty = true
        tick++
    }
}

private enum class SPanel { Font, Size, Color, Spacing, Shapes, Fill, Outline, Background }

@Composable
fun PptxView(deck0: PDeck, pkg: Pkg, host: OfficeHost) {
    val c = LocalIos.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val ed = remember(deck0) { SlideEditor(deck0, pkg) { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
    val deck = ed.deck
    var editing by remember { mutableStateOf(false) }
    var presenting by remember { mutableStateOf<Int?>(null) }
    var ask by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<SPanel?>(null) }
    val list = rememberLazyListState()
    val ratio = if (deck.cy > 0) deck.cx / deck.cy else 16f / 9f

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val img = withContext(Dispatchers.IO) { OfficeImages.read(ctx, uri) }
            if (img == null) { Toast.makeText(ctx, "That picture couldn't be read.", Toast.LENGTH_SHORT).show(); return@launch }
            ed.cmd { val e = ed.deck.addPicture(ed.cur, img); ed.selEl = e; ed.selBody = null }
        }
    }

    fun finish(save: Boolean) {
        focus.clearFocus()
        panel = null
        ed.flushText()
        if (save && ed.dirty) host.save({ ed.deck.saveParts() }) { editing = false }
        else if (!save && ed.dirty) { editing = false; host.reload() }
        else { ed.clearSel(); editing = false }
    }

    BackHandler(enabled = editing && presenting == null) {
        when {
            panel != null -> panel = null
            ed.selEl != null || ed.selBody != null -> { focus.clearFocus(); ed.select(null) }
            ed.dirty -> ask = true
            else -> finish(false)
        }
    }

    if (deck.slides.isEmpty() && !editing) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("This presentation has no slides.", color = c.secondary, fontSize = 17.sp) }
        ScreenTopBar(host.title, true, background = viewerBackground(), onBack = host.onClose)
        return
    }

    val statusTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }

    if (!editing) {
        // Two ways to read: one slide at a time (swipe, with a thumbnail strip) or all slides in a scroll.
        val prefs = remember { ctx.getSharedPreferences("office", android.content.Context.MODE_PRIVATE) }
        var bySlide by remember { mutableStateOf(prefs.getBoolean("pptSlides", true)) }
        val pager = androidx.compose.foundation.pager.rememberPagerState { deck.slides.size }
        val strip = rememberLazyListState()
        fun current() = (if (bySlide) pager.currentPage else list.firstVisibleItemIndex).coerceIn(0, deck.slides.lastIndex)
        fun switchTo(slides: Boolean) {
            if (slides == bySlide) return
            val at = current()
            bySlide = slides
            prefs.edit().putBoolean("pptSlides", slides).apply()
            scope.launch { if (slides) pager.scrollToPage(at) else list.scrollToItem(at) }
        }
        LaunchedEffect(pager.currentPage, bySlide) {
            if (bySlide) strip.animateScrollToItem((pager.currentPage - 2).coerceAtLeast(0))
        }
        val conf = androidx.compose.ui.platform.LocalConfiguration.current
        val landscape = conf.screenWidthDp > conf.screenHeightDp
        // In landscape a whole slide fits on screen: its width is limited by the screen height.
        val maxSlideW = ((conf.screenHeightDp.dp - statusTop - 140.dp).coerceAtLeast(120.dp)) * ratio
        var zoomed by remember { mutableStateOf(false) }
        if (bySlide) {
            Column(Modifier.fillMaxSize().padding(top = statusTop + 112.dp)) {
                androidx.compose.foundation.pager.HorizontalPager(
                    state = pager,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    pageSpacing = 16.dp,
                    beyondViewportPageCount = 1,
                    userScrollEnabled = !zoomed,
                ) { i ->
                    val s = deck.slides[i]
                    // Pinch or double-tap to zoom; drag to look around while zoomed.
                    var zoom by remember { mutableStateOf(1f) }
                    var off by remember { mutableStateOf(Offset.Zero) }
                    LaunchedEffect(pager.currentPage) { if (pager.currentPage != i) { zoom = 1f; off = Offset.Zero } }
                    LaunchedEffect(zoom, pager.currentPage) { if (pager.currentPage == i) zoomed = zoom > 1.01f }
                    BoxWithConstraints(
                        Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 6.dp)
                            .pointerInput(i) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val ev = awaitPointerEvent()
                                        if (ev.changes.count { it.pressed } >= 2 || zoom > 1.01f) {
                                            zoom = (zoom * ev.calculateZoom()).coerceIn(1f, 5f)
                                            val mx = size.width * (zoom - 1f) / 2f
                                            val my = size.height * (zoom - 1f) / 2f
                                            val o = off + ev.calculatePan()
                                            off = Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
                                            if (zoom <= 1.01f) { zoom = 1f; off = Offset.Zero }
                                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                        }
                                    } while (ev.changes.any { it.pressed })
                                }
                            }
                            .pointerInput(i) {
                                detectTapGestures(onDoubleTap = { p ->
                                    if (zoom > 1.01f) { zoom = 1f; off = Offset.Zero }
                                    else { zoom = 2.5f; off = Offset((size.width / 2f - p.x) * 1.5f, (size.height / 2f - p.y) * 1.5f) }
                                })
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val w = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
                        SlideView(
                            s, deck, pkg,
                            Modifier.size(w, w / ratio).graphicsLayer {
                                scaleX = zoom; scaleY = zoom; translationX = off.x; translationY = off.y
                                alpha = if (s.hidden) 0.5f else 1f
                            }.shadow(3.dp, RoundedCornerShape(4.dp)),
                        )
                    }
                }
                Text(
                    "${pager.currentPage + 1} / ${deck.slides.size}", color = c.secondary, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
                )
                // Thumbnails of every slide; tap one to go there (portrait only, so landscape slides stay big).
                if (!landscape) androidx.compose.foundation.lazy.LazyRow(
                    state = strip,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(deck.slides, key = { i, _ -> "t$i" }) { i, s ->
                        val on = i == pager.currentPage
                        Box(
                            Modifier.width(86.dp).aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
                                .border(if (on) 2.dp else 0.5.dp, if (on) systemAccent() else c.separator, RoundedCornerShape(4.dp))
                                .graphicsLayer { alpha = if (s.hidden) 0.5f else 1f }
                                .tap { scope.launch { pager.animateScrollToPage(i) } },
                        ) {
                            SlideView(s, deck, pkg, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = statusTop + 112.dp, bottom = 40.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(deck.slides, key = { i, _ -> i }) { i, s ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        SlideView(
                            s, deck, pkg,
                            Modifier.widthIn(max = maxSlideW).fillMaxWidth().aspectRatio(ratio).shadow(3.dp, RoundedCornerShape(4.dp))
                                .graphicsLayer { alpha = if (s.hidden) 0.5f else 1f }
                                .pointerInput(i) { detectTapGestures(onDoubleTap = { presenting = i }) },
                        )
                        Text("${i + 1}", color = c.secondary, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp))
                    }
                }
            }
        }
        ScreenTopBar(host.title, true, background = viewerBackground(), onBack = host.onClose) {
            GlassCircle(IosIcons.Play) { presenting = current() }
            GlassCircle(IosIcons.Pencil) { ed.goTo(current()); editing = true }
            GlassCircle(IosIcons.Share) { host.share() }
            GlassCircle(IosIcons.More) { host.openElsewhere() }
        }
        // Slides | Scroll switch under the top bar.
        Box(Modifier.fillMaxWidth().padding(top = statusTop + 68.dp), contentAlignment = Alignment.TopCenter) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(if (c.dark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)).padding(3.dp),
            ) {
                listOf(true to "Slides", false to "Scroll").forEach { (slides, label) ->
                    val on = bySlide == slides
                    Text(
                        label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        color = if (on) Color.White else c.label,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) systemAccent() else Color.Transparent)
                            .tap { switchTo(slides) }.padding(horizontal = 18.dp, vertical = 6.dp),
                    )
                }
            }
        }
    } else {
        @Suppress("UNUSED_EXPRESSION") ed.tick
        val slide = ed.slide
        val sel = ed.shape
        val te = ed.te
        val fieldFocus = remember { FocusRequester() }
        Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
            ScreenTopBar(host.title, true, onBack = null, leading = {
                GlassPill("Cancel") { if (ed.dirty) ask = true else finish(false) }
            }) { GlassPill("Done", color = c.accent, enabled = !host.saving) { finish(true) } }
            if (slide != null) EditSlide(
                ed, slide, pkg,
                Modifier.padding(horizontal = 14.dp).fillMaxWidth().aspectRatio(ratio).shadow(3.dp, RoundedCornerShape(4.dp)),
                onEditText = { runCatching { fieldFocus.requestFocus() } },
            )
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
                if (te != null && sel is PGeom) {
                    val bg = (sel.fill as? PFill.Solid)?.color?.takeIf { (it ushr 24) > 0x80 } ?: (slide?.bg as? PFill.Solid)?.color ?: 0xFFFFFFFF.toInt()
                    Text(sel.label.uppercase(), color = c.secondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    BasicTextField(
                        value = te.value,
                        onValueChange = { ed.type(it) },
                        textStyle = TextStyle(color = Color.Black, fontSize = 17.sp),
                        cursorBrush = SolidColor(if (isDark(bg)) Color.White else c.accent),
                        visualTransformation = SlideTextLook(te, te.rev),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(bg))
                            .border(0.5.dp, c.separator, RoundedCornerShape(10.dp)).padding(12.dp)
                            .focusRequester(fieldFocus).onFocusChanged { ed.textFocused = it.isFocused },
                    )
                } else {
                    Text(
                        if (sel != null) "Drag the shape to move it, or a corner to resize it. Use the toolbar to change its fill or outline."
                        else "Tap a text box, shape or picture to select it. Double-tap text to type.",
                        color = c.secondary, fontSize = 14.sp, modifier = Modifier.padding(4.dp),
                    )
                }
            }
            LazyRow(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(deck.slides, key = { i, s -> "$i:${s.part}" }) { i, s ->
                    Box(
                        Modifier.height(50.dp).aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
                            .border(if (i == ed.cur) 2.5.dp else 0.5.dp, if (i == ed.cur) c.accent else c.separator, RoundedCornerShape(4.dp))
                            .tap { focus.clearFocus(); ed.goTo(i) },
                    ) { SlideView(s, deck, pkg, Modifier.fillMaxSize()) }
                }
            }
            panel?.let { SlidePanel(it, ed, onClose = { panel = null }) }
            SlideRibbon(ed, onPanel = { panel = if (panel == it) null else it }, onPicture = {
                runCatching { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            })
        }
    }

    presenting?.let { start -> Presenter(deck, pkg, start.coerceIn(0, deck.slides.lastIndex)) { presenting = null } }

    if (ask) SaveChangesDialog(
        onSave = { ask = false; finish(true) },
        onDiscard = { ask = false; finish(false) },
        onCancel = { ask = false },
    )
}

private fun isDark(c: Int): Boolean {
    val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
    return r * 0.299 + g * 0.587 + b * 0.114 < 140
}

/** Shows the text being edited with its own fonts, sizes and colours (line breaks as new lines). */
private class SlideTextLook(val te: PTextEdit, val rev: Int) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val t = text.text
        val at = te.attrs
        // Capitals set by the slide's style show as capitals here too (same length, so positions still match).
        val shown = if (at.size == t.length && at.any { it.eff.caps })
            String(CharArray(t.length) { k -> if (at[k].eff.caps) t[k].uppercaseChar() else t[k] }) else t
        val b = AnnotatedString.Builder(shown.replace(PTextEdit.LineBreak, '\n'))
        if (at.size == t.length) {
            var i = 0
            while (i < t.length) {
                val ch = at[i]
                var j = i + 1
                while (j < t.length && at[j] === ch) j++
                if (ch !== PTextEdit.Nl) b.addStyle(spanFor(ch), i, j)
                i = j
            }
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }

    private fun spanFor(ch: PCh): SpanStyle {
        val e = ch.eff
        return SpanStyle(
            color = Color(e.color or (0xFF shl 24)),
            fontSize = (e.sizePt * 0.8f).coerceIn(12f, 36f).sp,
            fontWeight = if (e.bold) FontWeight.Bold else if (OfficeFonts.heavy(e.font)) FontWeight.Black else null,
            fontStyle = if (e.italic) FontStyle.Italic else null,
            fontFamily = OfficeFonts.family(e.font),
            textDecoration = deco(e.underline, e.strike),
            background = e.highlight?.let { Color(it) } ?: Color.Unspecified,
        )
    }

    override fun equals(other: Any?) = other is SlideTextLook && other.te === te && other.rev == rev
    override fun hashCode() = System.identityHashCode(te) * 31 + rev
}

private fun deco(u: Boolean, s: Boolean): TextDecoration? = when {
    u && s -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
    u -> TextDecoration.Underline
    s -> TextDecoration.LineThrough
    else -> null
}

/** The slide being edited: tap to select, drag to move, drag a corner handle to resize. */
@Composable
private fun EditSlide(ed: SlideEditor, slide: PSlide, pkg: Pkg, modifier: Modifier, onEditText: () -> Unit) {
    val c = LocalIos.current
    val density = LocalDensity.current
    val deck = ed.deck
    BoxWithConstraints(modifier) {
        val scale = constraints.maxWidth / deck.cx
        val handle = with(density) { 22.dp.toPx() }
        SlideView(slide, deck, pkg, Modifier.fillMaxSize())
        @Suppress("UNUSED_EXPRESSION") ed.tick
        val sel = ed.shape
        fun hit(pos: Offset): PShape? {
            val x = pos.x / scale; val y = pos.y / scale
            val tol = handle / scale / 2
            return slide.shapes.asReversed().firstOrNull { s ->
                (s.el != null || (s is PGeom && s.editable)) &&
                    x >= s.frame.x - tol && x <= s.frame.x + s.frame.w + tol && y >= s.frame.y - tol && y <= s.frame.y + s.frame.h + tol
            }
        }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(slide) {
                    detectTapGestures(
                        onTap = { pos -> val h = hit(pos); if (h == null || h !== ed.shape) ed.select(h) },
                        onDoubleTap = { pos -> val h = hit(pos); if (h !== ed.shape) ed.select(h); if (ed.te != null) onEditText() },
                    )
                }
                .pointerInput(slide, sel) {
                    val s = sel ?: return@pointerInput
                    if (s.el == null) return@pointerInput
                    var mode = -1
                    var start = s.frame
                    var acc = Offset.Zero
                    detectDragGestures(
                        onDragStart = { pos ->
                            val f = s.frame
                            val l = f.x * scale; val t = f.y * scale; val r = (f.x + f.w) * scale; val b = (f.y + f.h) * scale
                            fun near(x: Float, y: Float) = abs(pos.x - x) < handle && abs(pos.y - y) < handle
                            mode = when {
                                near(r, b) -> 3; near(l, b) -> 2; near(r, t) -> 1; near(l, t) -> 0
                                pos.x in (l - handle / 2)..(r + handle / 2) && pos.y in (t - handle / 2)..(b + handle / 2) -> 4
                                else -> -1
                            }
                            start = f
                            acc = Offset.Zero
                        },
                        onDrag = { ch, d ->
                            if (mode < 0) return@detectDragGestures
                            ch.consume()
                            acc += d
                            val dx = acc.x / scale; val dy = acc.y / scale
                            val minW = deck.cx * 0.01f
                            s.frame = when (mode) {
                                4 -> start.copy(x = start.x + dx, y = start.y + dy)
                                else -> {
                                    val left = mode == 0 || mode == 2
                                    val top = mode == 0 || mode == 1
                                    var x = start.x; var y = start.y; var w = start.w; var h = start.h
                                    if (left) { w = max(minW, start.w - dx); x = start.x + start.w - w } else w = max(minW, start.w + dx)
                                    if (s is PLine) { if (top) { h = start.h - dy; y = start.y + dy } else h = start.h + dy; if (h < 0) { y += h; h = -h } }
                                    else if (top) { h = max(minW, start.h - dy); y = start.y + start.h - h } else h = max(minW, start.h + dy)
                                    start.copy(x = x, y = y, w = w, h = h)
                                }
                            }
                        },
                        onDragEnd = { if (mode >= 0 && s.frame != start) { val f = s.frame; s.frame = start; ed.moveTo(s, f) } },
                        onDragCancel = { s.frame = start },
                    )
                },
        ) {
            if (sel != null) Canvas(Modifier.fillMaxSize()) {
                val f = sel.frame
                val l = f.x * scale; val t = f.y * scale; val w = max(f.w * scale, 2f); val h = max(f.h * scale, 2f)
                drawRect(c.accent, Offset(l, t), Size(w, h), style = Stroke(2.dp.toPx(), pathEffect = if (sel.el == null) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null))
                if (sel.el != null) for ((x, y) in listOf(l to t, l + w to t, l to t + h, l + w to t + h)) {
                    drawCircle(Color.White, 7.dp.toPx(), Offset(x, y))
                    drawCircle(c.accent, 7.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun SlideRibbon(ed: SlideEditor, onPanel: (SPanel) -> Unit, onPicture: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") ed.tick
    val te = ed.te
    val has = te != null
    val cur = ed.current()
    val sel = ed.shape
    val shapeHas = sel?.el != null
    RibbonBar {
        RGlyph(G.Undo, enabled = ed.history.canUndo) { ed.undo() }
        RGlyph(G.Redo, enabled = ed.history.canRedo) { ed.redo() }
        RSep()
        RDrop(cur?.font ?: "Font", width = 124.dp, enabled = has, family = OfficeFonts.family(cur?.font)) { onPanel(SPanel.Font) }
        RLetter("−", enabled = has) { ed.fmt(PXml.size(OfficeFonts.step(cur?.sizePt ?: 18f, false))) }
        RDrop(cur?.let { OfficeFonts.fmt(it.sizePt) } ?: "18", width = 58.dp, enabled = has) { onPanel(SPanel.Size) }
        RLetter("+", enabled = has) { ed.fmt(PXml.size(OfficeFonts.step(cur?.sizePt ?: 18f, true))) }
        val b = has && ed.all { it.bold }
        val i = has && ed.all { it.italic }
        val u = has && ed.all { it.underline }
        val s = has && ed.all { it.strike }
        RLetter("B", b, has, FontWeight.Bold) { ed.fmt(PXml.bold(!b)) }
        RLetter("I", i, has, style = FontStyle.Italic, family = FontFamily.Serif) { ed.fmt(PXml.italic(!i)) }
        RLetter("U", u, has, deco = TextDecoration.Underline) { ed.fmt(PXml.underline(!u)) }
        RLetter("S", s, has, deco = TextDecoration.LineThrough) { ed.fmt(PXml.strike(!s)) }
        RColor("A", cur?.color?.let { Color(it or (0xFF shl 24)) } ?: Color.Black, has) { onPanel(SPanel.Color) }
        RGlyph(G.Clear, enabled = has) { ed.fmt(PXml.clear) }
        RSep()
        val al = if (has) ed.paraAlign() else -1
        RGlyph(G.AlignL, al == 0, has) { ed.para(PXml.align("l")) }
        RGlyph(G.AlignC, al == 1, has) { ed.para(PXml.align("ctr")) }
        RGlyph(G.AlignR, al == 2, has) { ed.para(PXml.align("r")) }
        RGlyph(G.AlignJ, al == 3, has) { ed.para(PXml.align("just")) }
        val lk = if (has) ed.listKind() else null
        RGlyph(G.Bullets, lk == "bullet", has) { ed.para(PXml.list(if (lk == "bullet") null else "bullet")) }
        RGlyph(G.Numbers, lk == "number", has) { ed.para(PXml.list(if (lk == "number") null else "number")) }
        RGlyph(G.IndentLess, enabled = has) { ed.para(PXml.level(false)) }
        RGlyph(G.IndentMore, enabled = has) { ed.para(PXml.level(true)) }
        RGlyph(G.LineSpacing, enabled = has) { onPanel(SPanel.Spacing) }
        RSep()
        RGlyph(G.TextBox) { ed.addShape("text") }
        RGlyph(G.Rect) { onPanel(SPanel.Shapes) }
        RGlyph(G.Picture) { onPicture() }
        RColor("", (sel as? PGeom)?.fill.let { (it as? PFill.Solid)?.color?.let { col -> Color(col) } }, shapeHas && sel is PGeom, glyph = G.Range) { onPanel(SPanel.Fill) }
        RColor("", (sel as? PGeom)?.line?.let { Color(it) } ?: (sel as? PLine)?.color?.let { Color(it) }, shapeHas && (sel is PGeom || sel is PLine), glyph = G.Rect) { onPanel(SPanel.Outline) }
        RGlyph(G.Trash, enabled = shapeHas) { ed.deleteSel() }
        RSep()
        RGlyph(G.SlideAdd) { ed.slideOp { it.addSlide(ed.cur) } }
        RGlyph(G.SlideDup, enabled = ed.slide != null) { ed.slideOp { it.duplicateSlide(ed.cur) } }
        RGlyph(G.Up, enabled = ed.cur > 0) { ed.slideOp { it.moveSlide(ed.cur, -1) } }
        RGlyph(G.Down, enabled = ed.cur < ed.deck.slides.lastIndex) { ed.slideOp { it.moveSlide(ed.cur, 1) } }
        RText("Delete Slide", enabled = ed.deck.slides.size > 1, color = LocalIos.current.red) {
            ed.slideOp { d -> if (d.deleteSlide(ed.cur)) ed.cur.coerceAtMost(d.slides.size - 2) else null }
        }
        RText("Background") { onPanel(SPanel.Background) }
    }
}

@Composable
private fun SlidePanel(kind: SPanel, ed: SlideEditor, onClose: () -> Unit) {
    val c = LocalIos.current
    val cur = ed.current()
    when (kind) {
        SPanel.Font -> RibbonPanel("Font", onClose) { FontList(cur?.font) { f -> ed.fmt(PXml.font(f)); onClose() } }
        SPanel.Size -> RibbonPanel("Font Size", onClose) { SizeGrid(cur?.sizePt) { s -> ed.fmt(PXml.size(s)) } }
        SPanel.Color -> RibbonPanel("Font Colour", onClose) { ColorGrid(cur?.color, "Automatic") { col -> ed.fmt(PXml.color(col)); onClose() } }
        SPanel.Spacing -> RibbonPanel("Line & Paragraph Spacing", onClose) {
            Text("Line spacing", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (v in listOf(1f, 1.15f, 1.5f, 2f, 3f)) Box(Modifier.weight(1f)) { Chip(OfficeFonts.fmt(v), false, fill = true) { ed.para(PXml.lineSpacing(v)) } }
            }
            Spacer(Modifier.height(10.dp))
            Text("Space before", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (pt in listOf(0, 6, 12, 18, 24)) Box(Modifier.weight(1f)) { Chip("$pt pt", false, fill = true) { ed.para(PXml.spaceBefore(pt.toFloat())) } }
            }
            Spacer(Modifier.height(10.dp))
            Text("Space after", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (pt in listOf(0, 6, 12, 18, 24)) Box(Modifier.weight(1f)) { Chip("$pt pt", false, fill = true) { ed.para(PXml.spaceAfter(pt.toFloat())) } }
            }
        }
        SPanel.Shapes -> RibbonPanel("Insert Shape", onClose) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((g, k) in listOf(G.Rect to "rect", G.RoundRect to "roundRect", G.Ellipse to "ellipse", G.Arrow to "rightArrow", G.Line to "line")) {
                    Box(
                        Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(10.dp)).background(c.fill).tap { ed.addShape(k); onClose() },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(g, c.label, 28.dp) }
                }
            }
        }
        SPanel.Fill -> RibbonPanel("Shape Fill", onClose) {
            ColorGrid(((ed.shape as? PGeom)?.fill as? PFill.Solid)?.color, "No Fill") { col -> ed.fill(col); onClose() }
        }
        SPanel.Outline -> RibbonPanel("Shape Outline", onClose) {
            val sh = ed.shape
            ColorGrid((sh as? PGeom)?.line ?: (sh as? PLine)?.color, "No Outline") { col -> ed.outline(col); onClose() }
        }
        SPanel.Background -> RibbonPanel("Slide Background", onClose) {
            ColorGrid((ed.slide?.bg as? PFill.Solid)?.color, "Layout Background") { col -> ed.background(col); onClose() }
        }
    }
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
fun SlideView(slide: PSlide, deck: PDeck, pkg: Pkg, modifier: Modifier) {
    BoxWithConstraints(modifier.clipToBounds().background(Color.White)) {
        val scale = constraints.maxWidth / deck.cx
        when (val bg = slide.bg) {
            is PFill.Solid -> Box(Modifier.fillMaxSize().background(Color(bg.color)))
            is PFill.Image -> PkgImage(pkg, bg.part, Modifier.fillMaxSize(), ContentScale.Crop)
            else -> {}
        }
        for (s in slide.layers) ShapeView(s, scale, pkg)
        for (s in slide.shapes) ShapeView(s, scale, pkg)
    }
}

@Composable
private fun ShapeView(s: PShape, scale: Float, pkg: Pkg) {
    val density = LocalDensity.current
    val f = s.frame
    val wPx = max(f.w * scale, 1f)
    val hPx = max(f.h * scale, 1f)
    val mod = Modifier
        .offset { IntOffset((f.x * scale).roundToInt(), (f.y * scale).roundToInt()) }
        .requiredSize(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
        .graphicsLayer { rotationZ = f.rot }
    when (s) {
        is PGeom -> Box(mod) {
            if (s.fill != null || s.line != null) Canvas(Modifier.fillMaxSize()) { drawGeom(s, scale) }
            val text = s.te?.preview() ?: s.text
            if (text != null) TextBody(text, scale, density)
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
                        ) { cell.text?.let { TextBody(it, scale, density) } }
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

private fun paraText(p: PPara, scale: Float, density: Density): AnnotatedString {
    val b = AnnotatedString.Builder()
    fun sp(pt: Float) = with(density) { (pt * 12700f * scale).toSp() }
    val first = p.runs.firstOrNull { it.kind != 1 }
    if (p.bullet != null) {
        val start = b.length
        b.append(p.bullet + "  ")
        b.addStyle(SpanStyle(color = Color(first?.color ?: p.emptyColor), fontSize = sp(first?.sizePt ?: p.emptySizePt)), start, b.length)
    }
    for (r in p.runs) {
        val start = b.length
        b.append(r.text.replace(PTextEdit.LineBreak, '\n'))
        b.addStyle(
            SpanStyle(
                color = Color(r.color), fontSize = sp(r.sizePt),
                fontWeight = if (r.bold) FontWeight.Bold else if (OfficeFonts.heavy(r.font)) FontWeight.Black else null,
                fontStyle = if (r.italic) FontStyle.Italic else null,
                fontFamily = OfficeFonts.family(r.font),
                textDecoration = deco(r.underline, r.strike),
                background = r.highlight?.let { Color(it) } ?: Color.Unspecified,
            ),
            start, b.length,
        )
    }
    return b.toAnnotatedString()
}

@Composable
private fun TextBody(t: PText, scale: Float, density: Density) {
    fun px(emu: Float) = with(density) { (emu * scale).toDp() }
    Box(
        Modifier.fillMaxSize().padding(start = px(t.insets[0]), top = px(t.insets[1]), end = px(t.insets[2]), bottom = px(t.insets[3])),
    ) {
        val align = when (t.anchor) { 1 -> Alignment.Center; 2 -> Alignment.BottomCenter; else -> Alignment.TopCenter }
        // Text that comes out taller than its box (wider phone fonts) shrinks to fit, like PowerPoint's autofit.
        val centred = t.paras.firstOrNull()?.align == 1
        Column(Modifier.fillMaxWidth().layout { m, cons ->
            val p = m.measure(cons.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
            val bounded = cons.hasBoundedHeight
            val h = if (bounded) cons.maxHeight else p.height
            val k = if (bounded && p.height > h && h > 0) (h.toFloat() / p.height).coerceAtLeast(0.35f) else 1f
            val shown = (p.height * k).toInt()
            val y = when (t.anchor) { 1 -> (h - shown) / 2; 2 -> h - shown; else -> 0 }
            layout(cons.maxWidth, h) {
                p.placeWithLayer(0, y) {
                    scaleX = k; scaleY = k
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (centred) 0.5f else 0f, 0f)
                }
            }
        }) {
            for (p in t.paras) {
                val text = paraText(p, scale, density)
                val empty = text.isEmpty()
                val align2 = when (p.align) { 1 -> TextAlign.Center; 2 -> TextAlign.End; 3 -> TextAlign.Justify; else -> TextAlign.Start }
                val lh = (p.runs.maxOfOrNull { it.sizePt } ?: p.emptySizePt) * 1.18f * (if (p.lineSpacing > 0f) p.lineSpacing else 1f)
                Text(
                    if (empty) AnnotatedString(" ") else text,
                    style = TextStyle(
                        textAlign = align2,
                        fontSize = with(density) { (p.emptySizePt * 12700f * scale).toSp() },
                        lineHeight = with(density) { (lh * 12700f * scale).toSp() },
                    ),
                    softWrap = true,
                    modifier = Modifier.fillMaxWidth().padding(start = px(p.indentEmu.coerceAtMost(3_000_000f) * 0.6f)),
                )
            }
        }
    }
}
