package com.files.shatheitguy.ui

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.PageRef
import com.files.shatheitguy.data.PdfIds
import com.files.shatheitguy.data.PdfSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Organize Pages: rotate, delete, reorder, insert blank pages, add another PDF and extract pages.
 * Nothing touches the file until Done; [onDone] receives the new page order and any PDFs to merge.
 */
@Composable
internal fun PdfPagesScreen(
    doc: PdfDoc,
    onCancel: () -> Unit,
    onDone: (List<PageRef>, List<File>) -> Unit,
    onExtract: (List<PageRef>, List<File>) -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalIos.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val initial = remember { (0 until doc.count).map { PageRef(PdfIds.next(), 0, it) } }
    val pages = remember { mutableStateListOf<PageRef>().apply { addAll(initial) } }
    val selected = remember { mutableStateListOf<Long>() }
    val history = remember { mutableStateListOf<List<PageRef>>() }
    val merged = remember { mutableStateListOf<File>() }
    val mergedDocs = remember { mutableStateListOf<PdfDoc>() }
    var loading by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { mergedDocs.forEach { it.close() } } }

    fun change(f: () -> Unit) {
        history.add(pages.toList())
        f()
    }

    fun docOf(r: PageRef): PdfDoc? = if (r.src == 0) doc else if (r.src > 0) mergedDocs.getOrNull(r.src - 1) else null

    /** Size of a page as shown, in points, after its extra rotation. */
    fun sizeOf(r: PageRef): Pair<Float, Float> {
        val (w, h) = docOf(r)?.sizes?.getOrNull(r.index) ?: (r.w to r.h)
        return if (r.rotate % 180 != 0) h to w else w to h
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        loading = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(PdfSession.newWorkFile(ctx).parentFile, "merge-${System.nanoTime()}.pdf")
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                    try { f to PdfDoc.open(ctx, Uri.fromFile(f), f.absolutePath) } catch (e: Exception) { f.delete(); throw e }
                }
            }
            loading = false
            r.onSuccess { (f, d) ->
                merged += f
                mergedDocs += d
                val k = merged.size
                change { pages.addAll((0 until d.count).map { PageRef(PdfIds.next(), k, it) }) }
                Toast.makeText(ctx, "Added ${d.count} page${if (d.count == 1) "" else "s"}", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(ctx, if (it is SecurityException) "That PDF is protected with a password." else "Couldn't open that PDF.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val sel = pages.filter { it.key in selected }
    Box(Modifier.fillMaxSize().background(if (c.dark) Color(0xFF1C1C1E) else Color(0xFFE5E5EA)).blockTouches()) {
        val topPad = with(density) { WindowInsets.statusBars.getTop(density).toDp() } + 72.dp
        LazyVerticalGrid(
            GridCells.Adaptive(108.dp),
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topPad, bottom = 150.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(pages, key = { _, r -> r.key }) { i, r ->
                val isSel = r.key in selected
                Column(
                    Modifier.tap { if (isSel) selected.remove(r.key) else selected.add(r.key) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        val (w, h) = docOf(r)?.sizes?.getOrNull(r.index) ?: (r.w to r.h)
                        val big = max(w, h).coerceAtLeast(1f)
                        Box(
                            Modifier.align(Alignment.Center).size(maxWidth * (w / big), maxHeight * (h / big))
                                .graphicsLayer { rotationZ = r.rotate.toFloat() }
                                .shadow(2.dp, RoundedCornerShape(2.dp)).background(Color.White)
                                .then(if (isSel) Modifier.border(3.dp, c.accent, RoundedCornerShape(2.dp)) else Modifier),
                        ) { docOf(r)?.let { PageThumb(it, r.index) } }
                        if (isSel) SelectCircle(true, Modifier.align(Alignment.BottomEnd).padding(4.dp))
                    }
                    Spacer(Modifier.height(5.dp))
                    Text("${i + 1}", color = if (isSel) c.accent else c.secondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        ScreenTopBar("Pages", true, onBack = null, leading = { GlassPill("Cancel", onClick = onCancel) }) {
            GlassPill("Done", color = c.accent, enabled = pages.isNotEmpty() && !loading) {
                if (pages.toList() == initial && merged.isEmpty()) onCancel() else onDone(pages.toList(), merged.toList())
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (sel.isEmpty()) "Tap pages to select them. Changes are saved when you tap Done."
                else "${sel.size} selected",
                color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp),
            )
            val (bg, border, _) = glass()
            Row(
                Modifier.padding(horizontal = 12.dp).shadow(8.dp, RoundedCornerShape(22.dp), clip = false).clip(RoundedCornerShape(22.dp))
                    .background(bg).border(0.5.dp, border, RoundedCornerShape(22.dp))
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sel.isEmpty()) {
                    PageButton(IosIcons.Check, "Select All", enabled = pages.isNotEmpty()) { selected.clear(); selected.addAll(pages.map { it.key }) }
                    PageButton(PdfIcons.Blank, "Blank Page") {
                        val last = pages.lastOrNull()
                        val (w, h) = last?.let { sizeOf(it) } ?: (612f to 792f)
                        change { pages.add(PageRef(PdfIds.next(), -1, 0, 0, w, h)) }
                    }
                    PageButton(PdfIcons.Merge, "Add PDF") { pick.launch(arrayOf("application/pdf")) }
                    PageButton(PdfIcons.Undo, "Undo", enabled = history.isNotEmpty()) {
                        val prev = history.removeAt(history.lastIndex)
                        pages.clear(); pages.addAll(prev)
                        selected.retainAll(prev.map { it.key }.toSet())
                    }
                } else {
                    PageButton(IosIcons.Rotate, "Rotate") {
                        change {
                            for (k in pages.indices) if (pages[k].key in selected) pages[k] = pages[k].copy(rotate = (pages[k].rotate + 90) % 360)
                        }
                    }
                    PageButton(PdfIcons.Left, "Earlier", enabled = pages.indexOfFirst { it.key in selected } > 0) {
                        change {
                            for (k in 1 until pages.size) if (pages[k].key in selected && pages[k - 1].key !in selected) {
                                val t = pages[k - 1]; pages[k - 1] = pages[k]; pages[k] = t
                            }
                        }
                    }
                    PageButton(PdfIcons.Right, "Later", enabled = pages.indexOfLast { it.key in selected } < pages.lastIndex) {
                        change {
                            for (k in pages.size - 2 downTo 0) if (pages[k].key in selected && pages[k + 1].key !in selected) {
                                val t = pages[k + 1]; pages[k + 1] = pages[k]; pages[k] = t
                            }
                        }
                    }
                    PageButton(PdfIcons.Blank, "Blank After") {
                        val at = pages.indexOfLast { it.key in selected }
                        val (w, h) = sizeOf(pages[at])
                        change { pages.add(at + 1, PageRef(PdfIds.next(), -1, 0, 0, w, h)) }
                    }
                    PageButton(PdfIcons.Extract, "Extract") { onExtract(sel, merged.toList()) }
                    PageButton(IosIcons.Trash, "Delete", tint = c.red, enabled = sel.size < pages.size) {
                        change { pages.removeAll { it.key in selected } }
                        selected.clear()
                    }
                    PageButton(PdfIcons.Close, "Deselect") { selected.clear() }
                }
            }
        }

        if (loading) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)).blockTouches(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

@Composable
private fun PageButton(icon: ImageVector, label: String, enabled: Boolean = true, tint: Color? = null, onClick: () -> Unit) {
    val (_, _, fg) = glass()
    val col = tint ?: fg
    Column(
        Modifier.width(66.dp).height(56.dp).clip(RoundedCornerShape(14.dp)).tap(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (enabled) col else col.copy(alpha = 0.3f), modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = if (enabled) col else col.copy(alpha = 0.3f), fontSize = 10.5.sp, maxLines = 1, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PageThumb(d: PdfDoc, i: Int) {
    var bmp by remember(d, i) { mutableStateOf<Bitmap?>(d.cache.get(i)) }
    LaunchedEffect(d, i) {
        if (bmp == null) bmp = d.render(i, 280)
    }
    bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
}
