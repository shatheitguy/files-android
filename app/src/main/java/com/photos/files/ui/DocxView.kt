package com.photos.files.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photos.files.data.DAlign
import com.photos.files.data.DBlock
import com.photos.files.data.DContainer
import com.photos.files.data.DGroup
import com.photos.files.data.DImage
import com.photos.files.data.DObj
import com.photos.files.data.DPara
import com.photos.files.data.DTable
import com.photos.files.data.DocxDoc
import com.photos.files.data.OfficeFiles
import com.photos.files.data.Pkg
import com.photos.files.data.RunStyle
import kotlin.math.min

/** Points to sp on screen: a bit larger than print so pages read comfortably on a phone. */
private const val PtToSp = 1.3f

private fun spanOf(st: RunStyle, zoom: Float): SpanStyle {
    val b = st.base
    val deco = when {
        st.underline && b.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        st.underline -> TextDecoration.Underline
        b.strike -> TextDecoration.LineThrough
        else -> null
    }
    val small = b.sup || b.sub
    return SpanStyle(
        color = b.color?.let { Color(it) } ?: Color.Black,
        fontSize = (b.sizePt * PtToSp * zoom * (if (small) 0.65f else 1f)).sp,
        fontWeight = if (st.bold) FontWeight.Bold else null,
        fontStyle = if (st.italic) FontStyle.Italic else null,
        textDecoration = deco,
        background = b.highlight?.let { Color(it) } ?: Color.Unspecified,
        baselineShift = when { b.sup -> BaselineShift.Superscript; b.sub -> BaselineShift.Subscript; else -> null },
    )
}

/**
 * Builds the styled text. For a text field ([field]) every character stays in place (pictures show as ▣),
 * so cursor positions match; for reading, pictures and hidden bits are left out.
 */
private fun annotated(text: String, attrs: List<Any>, zoom: Float, field: Boolean, objColor: Color): AnnotatedString {
    val b = AnnotatedString.Builder()
    var i = 0
    while (i < text.length) {
        val a = attrs.getOrNull(i)
        if (a is DObj) {
            if (field) {
                val start = b.length
                b.append(if (a.image != null) '▣' else DObj.HiddenChar)
                b.addStyle(SpanStyle(color = objColor), start, b.length)
            }
            i++
            continue
        }
        var j = i
        while (j < text.length && attrs.getOrNull(j) === a && attrs.getOrNull(j) !is DObj) j++
        if (j == i) j = i + 1
        val start = b.length
        val st = a as? RunStyle
        var piece = text.substring(i, j).replace(DObj.LineBreak, '\n')
        if (st?.base?.caps == true) piece = piece.uppercase().let { if (it.length == piece.length) it else piece }
        b.append(piece)
        if (st != null) b.addStyle(spanOf(st, zoom), start, b.length)
        i = j
    }
    return b.toAnnotatedString()
}

