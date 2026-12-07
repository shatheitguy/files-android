package com.files.shatheitguy.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.DAlign
import com.files.shatheitguy.data.DBlock
import com.files.shatheitguy.data.DContainer
import com.files.shatheitguy.data.DGroup
import com.files.shatheitguy.data.DImage
import com.files.shatheitguy.data.DObj
import com.files.shatheitguy.data.DPara
import com.files.shatheitguy.data.DTable
import com.files.shatheitguy.data.DocxDoc
import com.files.shatheitguy.data.OPkg
import com.files.shatheitguy.data.OfficeFiles
import com.files.shatheitguy.data.OfficeImages
import com.files.shatheitguy.data.Pkg
import com.files.shatheitguy.data.ROv
import com.files.shatheitguy.data.RProps
import com.files.shatheitguy.data.RunStyle
import com.files.shatheitguy.data.Wd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/** Points to sp on screen: a bit larger than print so pages read comfortably on a phone. */
private const val PtToSp = 1.3f

private fun spanOf(st: RunStyle, zoom: Float): SpanStyle {
    val b = st.eff
    val deco = when {
        b.underline && b.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        b.underline -> TextDecoration.Underline
        b.strike -> TextDecoration.LineThrough
        else -> null
    }
    val small = b.sup || b.sub
    return SpanStyle(
        color = b.color?.let { Color(it) } ?: Color.Black,
        fontSize = (b.sizePt * PtToSp * zoom * (if (small) 0.65f else 1f)).sp,
        fontWeight = if (b.bold) FontWeight.Bold else if (OfficeFonts.heavy(b.font)) FontWeight.Black else null,
        fontStyle = if (b.italic) FontStyle.Italic else null,
        fontFamily = OfficeFonts.family(b.font),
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

/** One step of undo: the document XML and every other changed part. */
private class WordSnap(val bytes: ByteArray, val extra: Map<String, ByteArray?>, val para: Int, val sel: TextRange)

private class DocEditor(first: DocxDoc, val pkg: Pkg, val msg: (String) -> Unit) {
    var doc by mutableStateOf(first)
    var editing by mutableStateOf(false)
    var dirty by mutableStateOf(false)
    var focused by mutableStateOf<DPara?>(null)
    var focusTarget by mutableStateOf<DPara?>(null)
    /** Bumped on every edit so the toolbar shows the current formatting. */
    var tick by mutableIntStateOf(0)
    val history = UndoStack<WordSnap>(60, 96L shl 20) { it.bytes.size.toLong() + 256 }
    private var lastKind = ""
    private var lastAt = 0L
    private var lastPara: DPara? = null

    private fun snap(): WordSnap {
        val bytes = doc.save()
        val f = focused
        val idx = if (f == null) -1 else doc.allParas().indexOf(f)
        return WordSnap(bytes, pkg.overlaySnapshot(), idx, f?.value?.selection ?: TextRange.Zero)
    }

    /** Remembers the state before a change; typing in one paragraph is grouped into one step. */
    fun checkpoint(kind: String = "cmd", p: DPara? = null) {
        val now = System.currentTimeMillis()
        if (kind == "type" && lastKind == "type" && lastPara === p && now - lastAt < 2500) { lastAt = now; return }
        runCatching { history.push(snap()) }
        lastKind = kind; lastAt = now; lastPara = p
    }

    private fun restore(s: WordSnap) {
        pkg.overlayRestore(s.extra)
        val d = DocxDoc.load(pkg, s.bytes)
        doc = d
        val p = d.allParas().getOrNull(s.para)
        focused = p
        if (p != null) {
            val n = p.text.length
            p.value = p.value.copy(selection = TextRange(s.sel.start.coerceIn(0, n), s.sel.end.coerceIn(0, n)))
            focusTarget = p
        }
        dirty = true
        lastKind = ""
        tick++
    }

    fun undo() = runCatching { val cur = snap(); history.undo(cur)?.let { restore(it) } }.onFailure { msg("Couldn't undo.") }
    fun redo() = runCatching { val cur = snap(); history.redo(cur)?.let { restore(it) } }.onFailure { msg("Couldn't redo.") }

    /** Runs an edit as one undo step; anything that goes wrong is reported, never thrown. */
    fun cmd(block: () -> Unit) {
        checkpoint()
        runCatching(block).onFailure { msg("That change couldn't be made.") }
        dirty = true
        tick++
    }

    fun change(p: DPara, v: TextFieldValue) {
        val before = p.text
        if (v.text != before) checkpoint("type", p)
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
        checkpoint()
        val at = prev.text.length
        prev.set(prev.text + p.text, prev.attrs + p.attrs, TextRange(at))
        prev.dirty = true
        doc.remove(p)
        doc.relabel()
        focusTarget = prev
        dirty = true
        return true
    }

    fun target(): DPara? = focused ?: doc.allParas().lastOrNull()

    fun addAfter() {
        val p = target() ?: return
        val c = doc.containerOf(p) ?: return
        cmd {
            val np = doc.newParaLike(p)
            c.blocks.add(c.blocks.indexOf(p) + 1, np)
            doc.relabel()
            focusTarget = np
        }
    }

    fun deleteFocused() {
        val p = focused ?: return
        val c = doc.containerOf(p) ?: return
        cmd {
            val i = c.blocks.indexOf(p)
            doc.remove(p)
            doc.relabel()
            focusTarget = (c.blocks.getOrNull(i - 1) ?: c.blocks.getOrNull(i)) as? DPara
            focused = null
        }
    }

    private fun range(p: DPara): IntRange {
        val s = p.value.selection
        return if (s.collapsed) 0 until p.text.length else s.min until s.max
    }

    private fun styles(p: DPara): List<RunStyle> = range(p).mapNotNull { p.attrs.getOrNull(it) as? RunStyle }.ifEmpty { listOf(p.defaultStyle) }

    /** Formatting at the selection (the first character's). */
    fun current(): RProps? {
        @Suppress("UNUSED_EXPRESSION") tick
        val p = focused ?: return null
        return styles(p).first().eff
    }

    fun all(test: (RProps) -> Boolean): Boolean {
        @Suppress("UNUSED_EXPRESSION") tick
        val p = focused ?: return false
        return styles(p).all { test(it.eff) }
    }

    /** Character formatting for the selection, or the whole paragraph when nothing is selected. */
    fun fmt(f: (RunStyle) -> ROv) {
        val p = focused ?: return
        cmd { p.mapStyles(range(p)) { st -> st.copy(ov = st.ov.plus(f(st))) } }
    }

    fun clearFormatting() {
        val p = focused ?: return
        cmd { p.mapStyles(range(p)) { RunStyle(null, p.base) } }
    }

    fun para(block: (DPara) -> Unit) {
        val p = focused ?: return
        cmd { block(p) }
    }

    // ---- Find & replace ----

    /** Selects the next match after the cursor; returns the top-level block index to scroll to. */
    fun findNext(q: String): Int? {
        if (q.isEmpty()) return null
        val paras = doc.allParas()
        if (paras.isEmpty()) return null
        val f = focused
        val pi = f?.let { paras.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val from = f?.value?.selection?.max ?: 0
        for (step in 0..paras.size) {
            val p = paras[(pi + step) % paras.size]
            val at = p.text.indexOf(q, if (step == 0) from else 0, ignoreCase = true)
            if (at >= 0) {
                p.value = p.value.copy(selection = TextRange(at, at + q.length))
                focused = p
                focusTarget = p
                tick++
                return doc.topBlockOf(p)?.let { doc.body.blocks.indexOf(it) }
            }
        }
        return null
    }

    fun replaceCurrent(q: String, r: String): Boolean {
        val p = focused ?: return false
        val s = p.value.selection
        if (s.collapsed || !p.text.substring(s.min, s.max).equals(q, ignoreCase = true)) return false
        cmd { p.replaceRange(s.min, s.max, r) }
        return true
    }

    fun replaceAll(q: String, r: String): Int {
        if (q.isEmpty()) return 0
        var n = 0
        val hits = doc.allParas().filter { it.text.contains(q, ignoreCase = true) }
        if (hits.isEmpty()) return 0
        cmd {
            for (p in hits) {
                var at = p.text.lastIndexOf(q, ignoreCase = true)
                while (at >= 0) {
                    p.replaceRange(at, at + q.length, r)
                    n++
                    at = if (at == 0) -1 else p.text.lastIndexOf(q, at - 1, ignoreCase = true)
                }
            }
        }
        return n
    }
}

private enum class WPanel { Style, Font, Size, Color, Highlight, Spacing, Table, Find }

@Composable
fun DocxView(doc0: DocxDoc, pkg: Pkg, host: OfficeHost) {
    val c = LocalIos.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val ed = remember(doc0) { DocEditor(doc0, pkg) { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
    val doc = ed.doc
    var zoom by remember { mutableFloatStateOf(1f) }
    var ask by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<WPanel?>(null) }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val p = ed.target() ?: return@rememberLauncherForActivityResult
        val pos = if (p === ed.focused) p.value.selection.max else p.text.length
        scope.launch {
            val img = withContext(Dispatchers.IO) { OfficeImages.read(ctx, uri) }
            if (img == null) { Toast.makeText(ctx, "That picture couldn't be read.", Toast.LENGTH_SHORT).show(); return@launch }
            ed.cmd { ed.doc.insertImage(p, pos, img); ed.focusTarget = p }
        }
    }

    fun finish(save: Boolean) {
        focus.clearFocus()
        panel = null
        if (save && ed.dirty) host.save({
            val d = ed.doc
            val main = d.save()
            OPkg.verify(pkg, mapOf(d.part to main))
            pkg.edits() + (d.part to OfficeFiles.bytesWriter(main))
        }) { ed.editing = false }
        else if (!save && ed.dirty) { ed.editing = false; host.reload() }
        else ed.editing = false
    }

    BackHandler(enabled = ed.editing) { if (panel != null) panel = null else if (ed.dirty) ask = true else finish(false) }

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
                contentPadding = PaddingValues(top = topPad, bottom = if (ed.editing) 200.dp else 140.dp),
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
            ScreenTopBar(host.title, true, background = viewerBackground(), onBack = null, leading = {
                GlassPill("Cancel") { if (ed.dirty) ask = true else finish(false) }
            }) {
                GlassPill("Done", color = c.accent, enabled = !host.saving) { finish(true) }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                when (panel) {
                    null -> {}
                    WPanel.Find -> FindPanel(ed, onClose = { panel = null }) { idx -> scope.launch { runCatching { list.animateScrollToItem(idx + 1) } } }
                    else -> WordPanel(panel!!, ed, onClose = { panel = null }) { panel = null }
                }
                WordRibbon(ed, onPanel = { panel = if (panel == it) null else it }, onPicture = {
                    runCatching { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                })
            }
        } else {
            ScreenTopBar(host.title, true, background = viewerBackground(), onBack = host.onClose) {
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

private val styleChoices = listOf("Normal" to "Normal", "Title" to "Title", "heading 1" to "Heading 1", "heading 2" to "Heading 2", "heading 3" to "Heading 3")

private fun styleLabel(n: String): String = styleChoices.firstOrNull { it.first.equals(n, true) }?.second ?: n.replaceFirstChar { it.uppercase() }

@Composable
private fun WordRibbon(ed: DocEditor, onPanel: (WPanel) -> Unit, onPicture: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") ed.tick
    val p = ed.focused
    val has = p != null
    val cur = ed.current()
    RibbonBar {
        RGlyph(G.Undo, enabled = ed.history.canUndo) { ed.undo() }
        RGlyph(G.Redo, enabled = ed.history.canRedo) { ed.redo() }
        RSep()
        RDrop(p?.let { styleLabel(ed.doc.styleName(it)) } ?: "Style", width = 104.dp, enabled = has) { onPanel(WPanel.Style) }
        RDrop(cur?.font ?: "Font", width = 124.dp, enabled = has, family = OfficeFonts.family(cur?.font)) { onPanel(WPanel.Font) }
        RLetter("−", enabled = has) { ed.fmt { st -> ROv(sz = OfficeFonts.step(st.eff.sizePt, false)) } }
        RDrop(cur?.let { OfficeFonts.fmt(it.sizePt) } ?: "11", width = 58.dp, enabled = has) { onPanel(WPanel.Size) }
        RLetter("+", enabled = has) { ed.fmt { st -> ROv(sz = OfficeFonts.step(st.eff.sizePt, true)) } }
        RSep()
        val b = ed.all { it.bold }; val i = ed.all { it.italic }; val u = ed.all { it.underline }; val s = ed.all { it.strike }
        val sup = ed.all { it.sup }; val sub = ed.all { it.sub }
        RLetter("B", b, has, FontWeight.Bold) { ed.fmt { ROv(b = !b) } }
        RLetter("I", i, has, style = FontStyle.Italic, family = FontFamily.Serif) { ed.fmt { ROv(i = !i) } }
        RLetter("U", u, has, deco = TextDecoration.Underline) { ed.fmt { ROv(u = !u) } }
        RLetter("S", s, has, deco = TextDecoration.LineThrough) { ed.fmt { ROv(strike = !s) } }
        RLetter("x²", sup, has) { ed.fmt { ROv(vert = if (sup) "baseline" else "superscript") } }
        RLetter("x₂", sub, has) { ed.fmt { ROv(vert = if (sub) "baseline" else "subscript") } }
        RColor("A", cur?.color?.let { Color(it) } ?: Color.Black, has) { onPanel(WPanel.Color) }
        RColor("ab", cur?.highlight?.let { Color(it) }, has) { onPanel(WPanel.Highlight) }
        RGlyph(G.Clear, enabled = has) { ed.clearFormatting() }
        RSep()
        val al = p?.align
        RGlyph(G.AlignL, al == DAlign.Start, has) { ed.para { ed.doc.setAlign(it, DAlign.Start) } }
        RGlyph(G.AlignC, al == DAlign.Center, has) { ed.para { ed.doc.setAlign(it, DAlign.Center) } }
        RGlyph(G.AlignR, al == DAlign.End, has) { ed.para { ed.doc.setAlign(it, DAlign.End) } }
        RGlyph(G.AlignJ, al == DAlign.Justify, has) { ed.para { ed.doc.setAlign(it, DAlign.Justify) } }
        RSep()
        val lk = p?.let { ed.doc.listKind(it) }
        RGlyph(G.Bullets, lk == "bullet", has) { ed.para { ed.doc.setList(it, if (lk == "bullet") null else "bullet") } }
        RGlyph(G.Numbers, lk == "decimal", has) { ed.para { ed.doc.setList(it, if (lk == "decimal") null else "decimal") } }
        RGlyph(G.IndentLess, enabled = has && (p!!.indentTw > 0 || p.ilvl > 0)) { ed.para { ed.doc.indent(it, false) } }
        RGlyph(G.IndentMore, enabled = has) { ed.para { ed.doc.indent(it, true) } }
        RGlyph(G.LineSpacing, enabled = has) { onPanel(WPanel.Spacing) }
        RSep()
        RGlyph(G.Picture) { onPicture() }
        RGlyph(G.Table) { onPanel(WPanel.Table) }
        RGlyph(G.PageBreak) {
            val t = ed.target() ?: return@RGlyph
            ed.cmd { ed.doc.insertPageBreak(t)?.let { ed.focusTarget = it } }
        }
        RGlyph(G.Find) { onPanel(WPanel.Find) }
        RSep()
        RGlyph(G.Paragraph) { ed.addAfter() }
        RGlyph(G.Trash, enabled = has) { ed.deleteFocused() }
    }
}

@Composable
private fun WordPanel(kind: WPanel, ed: DocEditor, onClose: () -> Unit, done: () -> Unit) {
    val c = LocalIos.current
    val cur = ed.current()
    val p = ed.focused
    when (kind) {
        WPanel.Style -> RibbonPanel("Paragraph Style", onClose) {
            for ((key, label) in styleChoices) {
                val on = p != null && ed.doc.styleName(p).equals(key, true)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap { ed.para { ed.doc.setStyle(it, key) }; done() }.padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (sz, w, col) = when (key) {
                        "Title" -> Triple(24, FontWeight.Normal, c.label)
                        "heading 1" -> Triple(20, FontWeight.SemiBold, Color(0xFF2F5496))
                        "heading 2" -> Triple(17, FontWeight.SemiBold, Color(0xFF2F5496))
                        "heading 3" -> Triple(15, FontWeight.SemiBold, Color(0xFF1F3763))
                        else -> Triple(15, FontWeight.Normal, c.label)
                    }
                    Text(label, color = if (c.dark && col != c.label) Color(0xFF8FB0EA) else col, fontSize = sz.sp, fontWeight = w, modifier = Modifier.weight(1f))
                    if (on) Text("✓", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        WPanel.Font -> RibbonPanel("Font", onClose) { FontList(cur?.font) { f -> ed.fmt { ROv(font = f) }; done() } }
        WPanel.Size -> RibbonPanel("Font Size", onClose) { SizeGrid(cur?.sizePt) { s -> ed.fmt { ROv(sz = s) } } }
        WPanel.Color -> RibbonPanel("Font Colour", onClose) {
            ColorGrid(cur?.color, "Automatic") { col -> ed.fmt { ROv(color = col?.let { OfficeColors.hex(it) } ?: "auto") }; done() }
        }
        WPanel.Highlight -> RibbonPanel("Highlight", onClose) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(8.dp)).background(c.fill)
                    .tap { ed.fmt { ROv(hl = "none") }; done() }.padding(horizontal = 10.dp, vertical = 9.dp),
            ) { Text("No Highlight", color = c.label, fontSize = 15.sp) }
            for (row in Wd.highlights.chunked(8)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((name, col) in row) Swatch(col, cur?.highlight == col, 32.dp) { ed.fmt { ROv(hl = name) }; done() }
                }
            }
        }
        WPanel.Spacing -> RibbonPanel("Line & Paragraph Spacing", onClose) {
            Text("Line spacing", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((v, l) in listOf(240 to "1.0", 276 to "1.15", 360 to "1.5", 480 to "2.0", 720 to "3.0")) {
                    Box(Modifier.weight(1f)) { Chip(l, p?.lineAuto == v, fill = true) { ed.para { ed.doc.setLineSpacing(it, v) } } }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Space before", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (pt in listOf(0, 6, 12, 18, 24)) Box(Modifier.weight(1f)) { Chip("$pt pt", p?.spaceBeforeTw == pt * 20, fill = true) { ed.para { ed.doc.setSpaceBefore(it, pt * 20) } } }
            }
            Spacer(Modifier.height(10.dp))
            Text("Space after", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (pt in listOf(0, 6, 8, 12, 24)) Box(Modifier.weight(1f)) { Chip("$pt pt", p?.spaceAfterTw == pt * 20, fill = true) { ed.para { ed.doc.setSpaceAfter(it, pt * 20) } } }
            }
        }
        WPanel.Table -> RibbonPanel("Insert Table", onClose, maxHeight = 360.dp) {
            TableSizePicker { r, col ->
                val t = ed.target()
                if (t != null) ed.cmd { ed.doc.insertTable(t, r, col)?.let { ed.focusTarget = it } }
                done()
            }
        }
        WPanel.Find -> {}
    }
}

@Composable
private fun FindPanel(ed: DocEditor, onClose: () -> Unit, scrollTo: (Int) -> Unit) {
    val c = LocalIos.current
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var r by remember { mutableStateOf("") }
    fun next() { val i = ed.findNext(q); if (i == null) Toast.makeText(ctx, "No matches.", Toast.LENGTH_SHORT).show() else scrollTo(i) }
    RibbonPanel("Find & Replace", onClose) {
        FieldRow("Find", q) { q = it }
        Spacer(Modifier.height(6.dp))
        FieldRow("Replace with", r) { r = it }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f)) { Chip("Find Next", false, fill = true) { next() } }
            Box(Modifier.weight(1f)) { Chip("Replace", false, fill = true) { if (ed.replaceCurrent(q, r)) next() else next() } }
            Box(Modifier.weight(1f)) {
                Chip("Replace All", false, fill = true) {
                    val n = ed.replaceAll(q, r)
                    Toast.makeText(ctx, if (n == 1) "Replaced 1 match." else "Replaced $n matches.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        @Suppress("UNUSED_EXPRESSION") c
    }
}

@Composable
fun FieldRow(label: String, value: String, onChange: (String) -> Unit) {
    val c = LocalIos.current
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(c.fill).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = c.secondary, fontSize = 14.sp, modifier = Modifier.width(96.dp))
        BasicTextField(
            value, onChange, singleLine = true,
            textStyle = TextStyle(color = c.label, fontSize = 16.sp), cursorBrush = SolidColor(c.accent),
            modifier = Modifier.weight(1f),
        )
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
    val line = if (t.borders || ed.editing) Color(0xFFBDBDC2) else Color(0x22BDBDC2)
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
private fun PageBreakLine() {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(1.dp)) {
            drawLine(Color(0xFF9A9AA0), Offset(0f, 0f), Offset(size.width, 0f), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
        }
        Text("Page Break", color = Color(0xFF8E8E93), fontSize = 11.sp, modifier = Modifier.background(Color.White).padding(horizontal = 8.dp))
    }
}

@Composable
private fun ParaView(p: DPara, ed: DocEditor, pkg: Pkg, zoom: Float, maxW: androidx.compose.ui.unit.Dp) {
    val c = LocalIos.current
    val align = when (p.align) { DAlign.Center -> TextAlign.Center; DAlign.End -> TextAlign.End; DAlign.Justify -> TextAlign.Justify; else -> TextAlign.Start }
    val base = p.defaultStyle.eff
    val size = base.sizePt * PtToSp * zoom
    val baseStyle = TextStyle(
        color = Color.Black,
        fontSize = size.sp,
        fontWeight = if (base.bold) FontWeight.Bold else null,
        fontFamily = OfficeFonts.family(base.font),
        textAlign = align,
        lineHeight = if (p.lineAuto > 0) (size * 1.2f * (p.lineAuto / 240f).coerceIn(0.8f, 3f)).sp else androidx.compose.ui.unit.TextUnit.Unspecified,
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
        if (p.pageBreak) PageBreakLine()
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
                val focusedHere = ed.focused === p
                BasicTextField(
                    value = p.value,
                    onValueChange = { ed.change(p, it) },
                    textStyle = baseStyle,
                    visualTransformation = vt,
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.weight(1f).focusRequester(req)
                        .then(if (focusedHere) Modifier.background(c.accent.copy(alpha = 0.04f)) else Modifier)
                        .onFocusChanged { if (it.isFocused) { ed.focused = p; ed.tick++ } }
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Backspace && p.value.selection == TextRange(0)) ed.mergeUp(p) else false
                        },
                )
            } else {
                val text = remember(p.value.text, p.attrs, zoom) { annotated(p.text, p.attrs, zoom, field = false, objColor = Color.Gray) }
                if (text.isEmpty() && (images.isNotEmpty() || p.pageBreak)) Spacer(Modifier.height(0.dp))
                else Text(if (text.isEmpty()) AnnotatedString(" ") else text, style = baseStyle, modifier = Modifier.weight(1f))
            }
        }
    }
}
