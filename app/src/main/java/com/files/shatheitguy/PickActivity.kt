package com.files.shatheitguy

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.files.shatheitguy.data.FileItem
import com.files.shatheitguy.data.FileStore
import com.files.shatheitguy.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Files as a file picker: when another app (Nextcloud upload, a mail app, a browser…) asks for a file,
 * Files can be chosen to pick it, like the system picker.
 */
class PickActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    private fun patterns(): List<String> {
        val extra = intent?.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filter { it.isNotBlank() }
        if (!extra.isNullOrEmpty()) return extra
        return listOf(intent?.type?.takeIf { it.isNotBlank() } ?: "*/*")
    }

    private fun matches(item: FileItem, pats: List<String>): Boolean {
        if (item.isDir) return true
        val m = item.mime
        return pats.any { p -> p == "*/*" || p == "*" || p.equals(m, true) || (p.endsWith("/*") && m.startsWith(p.dropLast(1), true)) }
    }

    private fun finishWith(paths: List<String>) {
        val uris = paths.mapNotNull { runCatching { FileProvider.getUriForFile(this, "com.files.shatheitguy.provider", File(it)) }.getOrNull() }
        if (uris.isEmpty()) { setResult(RESULT_CANCELED); finish(); return }
        val data = Intent().setData(uris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.size > 1 || intent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) == true) {
            val clip = ClipData.newRawUri(null, uris[0])
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            data.clipData = clip
        }
        setResult(RESULT_OK, data)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        useHighRefreshRate()
        val store = FileStore.get(this)
        val multiple = intent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) == true
        val pats = patterns()
        setContent {
            FilesTheme {
                AccessGate(resumeTick.intValue) {
                    CompositionLocalProvider(LocalFileStore provides store) {
                        PickFiles(store, multiple, { matches(it, pats) }, onCancel = { setResult(RESULT_CANCELED); finish() }, onDone = ::finishWith)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        useHighRefreshRate()
        resumeTick.intValue++
    }
}

@Composable
private fun PickFiles(store: FileStore, multiple: Boolean, fits: (FileItem) -> Boolean, onCancel: () -> Unit, onDone: (List<String>) -> Unit) {
    val c = LocalIos.current
    val stack = remember { mutableStateListOf<String>() }
    val current = stack.lastOrNull()
    var items by remember { mutableStateOf<List<FileItem>?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(current, store.version) {
        items = null
        items = if (current == null) store.recents(60).filter { fits(it) }
        else withContext(Dispatchers.IO) {
            store.list(current).filter { fits(it) }.sortedWith(compareByDescending<FileItem> { it.isDir })
        }
    }
    fun tapFile(f: FileItem) {
        if (f.isDir) { stack += f.path; return }
        if (!multiple) { onDone(listOf(f.path)); return }
        chosen = if (f.path in chosen) chosen - f.path else chosen + f.path
    }
    BackHandler { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else onCancel() }
    Box(Modifier.fillMaxSize().background(if (c.dark) c.bg else c.grouped)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 62.dp, bottom = 8.dp)) {
                    Text(current?.let { store.displayName(it) } ?: "Choose a File", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = c.label, maxLines = 2)
                    if (multiple) Text("Tap files to choose them, then Add.", fontSize = 14.sp, color = c.secondary)
                }
            }
            if (current == null) {
                item { SectionTitle("Locations") }
                item {
                    GroupCard {
                        val vols = store.volumes()
                        val dl = "${store.root}/Download"
                        val favs = store.favorites.filter { File(it).isDirectory }
                        val rows = vols.map { Triple(it.title, it.path, IosIcons.Phone) } +
                            listOf(Triple("Downloads", dl, IosIcons.Download)) +
                            favs.map { Triple(store.displayName(it), it, IosIcons.Folder) }
                        rows.forEachIndexed { i, (name, p, icon) ->
                            GroupRow(
                                icon = { Icon(icon, null, tint = c.label, modifier = Modifier.size(24.dp)) },
                                title = name, last = i == rows.lastIndex,
                            ) { stack += p }
                        }
                    }
                }
                item { SectionTitle("Recent") }
            }
            val list = items
            if (list == null) item { Text("Loading…", fontSize = 15.sp, color = c.secondary, modifier = Modifier.padding(20.dp)) }
            else if (list.isEmpty()) item { Text("Nothing to choose here.", fontSize = 15.sp, color = c.secondary, modifier = Modifier.padding(20.dp)) }
            else items(list, key = { it.path }) { f ->
                val on = f.path in chosen
                Row(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().tap { tapFile(f) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FileIcon(f, Modifier.size(44.dp), px = 160)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 16.sp, color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Fmt.subtitle(f), fontSize = 13.sp, color = c.secondary, maxLines = 1)
                    }
                    if (f.isDir) Icon(IosIcons.ChevronRight, null, tint = c.tertiary, modifier = Modifier.size(14.dp))
                    else if (multiple) Box(
                        Modifier.size(24.dp).clip(CircleShape).background(if (on) c.accent else c.separator),
                        contentAlignment = Alignment.Center,
                    ) { if (on) Icon(IosIcons.Check, null, tint = Color.White, modifier = Modifier.size(15.dp)) }
                }
            }
        }
        ScreenTopBar("Choose", false, onBack = if (stack.isNotEmpty()) ({ stack.removeAt(stack.lastIndex) }) else null) {
            GlassPill("Cancel") { onCancel() }
        }
        if (multiple && chosen.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).fillMaxWidth().height(50.dp)
                    .clip(CircleShape).background(c.accent).tap { onDone(chosen.toList()) },
                contentAlignment = Alignment.Center,
            ) {
                Text("Add ${Fmt.items(chosen.size)}", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
