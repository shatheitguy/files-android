package com.files.shatheitguy.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.PdfActivity
import com.files.shatheitguy.data.Box as PBox
import com.files.shatheitguy.data.FieldKind
import com.files.shatheitguy.data.FieldWidget
import com.files.shatheitguy.data.FormField
import com.files.shatheitguy.data.PageRef
import com.files.shatheitguy.data.PageText
import com.files.shatheitguy.data.PdfIds
import com.files.shatheitguy.data.PdfItem
import com.files.shatheitguy.data.PdfLockedException
import com.files.shatheitguy.data.PdfPlan
import com.files.shatheitguy.data.PdfSave
import com.files.shatheitguy.data.PdfSession
import com.files.shatheitguy.data.Pt
import com.files.shatheitguy.data.Signatures
import com.files.shatheitguy.data.Stamp
import com.files.shatheitguy.data.TextLayout
import com.files.shatheitguy.data.TextLine
import com.files.shatheitguy.data.pdfBoxThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** PdfRenderer isn't thread-safe, so every page render goes through one thread. */
@OptIn(ExperimentalCoroutinesApi::class)
internal val pdfThread = Dispatchers.IO.limitedParallelism(1)

internal class PdfDoc(private val pfd: ParcelFileDescriptor, private val r: PdfRenderer) {
    /** Page sizes in points, as shown (rotation already applied). */
    val sizes: List<Pair<Float, Float>> = (0 until r.pageCount).map { i -> r.openPage(i).use { it.width.toFloat() to it.height.toFloat() } }
    val count get() = sizes.size
    private var closed = false
    val cache = object : LruCache<Int, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }

    suspend fun render(i: Int, widthPx: Int): Bitmap? = withContext(pdfThread) {
        if (closed) return@withContext null
        runCatching {
            r.openPage(i).use { p ->
                val w = widthPx.coerceAtLeast(1)
                val h = (w.toFloat() * p.height / p.width).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }.getOrNull()
    }

    /** Must run on [pdfThread]. */
    fun closeNow() {
        if (closed) return
        closed = true
        runCatching { r.close() }
        runCatching { pfd.close() }
    }

    fun close() { CoroutineScope(pdfThread).launch { closeNow() } }

    companion object {
        fun open(ctx: Context, uri: Uri, path: String?): PdfDoc {
            val pfd = if (path != null) ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
            else ctx.contentResolver.openFileDescriptor(uri, "r") ?: error("Couldn't open this PDF.")
            return try {
                PdfDoc(pfd, PdfRenderer(pfd))
            } catch (e: SecurityException) {
                pfd.close(); throw e
            } catch (e: Exception) {
                // Some apps hand over a stream that can't seek; read it into a local copy.
                pfd.close()
                if (path != null) throw e
                val f = File(ctx.cacheDir, "pdf-view.pdf")
                ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                val p2 = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                PdfDoc(p2, PdfRenderer(p2))
            }
        }
    }
}

fun pdfDisplayName(ctx: Context, uri: Uri, path: String?): String {
    if (path != null) return File(path).name
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Document.pdf"
}

private enum class PdfSheet { None, Signatures, Pad, Stamps, Fields }

private sealed class PdfDialog {
    class NewNote(val page: Int, val at: Pt) : PdfDialog()
    class NewText(val page: Int, val at: Pt, val annot: Boolean) : PdfDialog()
    class EditItem(val item: PdfItem) : PdfDialog()
    class EditLine(val page: Int, val line: TextLine) : PdfDialog()
    class Field(val field: FormField) : PdfDialog()
    class Show(val text: String) : PdfDialog()
    object Leave : PdfDialog()
}

