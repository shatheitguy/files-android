package com.files.shatheitguy.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.FileItem
import com.files.shatheitguy.data.ImageTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class ImageTool(val title: String) { Compress("Compress"), Resize("Resize"), Convert("Convert") }

/** The image waiting for a Compress / Resize / Convert choice. */
var imageToolTarget by mutableStateOf<Pair<FileItem, ImageTool>?>(null)

private val imageScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

fun FileItem.isEditableImage(): Boolean = !isDir && ImageTools.supports(mime, ext)

/** Menu entries for pictures: remove metadata, compress, resize, convert. */
fun AppState.imageMenu(item: FileItem): List<MenuAction> {
    if (!item.isEditableImage()) return emptyList()
    return listOf(
        MenuAction("Remove Metadata", IosIcons.Eye, divider = true) { removeMetadata(item) },
        MenuAction("Compress…", IosIcons.Zip) { imageToolTarget = item to ImageTool.Compress },
        MenuAction("Resize…", IosIcons.Grid) { imageToolTarget = item to ImageTool.Resize },
        MenuAction("Convert…", IosIcons.Duplicate) { imageToolTarget = item to ImageTool.Convert },
    )
}

/** Removes metadata in place. HEIC can't be rewritten as HEIC, so a clean JPG is saved beside it instead. */
fun AppState.removeMetadata(item: FileItem, after: () -> Unit = {}) {
    imageScope.launch {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val src = File(item.path)
                val out = ImageTools.clean(ctxOf(), Uri.fromFile(src), item.mime, item.ext)
                val same = ImageTools.formatOf(item.mime, item.ext) == out.format
                val target = if (same) src else store.uniqueTarget(src.parentFile!!, src.nameWithoutExtension + "." + out.format.ext)
                val tmp = File(src.parentFile, ".${src.name}.clean")
                tmp.writeBytes(out.bytes)
                if (same) {
                    val ok = tmp.renameTo(src) || runCatching { tmp.copyTo(src, overwrite = true); tmp.delete() }.isSuccess
                    check(ok) { "Couldn't save “${src.name}”." }
                } else check(tmp.renameTo(target)) { "Couldn't save “${target.name}”." }
                store.scan(listOf(target.absolutePath))
                target to same
            }
        }
        r.onSuccess { (f, same) ->
            store.changed()
            toast(if (same) "Metadata removed" else "Saved “${f.name}” without metadata")
            after()
        }.onFailure { toast(it.message ?: "Couldn't remove the metadata.") }
    }
}

private fun AppState.ctxOf() = store.context

/** Saves a new copy of the picture next to the original. */
fun AppState.exportImage(item: FileItem, format: ImageTools.Format, quality: Int, longEdge: Int?, suffix: String) {
    imageScope.launch {
        toast("Saving…")
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val src = File(item.path)
                val out = ImageTools.export(ctxOf(), Uri.fromFile(src), format, quality, longEdge)
                val name = if (suffix.isEmpty()) "${src.nameWithoutExtension}.${format.ext}" else "${src.nameWithoutExtension} ($suffix).${format.ext}"
                val target = store.uniqueTarget(src.parentFile!!, name)
                target.writeBytes(out.bytes)
                store.scan(listOf(target.absolutePath))
                target
            }
        }
        r.onSuccess { f ->
            store.changed()
            toast("Saved “${f.name}” · ${Fmt.size(item.size)} → ${Fmt.size(f.length())}")
        }.onFailure { toast(it.message ?: "Couldn't save the image.") }
    }
}

/**
 * When sharing pictures, sends clean copies without location and camera details (Settings › Privacy).
 * Returns true when it took over the share.
 */