private class StyleTransformation(val attrs: List<Any>, val zoom: Float, val obj: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val t = text.text
        val a = if (attrs.size == t.length) attrs else List(t.length) { attrs.getOrNull(it) ?: Unit }
        return TransformedText(annotated(t, a, zoom, field = true, objColor = obj), OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is StyleTransformation && other.attrs === attrs && other.zoom == zoom
    override fun hashCode() = System.identityHashCode(attrs) * 31 + zoom.hashCode()
}

private class DocEditor(val doc: DocxDoc) {
    var editing by mutableStateOf(false)
    var dirty by mutableStateOf(false)
    var focused by mutableStateOf<DPara?>(null)
    var focusTarget by mutableStateOf<DPara?>(null)
    /** Bumped on every edit so the toolbar shows the current bold/italic/underline state. */
    var tick by mutableStateOf(0)

    fun change(p: DPara, v: androidx.compose.ui.text.input.TextFieldValue) {
        val before = p.text
        p.edit(v)
        if (p.text != before) dirty = true
        tick++
        splitLines(p)
    }

    /** A new line typed (or pasted) inside a paragraph starts a new paragraph. */
    private fun splitLines(p0: DPara) {
        var p = p0
        while (true) {
            val t = p.text
            val nl = t.indexOf('\n')
            if (nl < 0) return
            val c = doc.containerOf(p) ?: return
            val rest = t.substring(nl + 1)
            val restAttrs = p.attrs.subList(nl + 1, t.length).toList()
            p.set(t.substring(0, nl), p.attrs.subList(0, nl).toList(), TextRange(nl))
            p.dirty = true
            val np = doc.newParaLike(p)
            np.set(rest, restAttrs, TextRange(0))
            c.blocks.add(c.blocks.indexOf(p) + 1, np)
            doc.relabel()
            focusTarget = np
            dirty = true
            p = np
        }
    }

    /** Backspace at the very start joins this paragraph onto the one above. */
    fun mergeUp(p: DPara): Boolean {
        val c = doc.containerOf(p) ?: return false
        val i = c.blocks.indexOf(p)
        val prev = c.blocks.getOrNull(i - 1) as? DPara ?: return false
        val at = prev.text.length
        prev.set(prev.text + p.text, prev.attrs + p.attrs, TextRange(at))
        prev.dirty = true
        doc.remove(p)
        doc.relabel()
        focusTarget = prev
        dirty = true
        return true
    }

    fun addAfter() {
        val p = focused ?: doc.allParas().lastOrNull() ?: return
        val c = doc.containerOf(p) ?: return
        val np = doc.newParaLike(p)
        c.blocks.add(c.blocks.indexOf(p) + 1, np)
        doc.relabel()
        focusTarget = np
        dirty = true
    }

    fun deleteFocused() {
        val p = focused ?: return
        val c = doc.containerOf(p) ?: return
        val i = c.blocks.indexOf(p)
        doc.remove(p)
        doc.relabel()
        focusTarget = (c.blocks.getOrNull(i - 1) ?: c.blocks.getOrNull(i)) as? DPara
        focused = null
        dirty = true
    }

    private fun range(p: DPara): IntRange {
        val s = p.value.selection
        return if (s.collapsed) 0 until p.text.length else s.min until s.max
    }

    fun isOn(kind: Char): Boolean {
        @Suppress("UNUSED_EXPRESSION") tick
        val p = focused ?: return false
        val styles = range(p).mapNotNull { p.attrs.getOrNull(it) as? RunStyle }
        if (styles.isEmpty()) return p.defaultStyle.let { flag(it, kind) }
        return styles.all { flag(it, kind) }
    }

    private fun flag(s: RunStyle, kind: Char) = when (kind) { 'b' -> s.bold; 'i' -> s.italic; else -> s.underline }
    private fun with(s: RunStyle, kind: Char, v: Boolean) = when (kind) { 'b' -> s.copy(b = v); 'i' -> s.copy(i = v); else -> s.copy(u = v) }

    /** Bold / italic / underline for the selection, or the whole paragraph when nothing is selected. */
    fun toggle(kind: Char) {
        val p = focused ?: return
        val r = range(p)
        val on = !isOn(kind)
        val styles = r.mapNotNull { p.attrs.getOrNull(it) as? RunStyle }
        if (styles.isEmpty()) p.defaultStyle = with(p.defaultStyle, kind, on)
        else {
            val cache = HashMap<RunStyle, RunStyle>()
            p.attrs = p.attrs.mapIndexed { i, a -> if (i in r && a is RunStyle) cache.getOrPut(a) { with(a, kind, on) } else a }
        }
        p.dirty = true
        dirty = true
        tick++
    }
}

@Composable
fun DocxView(doc: DocxDoc, pkg: Pkg, host: OfficeHost) {
    val c = LocalIos.current
    val density = LocalDensity.current
    val ed = remember(doc) { DocEditor(doc) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var ask by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current

    fun finish(save: Boolean) {
        focus.clearFocus()
        if (save && ed.dirty) host.save({ mapOf(doc.part to OfficeFiles.bytesWriter(doc.save())) }) { ed.editing = false }
        else if (!save && ed.dirty) { ed.editing = false; host.reload() }
        else ed.editing = false
    }

    BackHandler(enabled = ed.editing) { if (ed.dirty) ask = true else finish(false) }

    val statusTop = WindowInsets.statusBars.getTop(density)
    val topPad = with(density) { statusTop.toDp() } + 72.dp
    val blocks = doc.body.blocks.toList()

    Box(
        Modifier.fillMaxSize().imePadding()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            zoom = (zoom * ev.calculateZoom()).coerceIn(0.6f, 2.5f)
                            ev.changes.forEach { it.consume() }
                        }
                    }
                }
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val pageW = maxWidth - 20.dp
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topPad, bottom = 140.dp),
            ) {
                item(key = "top") { Box(Modifier.padding(horizontal = 10.dp).fillMaxWidth().height(28.dp).background(Color.White)) }
                items(blocks, key = { it.id }) { b ->
                    Box(Modifier.padding(horizontal = 10.dp).fillMaxWidth().background(Color.White).padding(horizontal = (22 * zoom).coerceAtMost(30f).dp)) {
                        BlockView(b, ed, pkg, zoom, pageW)
                    }
                }
                item(key = "bottom") { Box(Modifier.padding(horizontal = 10.dp).fillMaxWidth().height(40.dp).background(Color.White)) }
            }
        }

        if (ed.editing) {
            ScreenTopBar(host.title, true, onBack = null, leading = {
                GlassPill("Cancel") { if (ed.dirty) ask = true else finish(false) }
            }) {
                GlassPill("Done", color = c.accent, enabled = !host.saving) { finish(true) }
            }
            Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)) {
                GlassCapsule {
                    FormatKey("B", ed.isOn('b'), FontWeight.Bold) { ed.toggle('b') }
                    FormatKey("I", ed.isOn('i'), style = FontStyle.Italic) { ed.toggle('i') }
                    FormatKey("U", ed.isOn('u'), deco = TextDecoration.Underline) { ed.toggle('u') }
                    Box(Modifier.width(0.5.dp).height(26.dp).background(c.separator))
                    FormatKey("¶+", false) { ed.addAfter() }
                    CapsuleIcon(IosIcons.Trash, enabled = ed.focused != null) { ed.deleteFocused() }
                }
            }
        } else {
            ScreenTopBar(host.title, true, onBack = host.onClose) {
                GlassCircle(IosIcons.Pencil) { ed.editing = true }
                GlassCircle(IosIcons.Share) { host.share() }
                GlassCircle(IosIcons.More) { host.openElsewhere() }
            }
        }
    }

    if (ask) SaveChangesDialog(
        onSave = { ask = false; finish(true) },
        onDiscard = { ask = false; finish(false) },
        onCancel = { ask = false },
    )
}