@Composable
fun PdfViewer(startUri: Uri, startPath: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalIos.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var uri by remember { mutableStateOf(startUri) }
    var path by remember { mutableStateOf(startPath) }
    val title = remember(uri, path) { pdfDisplayName(ctx, uri, path) }
    var gen by remember { mutableIntStateOf(0) }
    var doc by remember { mutableStateOf<PdfDoc?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(gen, uri, path) {
        val r = withContext(Dispatchers.IO) { runCatching { PdfDoc.open(ctx, uri, path) } }
        r.onSuccess { doc = it; error = null }.onFailure {
            error = if (it is SecurityException) "This PDF is protected with a password." else "Couldn't open this PDF."
        }
    }
    val current = doc
    DisposableEffect(current) { onDispose { current?.close() } }

    val ui = remember { PdfEditorUi() }
    // PdfBox working copy: annotations, form fields and text positions. Opened in the background.
    var session by remember { mutableStateOf<PdfSession?>(null) }
    var sessionError by remember { mutableStateOf<Throwable?>(null) }
    var sessionLoading by remember { mutableStateOf(true) }
    var wantEdit by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            val s = session
            if (s != null) CoroutineScope(pdfBoxThread).launch { s.discard() }
        }
    }

    var bars by remember { mutableStateOf(true) }
    // Pages: one page at a time with swipe and thumbnails (good for slide decks). Scroll: all pages in a column.
    val viewPrefs = remember { ctx.getSharedPreferences("office", android.content.Context.MODE_PRIVATE) }
    var pagesMode by remember { mutableStateOf(viewPrefs.getBoolean("pdfPages", false)) }
    val pager = androidx.compose.foundation.pager.rememberPagerState { doc?.count ?: 0 }
    var sheet by remember { mutableStateOf(PdfSheet.None) }
    var dialog by remember { mutableStateOf<PdfDialog?>(null) }
    var busy by remember { mutableStateOf(false) }
    var organizing by remember { mutableStateOf(false) }

    val list = rememberLazyListState()
    var scale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var viewW by remember { mutableFloatStateOf(1f) }
    var viewH by remember { mutableFloatStateOf(1f) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    fun openElsewhere() {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(if (path != null) LocalShareUri.of(ctx, path!!) else uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(i, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, PdfActivity::class.java)))
        runCatching { ctx.startActivity(chooser) }
    }

    fun share() {
        val u = if (path != null) LocalShareUri.of(ctx, path!!) else uri
        val i = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, u)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(Intent.createChooser(i, null)) }
    }

    fun enterEdit() {
        val s = session
        when {
            s != null -> {
                ui.reset()
                ui.editing = true
                bars = true
                if (s.xfa) toast("This form uses XFA, so its fields can't be filled here.")
                else if (s.signed) toast("Saving changes will invalidate this PDF's digital signature.")
            }
            sessionLoading -> { wantEdit = true; busy = true }
            sessionError is PdfLockedException -> toast("This PDF is protected with a password, so it can't be edited.")
            else -> toast("This PDF can't be edited.")
        }
    }

    LaunchedEffect(Unit) {
        val r = withContext(pdfBoxThread) { runCatching { PdfSession.open(ctx, startUri, startPath) } }
        sessionLoading = false
        r.onSuccess { s ->
            session = s
            ui.model.load(s.annotations, s.fields)
        }.onFailure { sessionError = it }
        if (wantEdit) { wantEdit = false; busy = false; enterEdit() }
    }

    fun exitEdit() {
        ui.model.discard()
        ui.reset()
        ui.editing = false
        sheet = PdfSheet.None
    }

    /** Saves edits (and a new page order, if given), then reopens the saved file. */
    fun save(asCopy: Boolean, pages: List<PageRef>? = null, merged: List<File> = emptyList(), after: () -> Unit = {}) {
        val s = session ?: return
        if (busy) return
        val d = doc
        busy = true
        ui.selected = null
        val plan = PdfPlan(ui.model.items, ui.model.baseline, ui.model.fields, pages, merged)
        scope.launch {
            if (d != null) withContext(pdfThread) { d.closeNow() }
            val r = withContext(pdfBoxThread) { runCatching { PdfSave.save(ctx, uri, path, title, s.work, plan, asCopy) } }
            r.onSuccess { res ->
                val ns = withContext(pdfBoxThread) {
                    s.discard()
                    runCatching { PdfSession.from(ctx, res.work) }.getOrElse { res.work.delete(); null }
                }
                session = ns
                ui.texts.clear()
                ui.model.load(ns?.annotations ?: emptyList(), ns?.fields ?: emptyList())
                if (res.newPath != null) {
                    path = res.newPath
                    uri = Uri.fromFile(File(res.newPath))
                    toast(if (asCopy) "Saved a copy as “${File(res.newPath).name}”" else "Saved a copy to Downloads")
                } else toast("Saved")
                if (ns == null) { ui.reset(); ui.editing = false }
                after()
            }.onFailure {
                toast("Couldn't save this PDF. The original wasn't changed.")
            }
            busy = false
            doc = null
            gen++
        }
    }

    fun extract(refs: List<PageRef>, merged: List<File>) {
        val s = session ?: return
        busy = true
        scope.launch {
            val r = withContext(pdfBoxThread) { runCatching { PdfSave.extract(ctx, path, title, s.work, refs, merged) } }
            busy = false
            r.onSuccess { p -> toast("Saved “${File(p).name}” in ${File(p).parentFile?.name ?: "Downloads"}") }
                .onFailure { toast("Couldn't extract these pages.") }
        }
    }

    fun leaveEdit() {
        if (busy) return
        if (ui.model.dirty) dialog = PdfDialog.Leave else exitEdit()
    }

    /** The page and point in the middle of the screen, where new signatures, images and text land. */
    fun centerOfView(): Pair<Int, Pt>? {
        val d = doc ?: return null
        val mid = viewH / 2
        val info = list.layoutInfo.visibleItemsInfo
        val it = info.firstOrNull { mid >= it.offset && mid <= it.offset + it.size } ?: info.firstOrNull() ?: return null
        val (pw, ph) = d.sizes[it.index]
        val fy = ((mid - it.offset) / it.size).coerceIn(0.1f, 0.9f)
        val fx = ((panX + viewW / 2) / (viewW * scale)).coerceIn(0.1f, 0.9f)
        return it.index to Pt(fx * pw, fy * ph)
    }

    fun placePicture(bmp: Bitmap, frac: Float) {
        val d = doc ?: return
        val (pi, at) = centerOfView() ?: return
        val (pw, ph) = d.sizes[pi]
        val w = min(frac, 0.9f) * pw
        val h = w * bmp.height / bmp.width.coerceAtLeast(1)
        val l = (at.x - w / 2).coerceIn(0f, max(0f, pw - w))
        val t = (at.y - h / 2).coerceIn(0f, max(0f, ph - h))
        val item = PdfItem.Picture(PdfIds.next(), pi, PBox(l, t, l + w, t + h), bmp)
        ui.model.add(item)
        ui.tool = Tool.Select
        ui.selected = item.id
    }

    fun placeText(text: String) {
        val (pi, at) = centerOfView() ?: return
        val st = ui.style
        val item = PdfItem.TextBox(PdfIds.next(), pi, PBox(at.x, at.y, at.x, at.y), text, st.size, st.color(Tool.AddText), st.font, st.bold, annot = false)
            .withText(text)
        val moved = item.moved(-item.box.w / 2, -item.box.h / 2)
        ui.model.add(moved)
        ui.tool = Tool.Select
        ui.selected = moved.id
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked: Uri? ->
        if (picked == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, picked)) { dec, info, _ ->
                        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val k = min(1f, 2000f / max(info.size.width, info.size.height).coerceAtLeast(1))
                        if (k < 1f) dec.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
                    }
                }.getOrNull()
            }
            busy = false
            if (bmp != null) placePicture(bmp, 0.5f) else toast("Couldn't open that image.")
        }
    }

    ui.onTapLine = { page, line ->
        when {
            line != null -> dialog = PdfDialog.EditLine(page, line)
            ui.texts[page] == null -> toast("Reading the text on this page…")
            else -> toast("No editable text here. Scanned pages are images, not text.")
        }
    }
    ui.onEditItem = { item ->
        if (item is PdfItem.TextBox || item is PdfItem.Note || item is PdfItem.Markup || item is PdfItem.TextEdit) dialog = PdfDialog.EditItem(item)
    }
    ui.onNewNote = { page, at -> dialog = PdfDialog.NewNote(page, at) }
    ui.onNewText = { page, at, annot -> dialog = PdfDialog.NewText(page, at, annot) }
    ui.onShowNote = { text -> dialog = PdfDialog.Show(text) }
    ui.onField = { f, w ->
        if (!f.readOnly) {
            val v = ui.model.valueOf(f)
            when (f.kind) {
                FieldKind.Check -> ui.model.setField(f.name, if (v.isNotEmpty() && v != "Off") "Off" else (w.on ?: "Yes"))
                FieldKind.Radio -> if (w.on != null) ui.model.setField(f.name, if (v == w.on) "Off" else w.on) else dialog = PdfDialog.Field(f)
                else -> dialog = PdfDialog.Field(f)
            }
        }
    }

    // Rebuilt each time so the lambdas see the current file name and session.
    val actions =
        EditActions(
            signature = { sheet = if (Signatures.list(ctx).isEmpty()) PdfSheet.Pad else PdfSheet.Signatures },
            stamp = { sheet = PdfSheet.Stamps },
            image = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            date = { placeText(SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date())) },
            fields = { sheet = PdfSheet.Fields },
            pages = { if (doc != null) { ui.selected = null; organizing = true } },
            saveCopy = { save(true) },
            hasForm = { ui.model.formFields.isNotEmpty() },
        )

    // Back steps out one level at a time: dialog, sheet, Pages, selection, tool, tool group, edit mode, then the PDF.
    androidx.activity.compose.BackHandler(enabled = dialog != null || sheet != PdfSheet.None || organizing || ui.editing) {
        when {
            dialog != null -> dialog = null
            sheet != PdfSheet.None -> sheet = PdfSheet.None
            organizing -> organizing = false
            busy -> {}
            ui.textSel != null -> ui.textSel = null
            ui.selected != null -> ui.selected = null
            ui.cat != null && ui.tool != Tool.Select && ui.tool != Tool.EditText && ui.tool != Tool.Fill -> ui.tool = Tool.Select
            ui.cat != null -> ui.reset()
            else -> leaveEdit()
        }
    }

    Box(Modifier.fillMaxSize().background(if (c.dark) Color(0xFF1C1C1E) else Color(0xFFE5E5EA))) {
        val d = doc
        if (d == null) {
            if (error != null) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error!!, color = c.secondary, fontSize = 17.sp)
                    Spacer(Modifier.height(16.dp))
                    GlassPill("Open in Another App", color = c.accent) { openElsewhere() }
                }
            } else CircularProgressIndicator(Modifier.align(Alignment.Center), color = c.secondary)
        } else {
            val statusTop = WindowInsets.statusBars.getTop(density)
            val topPad = with(density) { statusTop.toDp() } + if (d.count > 1 && !ui.editing) 112.dp else 72.dp
            if (pagesMode && !ui.editing && d.count > 1) {
                PdfPager(d, pager, topPad, ui, session) { bars = !bars }
            } else BoxWithConstraints(
                Modifier.fillMaxSize().clipToBounds()
                    .pointerInput(d) {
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
                                    val pan = ev.calculatePan()
                                    val old = scale
                                    val new = (old * z).coerceIn(1f, 5f)
                                    val f = new / old
                                    scale = new
                                    panX = ((panX + cen.x) * f - cen.x - pan.x).coerceIn(0f, viewW * (new - 1))
                                    val dy = (list.firstVisibleItemScrollOffset + cen.y) * (f - 1) - pan.y
                                    list.dispatchRawDelta(dy)
                                    ev.changes.forEach { it.consume() }
                                } else if (!pinched && scale > 1.01f && !(ui.editing && (ui.tool.draws || ui.dragging))) {
                                    val ch = pressed[0]
                                    vt.addPosition(ch.uptimeMillis, ch.position)
                                    if (!panning && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) panning = true
                                    if (panning) {
                                        val delta = ch.position - ch.previousPosition
                                        panX = (panX - delta.x).coerceIn(0f, viewW * (scale - 1))
                                        list.dispatchRawDelta(-delta.y)
                                        ch.consume()
                                    }
                                }
                            }
                            if (panning) {
                                val v = vt.calculateVelocity()
                                scope.launch {
                                    list.scroll {
                                        var last = 0f
                                        AnimationState(0f, -v.y).animateDecay(decay) { scrollBy(value - last); last = value }
                                    }
                                }
                                scope.launch {
                                    AnimationState(panX, -v.x).animateDecay(decay) {
                                        val max = viewW * (scale - 1)
                                        panX = value.coerceIn(0f, max)
                                        if (value < 0f || value > max) cancelAnimation()
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(d) {
                        detectTapGestures(
                            onTap = { if (!ui.editing) bars = !bars },
                            onDoubleTap = { pos ->
                                if (scale > 1.01f) { scale = 1f; panX = 0f }
                                else {
                                    val f = 2.5f
                                    scale = f
                                    panX = ((pos.x) * f - pos.x).coerceIn(0f, viewW * (f - 1))
                                    list.dispatchRawDelta((list.firstVisibleItemScrollOffset + pos.y) * (f - 1))
                                }
                            },
                        )
                    },
            ) {
                viewW = constraints.maxWidth.toFloat()
                viewH = constraints.maxHeight.toFloat()
                val baseW = min(constraints.maxWidth, 1600)
                val s = session
                LazyColumn(
                    state = list,
                    userScrollEnabled = !(ui.editing && ui.tool.draws),
                    modifier = Modifier.fillMaxSize().layout { m, cons ->
                        val cw = (cons.maxWidth * scale).roundToInt()
                        val p = m.measure(cons.copy(minWidth = cw, maxWidth = cw))
                        layout(cons.maxWidth, p.height) { p.place(-panX.roundToInt(), 0) }
                    },
                    contentPadding = PaddingValues(top = topPad, bottom = if (ui.editing) 220.dp else 120.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(d.count, key = { it }) { i ->
                        PdfPage(d, i, baseW, scale, ui, s)
                    }
                }
            }

            // Page number while scrolling.
            val page by remember(d) {
                derivedStateOf {
                    val info = list.layoutInfo
                    val mid = info.viewportEndOffset / 2
                    (info.visibleItemsInfo.firstOrNull { mid >= it.offset && mid <= it.offset + it.size }?.index ?: list.firstVisibleItemIndex) + 1
                }
            }
            var showPage by remember { mutableStateOf(false) }
            LaunchedEffect(list.isScrollInProgress) {
                if (list.isScrollInProgress) showPage = true else { delay(1200); showPage = false }
            }
            AnimatedVisibility(
                showPage && d.count > 1 && !ui.editing, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 20.dp),
            ) {
                val (bg, border, fg) = glass()
                Text(
                    "$page of ${d.count}", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.shadow(8.dp, CircleShape, clip = false).clip(CircleShape).background(bg)
                        .border(0.5.dp, border, CircleShape).padding(horizontal = 16.dp, vertical = 9.dp),
                )
            }
        }

        AnimatedVisibility(bars || ui.editing, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            if (ui.editing) {
                ScreenTopBar(title, false, background = viewerBackground(), onBack = null, leading = {
                    GlassCircle(PdfIcons.Close, enabled = !busy) { leaveEdit() }
                }) {
                    GlassCircle(PdfIcons.Undo, enabled = ui.model.canUndo && !busy) { ui.selected = null; ui.model.undo() }
                    GlassCircle(PdfIcons.Redo, enabled = ui.model.canRedo && !busy) { ui.selected = null; ui.model.redo() }
                    GlassPill("Save", color = c.accent, enabled = ui.model.dirty && !busy) { save(false) }
                }
            } else {
                ScreenTopBar(title, true, background = viewerBackground(), onBack = onClose) {
                    if (doc != null) GlassCircle(IosIcons.Pencil) { enterEdit() }
                    GlassCircle(IosIcons.Share) { share() }
                    GlassCircle(IosIcons.More) { openElsewhere() }
                }
            }
        }

        // Pages | Scroll switch under the top bar.
        val dd = doc
        if (dd != null && dd.count > 1 && !ui.editing) {
            AnimatedVisibility(bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                val statusDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                Box(Modifier.fillMaxWidth().padding(top = statusDp + 68.dp), contentAlignment = Alignment.TopCenter) {
                    Row(Modifier.clip(RoundedCornerShape(50)).background(if (c.dark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)).padding(3.dp)) {
                        listOf(true to "Pages", false to "Scroll").forEach { (pages, label) ->
                            val on = pagesMode == pages
                            Text(
                                label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) Color.White else c.label,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) systemAccent() else Color.Transparent)
                                    .tap {
                                        if (pagesMode != pages) {
                                            val at = if (pagesMode) pager.currentPage else list.firstVisibleItemIndex
                                            pagesMode = pages
                                            viewPrefs.edit().putBoolean("pdfPages", pages).apply()
                                            scope.launch { if (pages) pager.scrollToPage(at) else list.scrollToItem(at) }
                                        }
                                    }
                                    .padding(horizontal = 18.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        if (ui.editing && doc != null) {
            EditBars(ui, actions, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 14.dp))
        }

        val od = doc
        if (organizing && od != null) {
            PdfPagesScreen(
                od,
                onCancel = { organizing = false },
                onDone = { refs, files -> save(false, refs, files) { organizing = false } },
                onExtract = { refs, files -> extract(refs, files) },
            )
        }

        when (sheet) {
            PdfSheet.Signatures -> SignaturesSheet(
                onDismiss = { sheet = PdfSheet.None },
                onPick = { bmp -> sheet = PdfSheet.None; placePicture(bmp, 0.35f) },
                onNew = { sheet = PdfSheet.Pad },
            )
            PdfSheet.Pad -> SignaturePad(
                onCancel = { sheet = PdfSheet.None },
                onDone = { bmp ->
                    Signatures.add(ctx, bmp)
                    sheet = PdfSheet.None
                    placePicture(bmp, 0.35f)
                },
            )
            PdfSheet.Stamps -> StampsSheet(
                onDismiss = { sheet = PdfSheet.None },
                onPick = { bmp -> sheet = PdfSheet.None; placePicture(bmp, 0.32f) },
            )
            PdfSheet.Fields -> Sheet("Form Fields", onDismiss = { sheet = PdfSheet.None }) {
                FieldsList(ui) { f -> dialog = PdfDialog.Field(f) }
            }
            PdfSheet.None -> {}
        }

        when (val dg = dialog) {
            is PdfDialog.NewNote -> PdfTextDialog("Comment", "", "Add", onDismiss = { dialog = null }) { t ->
                dialog = null
                val n = PdfItem.Note(PdfIds.next(), dg.page, Pt(dg.at.x - 10f, dg.at.y - 10f), t, ui.style.color(Tool.Note))
                ui.model.add(n)
                ui.selected = n.id
            }
            is PdfDialog.NewText -> PdfTextDialog(if (dg.annot) "Text Box" else "Add Text", "", "Add", onDismiss = { dialog = null }) { t ->
                dialog = null
                val st = ui.style
                val tool = if (dg.annot) Tool.TextBox else Tool.AddText
                val top = dg.at.y - TextLayout.firstBaseline(st.size) + st.size * 0.35f
                val item = PdfItem.TextBox(PdfIds.next(), dg.page, PBox(dg.at.x, top, dg.at.x, top), t, st.size, st.color(tool), st.font, st.bold, dg.annot)
                    .withText(t)
                ui.model.add(item)
                ui.selected = item.id
            }
            is PdfDialog.EditItem -> {
                val it = dg.item
                val (ttl, initial) = when (it) {
                    is PdfItem.TextBox -> "Edit Text" to it.text
                    is PdfItem.TextEdit -> "Edit Text" to it.text
                    is PdfItem.Note -> "Comment" to it.text
                    is PdfItem.Markup -> "Comment" to it.note
                    else -> "" to ""
                }
                PdfTextDialog(ttl, initial, "Done", allowEmpty = true, onDismiss = { dialog = null }) { t ->
                    dialog = null
                    val now = ui.model.items.firstOrNull { x -> x.id == it.id } ?: return@PdfTextDialog
                    when (now) {
                        is PdfItem.TextBox -> if (t.isBlank()) { ui.model.remove(now.id); ui.selected = null } else ui.model.replace(now.withText(t))
                        is PdfItem.TextEdit -> if (t == now.original) { ui.model.remove(now.id); ui.selected = null } else ui.model.replace(now.copy(text = t))
                        is PdfItem.Note -> ui.model.replace(now.copy(text = t))
                        is PdfItem.Markup -> ui.model.replace(now.copy(note = t))
                        else -> {}
                    }
                }
            }
            is PdfDialog.EditLine -> PdfTextDialog("Edit Text", dg.line.text, "Done", onDismiss = { dialog = null }) { t ->
                dialog = null
                val l = dg.line
                if (t == l.text) return@PdfTextDialog
                val pw = doc?.sizes?.getOrNull(dg.page)?.first ?: return@PdfTextDialog
                val bg = sampleBackground(doc?.cache?.get(dg.page), pw, l.box)
                val item = PdfItem.TextEdit(PdfIds.next(), dg.page, l.box, l.baseline, l.x, t, l.text, l.size, l.color, l.font, l.bold, l.italic, bg)
                ui.model.add(item)
                ui.selected = item.id
            }
            is PdfDialog.Field -> {
                val f = dg.field
                val v = ui.model.valueOf(f)
                when (f.kind) {
                    FieldKind.Text -> PdfTextDialog(f.label, v, "Done", multiline = f.multiline, allowEmpty = true, onDismiss = { dialog = null }) { t ->
                        dialog = null
                        if (t != v) ui.model.setField(f.name, t)
                    }
                    FieldKind.Radio, FieldKind.Choice -> ChoiceDialog(f.label, f.options, v, onDismiss = { dialog = null }) { o ->
                        dialog = null
                        if (o != v) ui.model.setField(f.name, o)
                    }
                    FieldKind.Check -> { dialog = null }
                }
            }
            is PdfDialog.Show -> NoteDialog(dg.text) { dialog = null }
            PdfDialog.Leave -> SaveChangesDialog(
                title,
                onSave = { dialog = null; save(false) { exitEdit() } },
                onDiscard = { dialog = null; exitEdit() },
                onCancel = { dialog = null },
            )
            null -> {}
        }

        if (busy) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)).blockTouches(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

/** content:// address for a local file, so other apps can read it. */
private object LocalShareUri {
    fun of(ctx: Context, path: String): Uri =
        androidx.core.content.FileProvider.getUriForFile(ctx, "com.files.shatheitguy.provider", File(path))
}

@Composable
private fun PdfPage(d: PdfDoc, i: Int, baseW: Int, scale: Float, ui: PdfEditorUi, session: PdfSession?) {
    val (pw, ph) = d.sizes[i]
    var base by remember(d, i) { mutableStateOf(d.cache.get(i)) }
    var sharp by remember(d, i) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(d, i) {
        if (base == null) d.render(i, baseW)?.let { d.cache.put(i, it); base = it }
    }
    // Zoomed in: a sharper copy of this page while it's on screen.
    val level = if (scale < 1.4f) 1 else min(ceil(scale).toInt(), 3)
    LaunchedEffect(d, i, level) {
        if (level == 1) { sharp = null; return@LaunchedEffect }
        delay(150)
        var w = baseW * level
        val maxPx = 16_000_000f
        val h = w * ph / pw
        if (w * h > maxPx) w = sqrt(maxPx * pw / ph).toInt()
        d.render(i, w)?.let { sharp = it }
    }
    // Text positions for highlighting and Edit Text, read with PdfBox when one of those tools is on.
    val wantsText = ui.editing && (ui.tool.wantsText || ui.tool == Tool.Select)
    LaunchedEffect(wantsText, i, session) {
        if (wantsText && session != null && ui.texts[i] == null) ui.texts[i] = withContext(pdfBoxThread) { session.text(i) }
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).aspectRatio(pw / ph)
            .shadow(2.dp, RoundedCornerShape(2.dp)).background(Color.White),
    ) {
        val bmp = sharp ?: base
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
        }
        PageOverlay(ui, i, pw, ph, Modifier.fillMaxSize())
    }
}


@Composable
private fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val c = LocalIos.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(c.grouped.takeIf { !c.dark } ?: c.card)
                .pointerInput(Unit) { detectTapGestures { } }
                .navigationBarsPadding().padding(16.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(44.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, modifier = Modifier.align(Alignment.Center))
                Box(Modifier.align(Alignment.CenterEnd)) { GlassPill("Done", height = 38.dp, onClick = onDismiss) }
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SignaturesSheet(onDismiss: () -> Unit, onPick: (Bitmap) -> Unit, onNew: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalIos.current
    var files by remember { mutableStateOf(Signatures.list(ctx)) }
    Sheet("Signatures", onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (f in files) {
                val bmp = remember(f) { Signatures.load(f) } ?: continue
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White)
                        .tap { onPick(bmp) }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(bmp.asImageBitmap(), null, Modifier.weight(1f).height(64.dp))
                    RemoveDot { Signatures.remove(f); files = Signatures.list(ctx) }
                }
            }
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.card).tap(onClick = onNew).padding(16.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Add Signature", color = c.accent, fontSize = 17.sp) }
        }
    }
}