fun AppState.shareClean(paths: List<String>, send: (List<String>) -> Unit): Boolean {
    if (!AppPrefs.get(store.context).flag(FilesPrefKeys.CleanShare, true)) return false
    val items = paths.map { FileItem.of(File(it)) }
    if (items.none { it.isEditableImage() }) return false
    imageScope.launch {
        val out = withContext(Dispatchers.IO) {
            val dir = File(store.context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
            items.mapIndexed { i, it ->
                if (!it.isEditableImage()) return@mapIndexed it.path
                runCatching {
                    val c = ImageTools.clean(store.context, Uri.fromFile(File(it.path)), it.mime, it.ext)
                    val sub = File(dir, i.toString()).apply { mkdirs() }
                    val name = if (ImageTools.formatOf(it.mime, it.ext) == c.format) it.name else File(it.path).nameWithoutExtension + "." + c.format.ext
                    File(sub, name).apply { writeBytes(c.bytes) }.absolutePath
                }.getOrDefault(it.path)
            }
        }
        send(out)
    }
    return true
}

@Composable
fun ImageMetadataSection(item: FileItem, onRemoved: () -> Unit) {
    val c = LocalIos.current
    val app = LocalApp.current
    var info by remember(item.path) { mutableStateOf<ImageTools.Info?>(null) }
    var failed by remember(item.path) { mutableStateOf(false) }
    LaunchedEffect(item.path) {
        val r = withContext(Dispatchers.IO) { runCatching { ImageTools.info(app.store.context, Uri.fromFile(File(item.path))) } }
        info = r.getOrNull()
        failed = r.isFailure
    }
    val i = info ?: run {
        if (!failed) Text("Reading image details…", fontSize = 13.sp, color = c.secondary, modifier = Modifier.padding(top = 14.dp))
        return
    }
    Spacer(Modifier.height(14.dp))
    GroupCard {
        val rows = i.rows.ifEmpty { listOf("Metadata" to "None") }
        rows.forEachIndexed { n, (k, v) ->
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
                    Text(k, fontSize = 15.sp, color = c.secondary, modifier = Modifier.width(110.dp))
                    Text(v, fontSize = 15.sp, color = c.label, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
                if (n < rows.lastIndex) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(c.separator))
            }
        }
    }
    if (i.hasMetadata) {
        Spacer(Modifier.height(14.dp))
        Text(
            if (i.hasLocation) "Remove Location & Metadata" else "Remove Metadata",
            color = c.red, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp).fillMaxWidth().clip(CircleShape)
                .background(if (c.dark) c.card else Color.White).tap { app.removeMetadata(item, onRemoved) }.padding(vertical = 13.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageToolSheet(item: FileItem, tool: ImageTool, onDismiss: () -> Unit) {
    val c = LocalIos.current
    val app = LocalApp.current
    var dims by remember(item.path) { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(item.path) {
        dims = withContext(Dispatchers.IO) {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(item.path, o)
            if (o.outWidth > 0) o.outWidth to o.outHeight else null
        }
    }
    val same = ImageTools.formatOf(item.mime, item.ext) ?: ImageTools.Format.Jpg
    // Lossy formats only: PNG can't be made smaller by quality, so compressing a PNG saves a JPG.
    val lossy = if (same == ImageTools.Format.Png) ImageTools.Format.Jpg else same
    fun go(run: () -> Unit) { run(); onDismiss() }
    ModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = if (c.dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tool.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = c.label)
            Text(
                listOfNotNull(item.name, dims?.let { "${it.first} × ${it.second}" }, Fmt.size(item.size)).joinToString(" · "),
                fontSize = 13.sp, color = c.secondary, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            GroupCard {
                when (tool) {
                    ImageTool.Compress -> {
                        val opts = listOf(Triple("High Quality", 85, "Small change in quality"), Triple("Medium", 70, "Good for sharing"), Triple("Small File", 50, "Smallest size"))
                        opts.forEachIndexed { i, (label, q, sub) ->
                            GroupRow(icon = { Text("$q", fontSize = 13.sp, color = c.secondary) }, title = label, detail = sub, last = i == opts.lastIndex) {
                                go { app.exportImage(item, lossy, q, null, "compressed") }
                            }
                        }
                    }
                    ImageTool.Resize -> {
                        val d = dims
                        val big = d?.let { maxOf(it.first, it.second) } ?: 0
                        val opts = buildList {
                            listOf(75, 50, 25).forEach { p -> add(Triple("$p%", (big * p / 100).takeIf { big > 0 }, "$p%")) }
                            listOf(3840 to "4K", 1920 to "Full HD", 1280 to "HD", 640 to "Small").forEach { (px, n) ->
                                if (big == 0 || px < big) add(Triple("$n ($px px)", px, "${px}px"))
                            }
                        }
                        opts.forEachIndexed { i, (label, px, suffix) ->
                            val detail = if (d != null && px != null && big > 0) {
                                val s = px.toFloat() / big
                                "${(d.first * s).toInt()} × ${(d.second * s).toInt()}"
                            } else null
                            GroupRow(icon = { Box(Modifier.size(8.dp).clip(CircleShape).background(c.accent)) }, title = label, detail = detail, last = i == opts.lastIndex) {
                                if (px != null) go { app.exportImage(item, same, 92, px, suffix) }
                            }
                        }
                    }
                    ImageTool.Convert -> {
                        val opts = ImageTools.Format.entries.filter { it != ImageTools.formatOf(item.mime, item.ext) }
                        opts.forEachIndexed { i, f ->
                            val sub = when (f) {
                                ImageTools.Format.Jpg -> "Works everywhere"
                                ImageTools.Format.Png -> "Lossless, keeps transparency"
                                ImageTools.Format.Webp -> "Smaller files"
                            }
                            GroupRow(icon = { Text(f.label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = c.accent) }, title = "Convert to ${f.label}", detail = sub, last = i == opts.lastIndex) {
                                go { app.exportImage(item, f, if (f == ImageTools.Format.Png) 100 else 92, null, "") }
                            }
                        }
                    }
                }
            }
            Text(
                "A new copy is saved next to the original, without metadata.",
                fontSize = 13.sp, color = c.secondary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, start = 24.dp, end = 24.dp),
            )
        }
    }
}