@Composable
private fun FormatKey(label: String, on: Boolean, weight: FontWeight? = null, style: FontStyle? = null, deco: TextDecoration? = null, onClick: () -> Unit) {
    val c = LocalIos.current
    val (_, _, fg) = glass()
    Box(
        Modifier.size(width = 46.dp, height = 50.dp).tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(34.dp).background(if (on) c.accent.copy(alpha = 0.18f) else Color.Transparent, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = if (on) c.accent else fg, fontSize = 19.sp, fontWeight = weight ?: FontWeight.Medium, fontStyle = style, textDecoration = deco)
        }
    }
}

@Composable
private fun BlockView(b: DBlock, ed: DocEditor, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    when (b) {
        is DPara -> ParaView(b, ed, pkg, zoom, maxW)
        is DTable -> TableView(b, ed, pkg, zoom, maxW)
        is DGroup -> ContainerView(b.container, ed, pkg, zoom, maxW)
    }
}

@Composable
private fun ContainerView(cont: DContainer, ed: DocEditor, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    Column(Modifier.fillMaxWidth()) {
        for (b in cont.blocks.toList()) androidx.compose.runtime.key(b.id) { BlockView(b, ed, pkg, zoom, maxW) }
    }
}

@Composable
private fun TableView(t: DTable, ed: DocEditor, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    val line = Color(0xFFBDBDC2)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).border(0.5.dp, line)) {
        for (row in t.rows) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                var gi = 0
                for (cell in row.cells) {
                    val w = (gi until gi + cell.span).sumOf { t.grid.getOrElse(it) { 0 } }.takeIf { it > 0 } ?: (1000 * cell.span)
                    gi += cell.span
                    Column(
                        Modifier.weight(w.toFloat()).fillMaxHeight().border(0.5.dp, line)
                            .background(cell.fill?.let { Color(it) } ?: Color.White).padding(horizontal = 5.dp, vertical = 3.dp),
                    ) { ContainerView(cell.container, ed, pkg, zoom, maxW) }
                }
            }
        }
    }
}

