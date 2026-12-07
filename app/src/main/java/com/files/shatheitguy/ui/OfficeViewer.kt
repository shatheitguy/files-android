package com.files.shatheitguy.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.OfficeActivity
import com.files.shatheitguy.data.DocxDoc
import com.files.shatheitguy.data.OfficeFiles
import com.files.shatheitguy.data.PDeck
import com.files.shatheitguy.data.Pkg
import com.files.shatheitguy.data.XBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

private sealed class OfficeState {
    data object Loading : OfficeState()
    data class Failed(val message: String) : OfficeState()
    data object Legacy : OfficeState()
    class Word(val pkg: Pkg, val src: File, val doc: DocxDoc) : OfficeState()
    class Excel(val pkg: Pkg, val src: File, val book: XBook) : OfficeState()
    class Slides(val pkg: Pkg, val src: File, val deck: PDeck) : OfficeState()
}

/** What every document screen gets from the shell: title, close, share, open elsewhere, save and reload. */
class OfficeHost(
    val title: String,
    val onClose: () -> Unit,
    val share: () -> Unit,
    val openElsewhere: () -> Unit,
    /** Runs [build] off the main thread, writes the parts it returns, then reloads the file. */
    val save: (build: () -> Map<String, ((OutputStream) -> Unit)?>, done: () -> Unit) -> Unit,
    /** Throws away unsaved edits by reading the file again. */
    val reload: () -> Unit,
    val saving: Boolean,
)

fun officeDisplayName(ctx: Context, uri: Uri, path: String?, mime: String?): String {
    if (path != null) return File(path).name
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
    }
    val seg = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    val ext = OfficeFiles.extForMime(mime ?: runCatching { ctx.contentResolver.getType(uri) }.getOrNull()) ?: "docx"
    return when {
        seg == null -> "Document.$ext"
        seg.contains('.') -> seg
        else -> "$seg.$ext"
    }
}

private fun isOle(f: File): Boolean = runCatching {
    f.inputStream().use { i ->
        val b = ByteArray(8)
        i.read(b) == 8 && b[0] == 0xD0.toByte() && b[1] == 0xCF.toByte() && b[2] == 0x11.toByte() && b[3] == 0xE0.toByte()
    }
}.getOrDefault(false)