@Composable
private fun StampsSheet(onDismiss: () -> Unit, onPick: (Bitmap) -> Unit) {
    val stamps = remember { Stamp.entries.map { it.bitmap() } }
    Sheet("Stamps", onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            stamps.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { bmp ->
                        Box(
                            Modifier.weight(1f).height(78.dp).clip(RoundedCornerShape(14.dp)).background(Color.White)
                                .tap { onPick(bmp) }.padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) { Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize()) }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Draw a signature with a finger. Ink is black on white, like paper. */
@Composable
private fun SignaturePad(onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    val c = LocalIos.current
    val density = LocalDensity.current
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var cur by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val ink = with(density) { 3.dp.toPx() }
    Box(Modifier.fillMaxSize().background(Color.White).pointerInput(Unit) { detectTapGestures { } }) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { cur = listOf(it) },
                    onDragEnd = { if (cur.size > 1) strokes.add(cur); cur = emptyList() },
                    onDragCancel = { cur = emptyList() },
                ) { ch, _ -> ch.consume(); cur = cur + ch.position }
            },
        ) {
            val baseline = size.height * 0.62f
            drawLine(Color(0xFFC7C7CC), Offset(40f, baseline), Offset(size.width - 40f, baseline), strokeWidth = 2f)
            for (s in strokes + listOf(cur)) if (s.size > 1) {
                drawPath(smooth(s), Color.Black, style = Stroke(ink, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text(
            "Sign with your finger", color = Color(0xFF8E8E93), fontSize = 15.sp,
            modifier = Modifier.align(Alignment.Center).offset(y = 60.dp),
        )
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LightPill("Cancel", Color.Black, onCancel)
            Spacer(Modifier.weight(1f))
            LightPill("Clear", Color.Black) { strokes.clear() }
            Spacer(Modifier.width(8.dp))
            LightPill("Done", c.accent) {
                if (strokes.isNotEmpty()) onDone(exportSignature(strokes, ink)) else onCancel()
            }
        }
    }
}

@Composable
private fun LightPill(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text, color = color, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Clip,
        modifier = Modifier.clip(CircleShape).background(Color(0xFFF2F2F7)).tap(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
    )
}

private fun smooth(pts: List<Offset>): Path = Path().apply {
    moveTo(pts[0].x, pts[0].y)
    for (k in 1 until pts.size) {
        val a = pts[k - 1]
        val b = pts[k]
        quadraticBezierTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
    }
    lineTo(pts.last().x, pts.last().y)
}

/** Crops the drawing to the ink and returns it on a transparent background. */
private fun exportSignature(strokes: List<List<Offset>>, ink: Float): Bitmap {
    val all = strokes.flatten()
    val pad = ink * 2
    val minX = all.minOf { it.x } - pad
    val minY = all.minOf { it.y } - pad
    val maxX = all.maxOf { it.x } + pad
    val maxY = all.maxOf { it.y } + pad
    val s = min(2f, 1600f / max(maxX - minX, maxY - minY))
    val bmp = Bitmap.createBitmap(((maxX - minX) * s).roundToInt().coerceAtLeast(1), ((maxY - minY) * s).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK; style = android.graphics.Paint.Style.STROKE
        strokeWidth = ink * s; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    for (st in strokes) {
        val path = android.graphics.Path()
        fun x(o: Offset) = (o.x - minX) * s
        fun y(o: Offset) = (o.y - minY) * s
        path.moveTo(x(st[0]), y(st[0]))
        for (k in 1 until st.size) {
            val a = st[k - 1]; val b = st[k]
            path.quadTo(x(a), y(a), (x(a) + x(b)) / 2, (y(a) + y(b)) / 2)
        }
        path.lineTo(x(st.last()), y(st.last()))
        cv.drawPath(path, p)
    }
    return bmp
}


/** One page at a time: swipe between pages, pinch or double-tap to zoom, thumbnails along the bottom. */
@Composable
private fun PdfPager(
    d: PdfDoc, pager: androidx.compose.foundation.pager.PagerState, topPad: androidx.compose.ui.unit.Dp,
    ui: PdfEditorUi, session: PdfSession?, onTap: () -> Unit,
) {
    val c = LocalIos.current
    val scope = rememberCoroutineScope()
    val strip = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(pager.currentPage) { strip.animateScrollToItem((pager.currentPage - 2).coerceAtLeast(0)) }
    val thumbs = remember(d) { androidx.collection.LruCache<Int, Bitmap>(80) }
    Column(Modifier.fillMaxSize().padding(top = topPad)) {
        var zoomed by remember { mutableStateOf(false) }
        androidx.compose.foundation.pager.HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            userScrollEnabled = !zoomed,
        ) { i ->
            var zoom by remember { mutableStateOf(1f) }
            var off by remember { mutableStateOf(Offset.Zero) }
            LaunchedEffect(pager.currentPage) { if (pager.currentPage != i) { zoom = 1f; off = Offset.Zero } }
            LaunchedEffect(zoom, pager.currentPage) { if (pager.currentPage == i) zoomed = zoom > 1.01f }
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .pointerInput(i) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val ev = awaitPointerEvent()
                                val n = ev.changes.count { it.pressed }
                                if (n >= 2 || zoom > 1.01f) {
                                    zoom = (zoom * ev.calculateZoom()).coerceIn(1f, 5f)
                                    val maxX = size.width * (zoom - 1f) / 2f
                                    val maxY = size.height * (zoom - 1f) / 2f
                                    val o = off + ev.calculatePan()
                                    off = Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
                                    if (zoom <= 1.01f) { zoom = 1f; off = Offset.Zero }
                                    ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (ev.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(i) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onDoubleTap = { p ->
                                if (zoom > 1.01f) { zoom = 1f; off = Offset.Zero }
                                else { zoom = 2.5f; off = Offset((size.width / 2f - p.x) * 1.5f, (size.height / 2f - p.y) * 1.5f) }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                val (pw, ph) = d.sizes[i]
                val r = pw / ph
                val boxW = maxWidth - 8.dp
                val boxH = maxHeight - 8.dp
                val w = if (boxW / boxH > r) boxH * r else boxW
                Box(
                    Modifier.size(w, w / r).graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = off.x; translationY = off.y },
                ) {
                    val baseW = with(LocalDensity.current) { (w.toPx()).toInt().coerceIn(200, 1600) }
                    PdfPage(d, i, baseW, zoom, ui, session)
                }
            }
        }
        Text(
            "${pager.currentPage + 1} / ${d.count}", color = c.secondary, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp),
        )
        androidx.compose.foundation.lazy.LazyRow(
            state = strip,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(d.count, key = { "t$it" }) { i ->
                val (pw, ph) = d.sizes[i]
                val on = i == pager.currentPage
                var bmp by remember(d, i) { mutableStateOf(thumbs.get(i)) }
                LaunchedEffect(d, i) { if (bmp == null) d.render(i, 180)?.let { thumbs.put(i, it); bmp = it } }
                Box(
                    Modifier.height(64.dp).aspectRatio(pw / ph).clip(RoundedCornerShape(3.dp)).background(Color.White)
                        .border(if (on) 2.dp else 0.5.dp, if (on) systemAccent() else c.separator, RoundedCornerShape(3.dp))
                        .tap { scope.launch { pager.animateScrollToPage(i) } },
                ) {
                    bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
                }
            }
        }
    }
}