@Composable
private fun DocImageView(img: DImage, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    val w = min(img.wPt * PtToSp * zoom, maxW.value - 30f).coerceAtLeast(24f)
    PkgImage(pkg, img.part, Modifier.padding(vertical = 4.dp).width(w.dp).aspectRatio(img.wPt / img.hPt))
}

@Composable
private fun ParaView(p: DPara, ed: DocEditor, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    val c = LocalIos.current
    val align = when (p.align) { DAlign.Center -> TextAlign.Center; DAlign.End -> TextAlign.End; DAlign.Justify -> TextAlign.Justify; else -> TextAlign.Start }
    val base = p.defaultStyle
    val baseStyle = TextStyle(
        color = Color.Black,
        fontSize = (base.base.sizePt * PtToSp * zoom).sp,
        fontWeight = if (base.bold) FontWeight.Bold else null,
        textAlign = align,
    )
    val top = (p.spaceBeforeTw / 20f * 0.8f * zoom).coerceAtMost(28f)
    val bottom = (p.spaceAfterTw / 20f * 0.8f * zoom).coerceAtMost(28f)
    val indent = (p.indentTw / 20f * 0.6f * zoom).coerceIn(0f, 120f)
    val images = p.images
    Column(
        Modifier.fillMaxWidth().background(p.shade?.let { Color(it) } ?: Color.Transparent)
            .padding(start = indent.dp, top = top.dp, bottom = bottom.dp),
        horizontalAlignment = when (p.align) { DAlign.Center -> Alignment.CenterHorizontally; DAlign.End -> Alignment.End; else -> Alignment.Start },
    ) {
        for (img in images) DocImageView(img, pkg, zoom, maxW)
        Row(Modifier.fillMaxWidth()) {
            val label = p.listLabel
            if (!label.isNullOrEmpty()) {
                Text(label, style = baseStyle.copy(textAlign = TextAlign.Start), modifier = Modifier.padding(end = 6.dp).width((22 * zoom + label.length * 3).dp))
            }
            if (ed.editing) {
                val req = remember(p) { FocusRequester() }
                LaunchedEffect(ed.focusTarget) {
                    if (ed.focusTarget === p) { runCatching { req.requestFocus() }; ed.focusTarget = null }
                }
                val vt = remember(p.attrs, zoom) { StyleTransformation(p.attrs, zoom, c.accent) }
                BasicTextField(
                    value = p.value,
                    onValueChange = { ed.change(p, it) },
                    textStyle = baseStyle,
                    visualTransformation = vt,
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.weight(1f).focusRequester(req)
                        .onFocusChanged { if (it.isFocused) { ed.focused = p; ed.tick++ } }
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Backspace && p.value.selection == TextRange(0)) ed.mergeUp(p) else false
                        },
                )
            } else {
                val text = remember(p.value.text, p.attrs, zoom) { annotated(p.text, p.attrs, zoom, field = false, objColor = Color.Gray) }
                if (text.isEmpty() && images.isNotEmpty()) Spacer(Modifier.height(0.dp))
                else Text(if (text.isEmpty()) AnnotatedString(" ") else text, style = baseStyle, modifier = Modifier.weight(1f))
            }
        }
    }
}