@Composable
fun OfficeViewer(startUri: Uri, startPath: String?, mime: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalIos.current
    val scope = rememberCoroutineScope()
    var uri by remember { mutableStateOf(startUri) }
    var path by remember { mutableStateOf(startPath) }
    val title = remember(uri, path) { officeDisplayName(ctx, uri, path, mime) }
    val ext = remember(title) {
        title.substringAfterLast('.', "").lowercase().takeIf { it in OfficeFiles.allExt } ?: OfficeFiles.extForMime(mime) ?: ""
    }
    var gen by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<OfficeState>(OfficeState.Loading) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(gen, uri, path) {
        state = OfficeState.Loading
        if (ext in OfficeFiles.legacyExt) { state = OfficeState.Legacy; return@LaunchedEffect }
        state = withContext(Dispatchers.IO) {
            var src: File? = null
            try {
                val f = OfficeFiles.local(ctx, uri, path, ext.ifEmpty { "bin" })
                src = f
                val pkg = try { Pkg(f) } catch (e: Exception) {
                    return@withContext if (isOle(f)) OfficeState.Legacy else OfficeState.Failed("This file couldn't be opened.")
                }
                try {
                    val kind = when {
                        ext in OfficeFiles.wordExt -> "w"
                        ext in OfficeFiles.excelExt -> "x"
                        ext in OfficeFiles.pptExt -> "p"
                        pkg.has("word/document.xml") -> "w"
                        pkg.has("xl/workbook.xml") -> "x"
                        pkg.has("ppt/presentation.xml") -> "p"
                        else -> ""
                    }
                    when (kind) {
                        "w" -> OfficeState.Word(pkg, f, DocxDoc.load(pkg))
                        "x" -> OfficeState.Excel(pkg, f, XBook.load(pkg))
                        "p" -> OfficeState.Slides(pkg, f, PDeck.load(pkg))
                        else -> { pkg.close(); OfficeState.Failed("This file couldn't be opened.") }
                    }
                } catch (e: Throwable) {
                    pkg.close()
                    OfficeState.Failed(if (e is OutOfMemoryError) "This file is too large to open here." else "This file couldn't be opened.")
                }
            } catch (e: SecurityException) {
                OfficeState.Failed("Files isn't allowed to read this file.")
            } catch (e: Throwable) {
                if (src != null && isOle(src)) OfficeState.Legacy else OfficeState.Failed("This file couldn't be opened.")
            }
        }
    }
    val current = state
    DisposableEffect(current) {
        onDispose {
            when (current) {
                is OfficeState.Word -> current.pkg.close()
                is OfficeState.Excel -> current.pkg.close()
                is OfficeState.Slides -> current.pkg.close()
                else -> {}
            }
        }
    }

    val fileMime = OfficeFiles.mimeFor(ext)
    fun shareUri(): Uri = path?.let { androidx.core.content.FileProvider.getUriForFile(ctx, "com.files.shatheitguy.provider", File(it)) } ?: uri

    fun openElsewhere() {
        val u = runCatching { shareUri() }.getOrDefault(uri)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, fileMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(i, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, OfficeActivity::class.java)))
        runCatching { ctx.startActivity(chooser) }.onFailure { Toast.makeText(ctx, "No other app can open this file.", Toast.LENGTH_SHORT).show() }
    }

    fun share() {
        val u = runCatching { shareUri() }.getOrDefault(uri)
        val i = Intent(Intent.ACTION_SEND).setType(fileMime).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(Intent.createChooser(i, null)) }
    }

    fun srcOf(s: OfficeState): File? = when (s) {
        is OfficeState.Word -> s.src; is OfficeState.Excel -> s.src; is OfficeState.Slides -> s.src; else -> null
    }

    val host = OfficeHost(
        title = title,
        onClose = onClose,
        share = ::share,
        openElsewhere = ::openElsewhere,
        save = save@{ build, done ->
            val src = srcOf(state) ?: return@save
            if (saving) return@save
            saving = true
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { OfficeFiles.save(ctx, uri, path, title, src, build()) } }
                saving = false
                r.onSuccess { newPath ->
                    if (newPath != null) {
                        Toast.makeText(ctx, "Saved a copy to Downloads", Toast.LENGTH_SHORT).show()
                        path = newPath
                        uri = Uri.fromFile(File(newPath))
                    }
                    done()
                    gen++
                }.onFailure {
                    Toast.makeText(ctx, "Couldn't save this document.", Toast.LENGTH_SHORT).show()
                }
            }
        },
        reload = { gen++ },
        saving = saving,
    )

    Box(Modifier.fillMaxSize().background(if (c.dark) Color(0xFF1C1C1E) else Color(0xFFE5E5EA))) {
        when (val s = state) {
            OfficeState.Loading -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = c.secondary)
                ScreenTopBar(title, true, onBack = onClose)
            }
            is OfficeState.Failed -> {
                OfficeMessage(s.message, null, host)
                ScreenTopBar(title, true, onBack = onClose) { GlassCircle(IosIcons.Share) { share() } }
            }
            OfficeState.Legacy -> {
                OfficeMessage("This older format can be viewed in another app.", ext.uppercase(), host)
                ScreenTopBar(title, true, onBack = onClose) { GlassCircle(IosIcons.Share) { share() } }
            }
            is OfficeState.Word -> DocxView(s.doc, s.pkg, host)
            is OfficeState.Excel -> XlsxView(s.book, host)
            is OfficeState.Slides -> PptxView(s.deck, s.pkg, host)
        }
        if (saving) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)).blockTouches(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

@Composable
private fun OfficeMessage(text: String, badge: String?, host: OfficeHost) {
    val c = LocalIos.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                Icon(IosIcons.Doc, null, tint = c.secondary, modifier = Modifier.size(64.dp))
                if (badge != null) Text(badge, color = c.secondary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text(text, color = c.secondary, fontSize = 17.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            GlassPill("Open in Another App", color = c.accent) { host.openElsewhere() }
        }
    }
}

/** Save / Don't Save / Cancel, asked when leaving with unsaved edits. */
@Composable
fun SaveChangesDialog(onSave: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit) {
    val c = LocalIos.current
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text("Save changes?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = { Text("Your edits to this document haven't been saved.", fontSize = 14.sp, color = c.secondary) },
        confirmButton = {
            Text("Save", color = c.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tap(onClick = onSave).padding(10.dp))
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                Text("Cancel", color = c.label, fontSize = 17.sp, modifier = Modifier.tap(onClick = onCancel).padding(10.dp))
                Text("Don't Save", color = c.red, fontSize = 17.sp, modifier = Modifier.tap(onClick = onDiscard).padding(10.dp))
            }
        },
    )
}

/** A picture from inside the document, decoded off the main thread and cached. */
@Composable
fun rememberPkgImage(pkg: Pkg, part: String, maxPx: Int = 1600): ImageBitmap? {
    val bmp by produceState<Bitmap?>(pkg.images.get(part), pkg, part) {
        if (value == null) value = withContext(Dispatchers.IO) { pkg.bitmap(part, maxPx)?.also { pkg.images.put(part, it) } }
    }
    return remember(bmp) { bmp?.asImageBitmap() }
}

@Composable
fun PkgImage(pkg: Pkg, part: String, modifier: Modifier, scale: ContentScale = ContentScale.Fit) {
    val img = rememberPkgImage(pkg, part)
    if (img != null) Image(img, null, modifier, contentScale = scale)
    else Box(modifier.background(Color(0x14000000)))
}
