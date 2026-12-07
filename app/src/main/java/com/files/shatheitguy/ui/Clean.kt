package com.files.shatheitguy.ui

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.files.shatheitguy.data.CleanFile
import com.files.shatheitguy.data.CleanKind
import com.files.shatheitguy.data.CleanReport
import com.files.shatheitguy.data.CleanRules
import com.files.shatheitguy.data.Cleaner
import com.files.shatheitguy.data.DupGroup
import com.files.shatheitguy.data.FileCategory
import com.files.shatheitguy.data.FileStore
import com.files.shatheitguy.data.JunkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withContext
import java.io.File

// ---------- State ----------

/** What a clean scan of one storage found, shared by the Clean page and its review lists. */
class CleanModel(val volume: String) {
    var reports by mutableStateOf<Map<CleanKind, CleanReport>>(emptyMap())
        private set
    var scanning by mutableStateOf(false)
        private set
    var truncated by mutableStateOf(false)
        private set
    /** Junk clean-up progress (done, total) while it runs. */
    var cleaning by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var generation = 0
    /** When the last scan started (0 = never). */
    var startedAt = 0L
        private set

    fun start(ctx: Context, store: FileStore, toast: (String) -> Unit) {
        job?.cancel()
        val gen = ++generation
        startedAt = System.currentTimeMillis()
        reports = emptyMap()
        truncated = false
        scanning = true
        job = scope.launch {
            try {
                Cleaner.scan(
                    ctx, store, volume,
                    onReport = { r -> scope.launch { if (gen == generation) reports = reports + (r.kind to r) } },
                    onTruncated = { scope.launch { if (gen == generation) truncated = true } },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast(e.message ?: "Couldn't scan this storage.")
            } finally {
                if (gen == generation) scanning = false
            }
        }
    }

    fun stop() {
        job?.cancel()
        generation++
        scanning = false
    }

    private fun prune(gone: Set<String>) {
        if (gone.isEmpty()) return
        reports = reports.mapValues { it.value.without(gone) }
    }

    /** Deletes junk for good, then scans again. */
    fun cleanJunk(ctx: Context, store: FileStore, toast: (String) -> Unit) {
        val files = reports[CleanKind.Junk]?.files.orEmpty()
        if (files.isEmpty() || cleaning != null) return
        cleaning = 0 to files.size
        scope.launch {
            val r = try {
                Cleaner.deleteJunk(ctx, store, volume, files) { d, t ->
                    if (d == t || d % 25 == 0) scope.launch { if (cleaning != null) cleaning = d to t }
                }
            } catch (e: Throwable) {
                Result.failure(e)
            }
            cleaning = null
            r.onSuccess { (gone, freed) ->
                toast(if (gone.isEmpty()) "Nothing could be cleaned." else "Freed ${Fmt.size(freed)}")
            }.onFailure { toast(it.message ?: "Couldn't clean junk files.") }
            store.changed()
            start(ctx, store, toast)
        }
    }

    /**
     * Moves files to Recently Deleted. Only paths on this storage are touched, the copy kept from each duplicate set
     * never is, and an extra copy is only removed while its kept copy is still there, unchanged.
     */
    fun trash(store: FileStore, paths: Collection<String>, toast: (String) -> Unit, after: () -> Unit = {}) {
        if (busy) return
        val dups = reports[CleanKind.Duplicates]?.groups.orEmpty()
        val keep = dups.map { it.keep.path }.toSet()
        val known = reports.values.flatMap { r -> if (r.kind == CleanKind.Duplicates) r.groups.flatMap { it.files } else r.files }
            .associateBy { it.path }
        val wanted = paths.filter { CleanRules.inside(volume, it) && it !in keep }.distinct()
        if (wanted.isEmpty()) return
        busy = true
        scope.launch {
            try {
                val safe = withContext(Dispatchers.IO) {
                    wanted.filter { p ->
                        val f = File(p)
                        val scanned = known[p]
                        if (!f.isFile || scanned == null || f.length() != scanned.size) return@filter false
                        val group = dups.firstOrNull { g -> g.files.any { it.path == p } }
                        group == null || File(group.keep.path).let { it.isFile && it.length() == group.keep.size }
                    }
                }
                if (safe.isEmpty()) {
                    toast("These files have changed since the scan. Scan again.")
                    return@launch
                }
                val r = store.trash(safe)
                val gone = withContext(Dispatchers.IO) { safe.filter { !File(it).exists() }.toSet() }
                prune(gone)
                r.onSuccess { n ->
                    val main = volume.trimEnd('/') == store.root.trimEnd('/')
                    toast(
                        when {
                            !main -> "Deleted ${Fmt.items(n)}"
                            n == 1 -> "Moved to Recently Deleted"
                            else -> "$n items moved to Recently Deleted"
                        },
                    )
                    after()
                }.onFailure { toast(it.message ?: "Couldn't delete some files.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast(e.message ?: "Couldn't delete these files.")
            } finally {
                busy = false
            }
        }
    }
}

object CleanModels {
    private val map = HashMap<String, CleanModel>()
    fun of(volume: String): CleanModel = map.getOrPut(volume) { CleanModel(volume) }
}

// ---------- Look ----------

private class KindLook(val title: String, val explain: String, val button: String, val icon: ImageVector, val tint: Color)

private fun CleanKind.look(): KindLook = when (this) {
    CleanKind.Junk -> KindLook("Junk files", "Temporary files, thumbnail caches, empty folders and old trash leftovers.", "Clean", IosIcons.Trash, Color(0xFFFF9500))
    CleanKind.Duplicates -> KindLook("Duplicate files", "Identical copies of the same file. The best copy is always kept.", "Select duplicates", IosIcons.Duplicate, Color(0xFFAF52DE))
    CleanKind.Large -> KindLook("Large files", "Files of 100 MB or more. See if you still need them.", "Select files", IosIcons.Doc, Color(0xFFFF3B30))
    CleanKind.Screenshots -> KindLook("Old screenshots", "Screenshots taken more than 30 days ago.", "Select screenshots", IosIcons.Screenshot, Color(0xFF30B0C7))
    CleanKind.Downloads -> KindLook("Downloaded files", "Files downloaded more than 60 days ago.", "Select files", IosIcons.Download, Color(0xFF007AFF))
    CleanKind.Installers -> KindLook("App installers", "Install files for apps. Once an app is installed you rarely need them.", "Select files", IosIcons.Package, Color(0xFF34C759))
    CleanKind.Messaging -> KindLook("WhatsApp & Telegram media", "Photos, videos and files sent or received more than 90 days ago.", "Select files", IosIcons.Photo, Color(0xFF25D366))
}

private fun countText(r: CleanReport): String = when (r.kind) {
    CleanKind.Duplicates -> "${r.count} extra ${if (r.count == 1) "copy" else "copies"} in ${r.groups.size} ${if (r.groups.size == 1) "set" else "sets"}"
    CleanKind.Junk -> Fmt.items(r.count)
    else -> if (r.count == 1) "1 file" else "${r.count} files"
}

@Composable
private fun cardColor(): Color {
    val c = LocalIos.current
    return if (c.dark) c.card else Color.White
}

@Composable
private fun AccentButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, height: androidx.compose.ui.unit.Dp = 40.dp, onClick: () -> Unit) {
    val a = systemAccent()
    Box(
        modifier.height(height).clip(CircleShape).background(if (enabled) a else a.copy(alpha = 0.35f))
            .tap(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CheckCircle(selected: Boolean, modifier: Modifier = Modifier, onImage: Boolean = false) {
    val c = LocalIos.current
    val a = systemAccent()
    if (selected) {
        Box(modifier.size(24.dp).clip(CircleShape).background(a).border(1.5.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Icon(IosIcons.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
    } else {
        Box(
            modifier.size(24.dp).clip(CircleShape).background(if (onImage) Color(0x55000000) else Color.Transparent)
                .border(1.5.dp, if (onImage) Color.White else c.tertiary, CircleShape),
        )
    }
}

@Composable
private fun shimmerAlpha(): Float {
    val t = rememberInfiniteTransition(label = "shimmer")
    val a by t.animateFloat(0.35f, 0.9f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a")
    return a
}

private fun volumeTitle(store: FileStore, volume: String): String =
    if (volume.trimEnd('/') == store.root.trimEnd('/')) "Internal Storage"
    else runCatching { store.volumes().firstOrNull { it.path == volume }?.title }.getOrNull() ?: File(volume).name

// ---------- Yeet tab ----------

/** Bytes per kind of file on each storage (by its folder path), from the last category scan. */
private var storageByVolume by mutableStateOf<Map<String, Map<FileCategory, Long>>>(emptyMap())

/** The storage the suggestions are for; the phone unless you pick an SD card or USB drive. */
private var yeetVolume by mutableStateOf<String?>(null)

/** Scans older than this are redone when the tab is opened again. */
private const val RescanAfter = 5L * 60 * 1000

/**
 * The Yeet tab, like Google Files' Clean: a card for each storage (tap one to pick it), then clean-up suggestions
 * for the picked storage.
 */
@Composable
fun YeetScreen() {
    val app = LocalApp.current
    val store = LocalFileStore.current
    val c = LocalIos.current
    val ctx = LocalContext.current
    val volumes = remember(store.version) { runCatching { store.volumes() }.getOrDefault(emptyList()) }
    val volume = yeetVolume?.takeIf { p -> volumes.any { it.path == p } } ?: store.root
    val model = remember(volume) { CleanModels.of(volume) }
    val toast: (String) -> Unit = remember(app) { { m -> app.toast(m) } }
    LaunchedEffect(volume) {
        if (!model.scanning && model.cleaning == null && System.currentTimeMillis() - model.startedAt > RescanAfter) model.start(ctx, store, toast)
    }
    LaunchedEffect(store.version) {
        // What kind of files fill each storage, leaving Downloads out since it overlaps the rest.
        runCatching {
            val all = store.categories()
            val vols = store.volumes().map { it.path }.sortedByDescending { it.length }
            storageByVolume = withContext(Dispatchers.Default) {
                val m = HashMap<String, HashMap<FileCategory, Long>>()
                for ((cat, l) in all) {
                    if (cat == FileCategory.Downloads) continue
                    for (f in l) {
                        val v = vols.firstOrNull { f.path.startsWith("$it/") } ?: continue
                        val per = m.getOrPut(v) { HashMap() }
                        per[cat] = (per[cat] ?: 0L) + f.size
                    }
                }
                m
            }
        }
    }
    val reports = model.reports
    val visible = CleanKind.entries.filter { k -> reports[k]?.isEmpty == false }
    val allClean = !model.scanning && model.cleaning == null && visible.isEmpty()
    val freeable = remember(reports) {
        reports.values.flatMap { r -> if (r.kind == CleanKind.Duplicates) r.groups.flatMap { it.extras } else r.files }
            .distinctBy { it.path }.sumOf { it.size }
    }
    var confirmJunk by remember { mutableStateOf(false) }
    val state = rememberLazyListState()
    val scrolled by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize().background(if (c.dark) c.bg else c.grouped)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(bottom = TabBarSpace + 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "header") { LargeHeader("Yeet", "Free up space") }
            item(key = "storage") {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 4.dp)) {
                    volumes.forEach { v ->
                        StorageCard(
                            title = v.title,
                            path = v.path,
                            byKind = storageByVolume[v.path],
                            selected = volumes.size > 1 && v.path == volume,
                        ) { if (v.path != volume) yeetVolume = v.path }
                    }
                }
            }
            if (model.scanning || model.cleaning != null) item(key = "hero") {
                ScanHero(cleaning = model.cleaning)
            }
            item(key = "status") {
                Row(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Suggestions", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.label, modifier = Modifier.weight(1f))
                    if (model.scanning) {
                        CircularProgressIndicator(Modifier.size(14.dp), color = systemAccent(), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Checking…", fontSize = 15.sp, color = c.secondary)
                    } else if (freeable > 0) {
                        Text("Up to ${Fmt.size(freeable)}", fontSize = 15.sp, color = systemAccent(), fontWeight = FontWeight.Medium)
                    }
                }
            }
            if (model.truncated) item(key = "truncated") {
                Text(
                    "This storage has a very large number of files. Only part of it was checked.",
                    fontSize = 13.sp, color = c.secondary,
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            CleanKind.entries.forEach { kind ->
                val r = reports[kind]
                if (r == null && model.scanning) item(key = "wait_${kind.name}") { PlaceholderCard(kind) }
                else if (r != null && !r.isEmpty) item(key = "card_${kind.name}") {
                    SuggestionCard(r, enabled = model.cleaning == null && !model.busy) {
                        if (kind == CleanKind.Junk) confirmJunk = true
                        else app.push(Route.CleanReview(volume, kind))
                    }
                }
            }
            if (allClean) item(key = "clean") { AllCleanState(volume.trimEnd('/') == store.root.trimEnd('/')) }
        }
        ScreenTopBar("Yeet", scrolled, null) {
            GlassPill("Sweep", enabled = !model.scanning && model.cleaning == null) { model.start(ctx, store, toast) }
        }
        val junk = reports[CleanKind.Junk]
        if (confirmJunk && junk != null && !junk.isEmpty) {
            JunkDialog(junk, onDismiss = { confirmJunk = false }) {
                confirmJunk = false
                model.cleanJunk(ctx, store, toast)
            }
        }
        model.cleaning?.let { (d, t) -> CleaningDialog(d, t) }
    }
}

/**
 * One storage: used space with a bar split by kind of file. The arrow collapses or expands its legend (remembered).
 * The storage the suggestions are for is outlined in the accent colour.
 */
@Composable
private fun StorageCard(title: String, path: String, byKind: Map<FileCategory, Long>?, selected: Boolean, onSelect: () -> Unit) {
    val store = LocalFileStore.current
    val c = LocalIos.current
    val ctx = LocalContext.current
    val accent = systemAccent()
    val prefs = remember { ctx.getSharedPreferences("home_cache", Context.MODE_PRIVATE) }
    val key = "storageOpen_" + path.hashCode()
    var open by remember(path) { mutableStateOf(prefs.getBoolean(key, true)) }
    val total = remember(store.version, path) { store.totalSpace(path) }
    val free = remember(store.version, path) { store.freeSpace(path) }
    if (total <= 0L) return
    val used = (total - free).coerceAtLeast(0L)
    val kinds = listOf(FileCategory.Images, FileCategory.Videos, FileCategory.Audio, FileCategory.Documents, FileCategory.Apps, FileCategory.Archives)
    val parts = kinds.map { k -> Triple(k.label, Color(k.argb), byKind?.get(k) ?: 0L) }
    val known = parts.sumOf { it.third }.coerceAtMost(used)
    // Drives the phone hasn't indexed have no breakdown: show them simply as used space.
    val rest = Triple(if (known > 0L) "Other" else "Used", Color(0xFF8E8E93), (used - known).coerceAtLeast(0L))
    val segments = (parts + rest).filter { it.third > 0L }
    val track = if (c.dark) Color(0xFF3A3A3C) else Color(0xFFE5E5EA)
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 90f else 0f, label = "chev")
    val shape = RoundedCornerShape(16.dp)
    val gap = cardColor()
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
            .clip(shape).background(gap)
            .border(if (selected) 2.dp else 0.dp, if (selected) accent else Color.Transparent, shape)
            .tap(onClick = onSelect).padding(16.dp)
            .animateContentSize(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${Fmt.size(free)} free · ${Fmt.size(used)} of ${Fmt.size(total)} used",
                    fontSize = 13.sp, color = c.secondary, modifier = Modifier.padding(top = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(34.dp).clip(CircleShape).tap {
                    open = !open
                    prefs.edit().putBoolean(key, open).apply()
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    IosIcons.ChevronRight, if (open) "Collapse" else "Expand", tint = c.secondary,
                    modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = turn },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Canvas(Modifier.fillMaxWidth().height(if (open) 14.dp else 8.dp).clip(RoundedCornerShape(7.dp))) {
            drawRect(track)
            var x = 0f
            for ((_, col, bytes) in segments) {
                val w = size.width * bytes.toFloat() / total
                drawRect(col, topLeft = Offset(x, 0f), size = Size(w, size.height))
                x += w
                drawRect(gap, topLeft = Offset(x - 1f, 0f), size = Size(1.5f, size.height))
            }
        }
        if (open) {
            Spacer(Modifier.height(12.dp))
            val legend = segments + Triple("Free", track, free)
            legend.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    row.forEach { (label, col, bytes) ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(col))
                            Spacer(Modifier.width(8.dp))
                            Text(label, fontSize = 14.sp, color = c.label, modifier = Modifier.weight(1f), maxLines = 1)
                            Text(Fmt.size(bytes), fontSize = 14.sp, color = c.secondary, modifier = Modifier.padding(end = 12.dp))
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun KindIcon(look: KindLook) {
    Box(Modifier.size(42.dp).clip(CircleShape).background(look.tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        Icon(look.icon, null, tint = look.tint, modifier = Modifier.size(23.dp))
    }
}

@Composable
private fun SuggestionCard(r: CleanReport, enabled: Boolean, onAction: () -> Unit) {
    val c = LocalIos.current
    val look = r.kind.look()
    val previews = remember(r) {
        when (r.kind) {
            CleanKind.Junk -> emptyList()
            CleanKind.Duplicates -> r.groups.take(4).map { it.keep }
            else -> r.files.take(4)
        }
    }
    Column(
        Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)).background(cardColor()).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            KindIcon(look)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(look.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(look.explain, fontSize = 13.sp, color = c.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.sp)
            }
        }
        if (previews.isNotEmpty()) {
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                previews.forEach { f ->
                    Box(
                        Modifier.size(60.dp).clip(RoundedCornerShape(10.dp)).background(if (c.dark) Color(0xFF2C2C2E) else c.grouped),
                        contentAlignment = Alignment.Center,
                    ) { FileIcon(f.toItem(), Modifier.size(54.dp), px = 160) }
                }
            }
        }
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(Fmt.size(r.bytes), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = c.label, maxLines = 1)
                Text(countText(r), fontSize = 13.sp, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            AccentButton(look.button, enabled = enabled, onClick = onAction)
        }
    }
}

@Composable
private fun PlaceholderCard(kind: CleanKind) {
    val c = LocalIos.current
    val look = kind.look()
    val alpha = shimmerAlpha()
    val bar = if (c.dark) Color(0xFF3A3A3C) else Color(0xFFE5E5EA)
    Column(
        Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)).background(cardColor()).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            KindIcon(look)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(look.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, maxLines = 1)
                Text(look.explain, fontSize = 13.sp, color = c.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 17.sp)
            }
        }
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Box(Modifier.width(90.dp).height(20.dp).clip(RoundedCornerShape(6.dp)).background(bar.copy(alpha = alpha)))
                Spacer(Modifier.height(6.dp))
                Box(Modifier.width(60.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(bar.copy(alpha = alpha)))
            }
            Box(Modifier.width(110.dp).height(40.dp).clip(CircleShape).background(bar.copy(alpha = alpha)))
        }
    }
}

@Composable
private fun AllCleanState(phone: Boolean) {
    val c = LocalIos.current
    val accent = systemAccent()
    Column(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(IosIcons.Check, null, tint = accent, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(if (phone) "Your phone is clean" else "This storage is clean", style = IosType.title2, color = c.label, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text("There's nothing to clean up right now. Check back later.", fontSize = 15.sp, color = c.secondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun JunkDialog(r: CleanReport, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val c = LocalIos.current
    val byType = remember(r) { r.files.groupBy { it.junk ?: JunkType.TempFile }.toSortedMap(compareBy { it.ordinal }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text("Clean ${Fmt.size(r.bytes)} of junk?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = {
            Column {
                byType.forEach { (t, l) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.label, fontSize = 15.sp, color = c.label)
                            Text(Fmt.items(l.size), fontSize = 12.sp, color = c.secondary)
                        }
                        Text(Fmt.size(l.sumOf { it.size }), fontSize = 15.sp, color = c.secondary)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Junk files are deleted permanently and can't be recovered.", fontSize = 13.sp, color = c.secondary)
            }
        },
        confirmButton = {
            Text("Clean", color = systemAccent(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tap(onClick = onConfirm).padding(10.dp))
        },
        dismissButton = {
            Text("Cancel", color = c.label, fontSize = 17.sp, modifier = Modifier.tap(onClick = onDismiss).padding(10.dp))
        },
    )
}

@Composable
private fun CleaningDialog(done: Int, total: Int) {
    val c = LocalIos.current
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFF2F2F7),
        shape = RoundedCornerShape(16.dp),
        title = { Text("Cleaning…", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = {
            Column {
                LinearProgressIndicator(
                    progress = { if (total > 0) done.toFloat() / total else 0f },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = systemAccent(),
                    trackColor = if (c.dark) Color(0xFF3A3A3C) else Color(0xFFE5E5EA),
                )
                Spacer(Modifier.height(10.dp))
                Text("$done of $total", fontSize = 13.sp, color = c.secondary)
            }
        },
        confirmButton = {},
    )
}

// ---------- Review lists ----------

private enum class ReviewSort(val label: String) { Size("Size"), Date("Date"), Name("Name") }

/** The list behind a card: pick files and move them to Recently Deleted. */
@Composable
fun CleanReviewScreen(volume: String, kind: CleanKind) {
    if (kind == CleanKind.Duplicates) DuplicatesReview(volume) else FilesReview(volume, kind)
}

private fun deleteMessage(store: FileStore, volume: String): String =
    if (volume.trimEnd('/') == store.root.trimEnd('/')) "They'll be moved to Recently Deleted, where you can recover them for 30 days."
    else "Files on this storage can't be moved to Recently Deleted, so they'll be deleted permanently."

@Composable
private fun FilesReview(volume: String, kind: CleanKind) {
    val app = LocalApp.current
    val store = LocalFileStore.current
    val c = LocalIos.current
    val model = remember(volume) { CleanModels.of(volume) }
    val look = kind.look()
    val report = model.reports[kind]
    var sort by remember { mutableStateOf(ReviewSort.Size) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    val files = remember(report, sort) {
        val l = report?.files.orEmpty()
        when (sort) {
            ReviewSort.Size -> l.sortedByDescending { it.size }
            ReviewSort.Date -> l.sortedBy { it.modified }
            ReviewSort.Name -> l.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }
    val present = remember(files) { files.map { it.path }.toHashSet() }
    val chosen = remember(selected, present) { selected.filter { it in present } }
    val chosenBytes = remember(chosen, files) { val s = chosen.toHashSet(); files.filter { it.path in s }.sumOf { it.size } }
    val allSelected = files.isNotEmpty() && chosen.size == files.size
    val state = rememberLazyListState()
    val scrolled by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize().background(if (c.dark) c.bg else c.grouped)) {
        val order = remember(files) { files.map { it.path } }
        LazyColumn(
            Modifier.fillMaxSize().dragToSelect(state, order, { it in selected }) { selected = it(selected) },
            state = state,
            contentPadding = PaddingValues(bottom = 130.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "header") {
                LargeHeader(look.title, if (report == null) "Scanning…" else "${countText(report)} · ${Fmt.size(report.bytes)}")
            }
            item(key = "note") {
                Text(
                    look.explain, fontSize = 13.sp, color = c.secondary,
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                )
            }
            itemsIndexed(files, key = { _, f -> f.path }) { i, f ->
                ReviewRow(f, f.path in selected, first = i == 0, last = i == files.lastIndex, onOpen = { app.open(f.toItem()) }) {
                    selected = if (f.path in selected) selected - f.path else selected + f.path
                }
            }
            if (report != null && files.isEmpty()) item(key = "empty") {
                Text(
                    "Nothing left to review.", fontSize = 15.sp, color = c.secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
        ScreenTopBar(look.title, scrolled, onBack = backUnlessRoot { app.pop() }) {
            GlassPill(if (allSelected) "Deselect All" else "Select All", enabled = files.isNotEmpty()) {
                selected = if (allSelected) emptySet() else present.toSet()
            }
            Box {
                GlassCircle(IosIcons.Sort) { sortOpen = true }
                IosMenu(sortOpen, { sortOpen = false }, ReviewSort.entries.map { s ->
                    MenuAction(s.label, null, checked = sort == s) { sort = s }
                })
            }
        }
        DeleteBar(chosen.size, chosenBytes, enabled = !model.busy, modifier = Modifier.align(Alignment.BottomCenter)) { confirm = true }
        if (confirm) ConfirmDialog(
            title = "Delete ${Fmt.items(chosen.size)}?",
            message = "${Fmt.size(chosenBytes)}. ${deleteMessage(store, volume)}",
            confirm = "Delete",
            onDismiss = { confirm = false },
        ) {
            confirm = false
            val paths = chosen.toList()
            model.trash(store, paths, { app.toast(it) }) { selected = selected - paths.toSet() }
        }
    }
}

@Composable
private fun ReviewRow(f: CleanFile, selected: Boolean, first: Boolean, last: Boolean, onOpen: () -> Unit, onToggle: () -> Unit) {
    val c = LocalIos.current
    val shape = RoundedCornerShape(
        topStart = if (first) 12.dp else 0.dp, topEnd = if (first) 12.dp else 0.dp,
        bottomStart = if (last) 12.dp else 0.dp, bottomEnd = if (last) 12.dp else 0.dp,
    )
    Column(Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp).fillMaxWidth().clip(shape).background(cardColor())) {
        Row(
            Modifier.fillMaxWidth().combinedTap(onToggle, onOpen).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckCircle(selected)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.size(46.dp).tap(onClick = onOpen), contentAlignment = Alignment.Center) {
                FileIcon(f.toItem(), Modifier.size(46.dp), px = 160)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, fontSize = 16.sp, color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${Fmt.size(f.size)} · ${Fmt.date(f.modified)} · ${f.folder}", fontSize = 13.sp, color = c.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!last) Box(Modifier.padding(start = 108.dp).fillMaxWidth().height(0.5.dp).background(c.separator))
    }
}

@Composable
private fun DeleteBar(n: Int, bytes: Long, enabled: Boolean, modifier: Modifier, onDelete: () -> Unit) {
    val c = LocalIos.current
    val fade = if (c.dark) Color.Black else c.grouped
    Box(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, fade.copy(alpha = 0.85f), fade)))
            .blockTouches()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        AccentButton(
            if (n == 0) "Select items to delete" else "Delete ${Fmt.items(n)} · ${Fmt.size(bytes)}",
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            enabled = enabled && n > 0,
            height = 50.dp,
            onClick = onDelete,
        )
    }
}

/** Duplicate sets, like Photos: the copy that stays is marked Keep, the extra copies start selected. */
@Composable
private fun DuplicatesReview(volume: String) {
    val app = LocalApp.current
    val store = LocalFileStore.current
    val c = LocalIos.current
    val model = remember(volume) { CleanModels.of(volume) }
    val report = model.reports[CleanKind.Duplicates]
    val groups = report?.groups.orEmpty()
    // Everything extra is selected unless you untick it, so later changes keep your choices.
    var unticked by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val extras = remember(groups) { groups.flatMap { it.extras } }
    val chosen = remember(extras, unticked) { extras.filter { it.path !in unticked } }
    val chosenBytes = chosen.sumOf { it.size }
    val allSelected = extras.isNotEmpty() && chosen.size == extras.size
    val state = rememberLazyListState()
    val scrolled by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize().background(c.bg)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "header") {
                LargeHeader("Duplicate Files", if (report == null) "Scanning…" else "${countText(report)} · ${Fmt.size(report.bytes)}")
            }
            if (groups.isNotEmpty()) item(key = "top") {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        "The copy marked Keep always stays. Selected copies move to Recently Deleted.",
                        fontSize = 13.sp, color = c.secondary, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
                    )
                    AccentButton(
                        if (chosen.isEmpty()) "Delete Selected" else "Delete Selected (${chosen.size}, ${Fmt.size(chosenBytes)})",
                        modifier = Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty() && !model.busy, height = 46.dp,
                    ) { confirm = true }
                }
            }
            items(groups, key = { g -> g.keep.path }) { g ->
                DupGroupRow(
                    g, unticked,
                    enabled = !model.busy,
                    onToggle = { p -> unticked = if (p in unticked) unticked - p else unticked + p },
                    onOpen = { f -> app.open(f.toItem()) },
                ) {
                    model.trash(store, g.extras.map { it.path }, { app.toast(it) })
                }
            }
            if (report != null && groups.isEmpty()) item(key = "empty") {
                Text(
                    "No duplicates left.", fontSize = 15.sp, color = c.secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
        ScreenTopBar("Duplicate Files", scrolled, onBack = backUnlessRoot { app.pop() }) {
            GlassPill(if (allSelected) "Deselect All" else "Select All", enabled = extras.isNotEmpty()) {
                unticked = if (allSelected) extras.map { it.path }.toSet() else emptySet()
            }
        }
        if (confirm) ConfirmDialog(
            title = "Delete ${Fmt.items(chosen.size)}?",
            message = "${Fmt.size(chosenBytes)}. The copy marked Keep in each set stays. ${deleteMessage(store, volume)}",
            confirm = "Delete",
            onDismiss = { confirm = false },
        ) {
            confirm = false
            model.trash(store, chosen.map { it.path }, { app.toast(it) })
        }
    }
}

@Composable
private fun DupGroupRow(
    g: DupGroup,
    unticked: Set<String>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onOpen: (CleanFile) -> Unit,
    onMerge: () -> Unit,
) {
    val c = LocalIos.current
    val accent = systemAccent()
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${g.files.size} Exact Copies", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label)
                Text(
                    "${Fmt.size(g.each)} each · ${g.keep.name}", fontSize = 13.sp, color = c.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            GlassPill("Merge", height = 36.dp, enabled = enabled, onClick = onMerge)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 10.dp),
        ) {
            items(g.files, key = { it.path }) { f ->
                val keep = f === g.keep
                val on = !keep && f.path !in unticked
                Column(Modifier.width(118.dp)) {
                    Box(
                        Modifier.size(118.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (c.dark) c.card else c.grouped)
                            .combinedTap({ if (keep) onOpen(f) else onToggle(f.path) }, { onOpen(f) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        FileIcon(f.toItem(), Modifier.size(110.dp), px = 300)
                        if (keep) Text(
                            "Keep", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                                .clip(CircleShape).background(accent).padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                        else CheckCircle(on, Modifier.align(Alignment.BottomEnd).padding(6.dp), onImage = true)
                    }
                    Text(
                        f.name, fontSize = 12.sp, color = c.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(f.folder, fontSize = 12.sp, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(Modifier.padding(start = 16.dp, top = 14.dp).fillMaxWidth().height(0.5.dp).background(c.separator))
    }
}

/**
 * Drag-to-select like the phone's Gallery: put a finger on the circles at the left and slide up or down;
 * every row passed over is ticked (or unticked, if the first one was ticked). Near the top or bottom the
 * list scrolls along. Taps still work as before.
 */
@Composable
fun Modifier.dragToSelect(
    state: androidx.compose.foundation.lazy.LazyListState,
    keys: List<String>,
    isSelected: (String) -> Boolean,
    update: (((Set<String>) -> Set<String>)) -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val keysNow by rememberUpdatedState(keys)
    val sel by rememberUpdatedState(isSelected)
    val upd by rememberUpdatedState(update)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val zone = with(density) { 72.dp.toPx() }
    return this.pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        fun keyAt(y: Float): String? =
            state.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key as? String
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            // Rows have a 16 dp margin; the circles sit in the first ~72 dp.
            if (down.position.x > zone) return@awaitEachGesture
            val startKey = keyAt(down.position.y)?.takeIf { it in keysNow } ?: return@awaitEachGesture
            val startIdx = keysNow.indexOf(startKey)
            val turnOn = !sel(startKey)
            var active = false
            var lastIdx = startIdx
            var y = down.position.y
            var auto: kotlinx.coroutines.Job? = null
            fun apply(toIdx: Int) {
                val lo = minOf(startIdx, toIdx); val hi = maxOf(startIdx, toIdx)
                val oldLo = minOf(startIdx, lastIdx); val oldHi = maxOf(startIdx, lastIdx)
                upd { cur ->
                    val out = cur.toMutableSet()
                    // Rows the finger left go back to how they were before the drag reached them.
                    for (i in oldLo..oldHi) if (i !in lo..hi) { val k = keysNow.getOrNull(i) ?: continue; if (turnOn) out -= k else out += k }
                    for (i in lo..hi) { val k = keysNow.getOrNull(i) ?: continue; if (turnOn) out += k else out -= k }
                    out
                }
                lastIdx = toIdx
            }
            while (true) {
                val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed) break
                y = ch.position.y
                if (!active && kotlin.math.abs(ch.position.y - down.position.y) > slop) {
                    active = true
                    apply(startIdx)
                    auto = scope.launch {
                        while (true) {
                            val h = size.height.toFloat()
                            val edge = 90f
                            val d = when { y < edge -> -(edge - y) / 3f; y > h - edge -> (y - (h - edge)) / 3f; else -> 0f }
                            if (d != 0f) {
                                state.scrollBy(d)
                                keyAt(y)?.let { k -> keysNow.indexOf(k).takeIf { it >= 0 && it != lastIdx }?.let { apply(it) } }
                            }
                            kotlinx.coroutines.delay(16)
                        }
                    }
                }
                if (active) {
                    ch.consume()
                    keyAt(y)?.let { k -> keysNow.indexOf(k).takeIf { it >= 0 && it != lastIdx }?.let { apply(it) } }
                }
            }
            auto?.cancel()
        }
    }
}

/**
 * The scanning animation: a grid of little files with a glowing scan beam sliding up and down over them;
 * each file lights up as the beam passes, with a live count underneath. While junk is cleaned, the files
 * drop out one by one as the bar fills.
 */
@Composable
private fun ScanHero(cleaning: Pair<Int, Int>?) {
    val c = LocalIos.current
    val accent = systemAccent()
    var t by remember { mutableStateOf(0f) }
    var seen by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now -> t = (now - start) / 1_000_000_000f }
            seen = com.files.shatheitguy.data.CleanScanner.seen
        }
    }
    val progress = cleaning?.let { (d, n) -> if (n > 0) d.toFloat() / n else 0f }
    val tile = if (c.dark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val fold = if (c.dark) Color(0xFF3A3A3C) else Color(0xFFD1D1D6)
    Column(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(16.dp)).background(cardColor()).padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val sweep = remember { SweepScene() }
        androidx.compose.foundation.Canvas(Modifier.size(width = 260.dp, height = 150.dp)) {
            sweep.draw(this, t, accent, fold, tile)
        }
        Spacer(Modifier.height(14.dp))
        if (progress != null) {
            Box(Modifier.width(230.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(tile)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(accent))
            }
            Spacer(Modifier.height(10.dp))
        }
        val dots = ".".repeat(1 + (t * 2.5f).toInt() % 3)
        Text(
            (if (progress != null) "Yeeting the junk" else "Scanning your files") + dots,
            fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.label,
        )
        Text(
            if (progress != null) "${(progress * 100).toInt()}% done"
            else "${java.text.NumberFormat.getIntegerInstance().format(seen)} files checked",
            fontSize = 13.sp, color = c.secondary, modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * A little broom sweeping along a floor: it swishes back and forth, tilting into each stroke, and knocks
 * the small files and dust in its path flying; they tumble, fade with a sparkle and new ones drop in.
 */
private class SweepScene {
    private class Bit(var x: Float, var y: Float, var vx: Float = 0f, var vy: Float = 0f, var rot: Float = 0f, var spin: Float = 0f,
                      var flying: Boolean = false, var life: Float = 1f, val file: Boolean, var wait: Float = 0f)
    private val rnd = java.util.Random(7)
    private val bits = ArrayList<Bit>()
    private var lastT = -1f
    private var lastX = 0f

    fun draw(ds: androidx.compose.ui.graphics.drawscope.DrawScope, t: Float, accent: Color, line: Color, tile: Color) = with(ds) {
        val w = size.width; val h = size.height
        val floor = h - 14.dp.toPx()
        val dt = if (lastT < 0f) 0f else (t - lastT).coerceIn(0f, 0.05f)
        lastT = t
        if (bits.isEmpty()) repeat(12) { k -> bits += Bit(w * (0.08f + 0.84f * rnd.nextFloat()), floor, file = k % 3 != 0) }
        // Broom: eases from side to side, leaning into the stroke.
        val sway = kotlin.math.sin(t * 2.2f)
        val bx = w / 2f + sway * w * 0.36f
        val vel = if (dt > 0f) (bx - lastX) / dt else 0f
        lastX = bx
        val lean = (kotlin.math.cos(t * 2.2f) * 22f)
        // Floor line.
        drawLine(line.copy(alpha = 0.6f), androidx.compose.ui.geometry.Offset(0f, floor + 1.dp.toPx()), androidx.compose.ui.geometry.Offset(w, floor + 1.dp.toPx()), 1.dp.toPx())
        // Files and dust: hit by the bristles, they fly off in the stroke's direction.
        val reach = 24.dp.toPx()
        for (b in bits) {
            if (b.wait > 0f) { b.wait -= dt; if (b.wait <= 0f) { b.x = w * (0.08f + 0.84f * rnd.nextFloat()); b.y = floor; b.life = 1f; b.flying = false; b.rot = 0f } else continue }
            if (!b.flying && kotlin.math.abs(b.x - bx) < reach && kotlin.math.abs(vel) > 40f) {
                b.flying = true
                val dir = if (vel > 0) 1f else -1f
                b.vx = dir * (140f + rnd.nextFloat() * 160f) * density
                b.vy = -(120f + rnd.nextFloat() * 140f) * density
                b.spin = dir * (200f + rnd.nextFloat() * 300f)
            }
            if (b.flying) {
                b.vy += 900f * density * dt
                b.x += b.vx * dt; b.y += b.vy * dt; b.rot += b.spin * dt
                b.life -= dt * 1.4f
                if (b.y > floor) { b.y = floor; b.vy *= -0.35f; b.vx *= 0.6f }
                if (b.life <= 0f || b.x < -20f || b.x > w + 20f) { b.wait = 0.4f + rnd.nextFloat() * 1.2f; continue }
            }
            val a = b.life.coerceIn(0f, 1f)
            if (b.file) {
                val fw = 9.dp.toPx(); val fh = 12.dp.toPx()
                rotate(b.rot, androidx.compose.ui.geometry.Offset(b.x, b.y - fh / 2)) {
                    drawRoundRect(androidx.compose.ui.graphics.lerp(tile, line, 0.6f).copy(alpha = a),
                        androidx.compose.ui.geometry.Offset(b.x - fw / 2, b.y - fh), androidx.compose.ui.geometry.Size(fw, fh),
                        androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                    drawLine(tile.copy(alpha = a), androidx.compose.ui.geometry.Offset(b.x - fw * 0.25f, b.y - fh * 0.45f), androidx.compose.ui.geometry.Offset(b.x + fw * 0.25f, b.y - fh * 0.45f), 1.2.dp.toPx())
                }
            } else {
                drawCircle(line.copy(alpha = 0.8f * a), 2.2.dp.toPx(), androidx.compose.ui.geometry.Offset(b.x, b.y - 2.dp.toPx()))
            }
            // A sparkle as it fades away.
            if (b.flying && b.life < 0.5f) {
                val sp = 4.dp.toPx() * (1f - b.life)
                val c0 = androidx.compose.ui.geometry.Offset(b.x, b.y - 10.dp.toPx())
                drawLine(accent.copy(alpha = b.life * 2f), c0.copy(x = c0.x - sp), c0.copy(x = c0.x + sp), 1.5.dp.toPx())
                drawLine(accent.copy(alpha = b.life * 2f), c0.copy(y = c0.y - sp), c0.copy(y = c0.y + sp), 1.5.dp.toPx())
            }
        }
        // The broom itself: handle leaning from the bristles.
        val pivot = androidx.compose.ui.geometry.Offset(bx, floor - 18.dp.toPx())
        rotate(lean, androidx.compose.ui.geometry.Offset(bx, floor)) {
            val handleTop = androidx.compose.ui.geometry.Offset(bx, floor - 110.dp.toPx())
            drawLine(androidx.compose.ui.graphics.lerp(line, accent, 0.35f), handleTop, pivot, 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            // Binding.
            drawRoundRect(accent, androidx.compose.ui.geometry.Offset(bx - 9.dp.toPx(), pivot.y - 3.dp.toPx()), androidx.compose.ui.geometry.Size(18.dp.toPx(), 7.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            // Bristles: a flared fan.
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(bx - 9.dp.toPx(), pivot.y + 4.dp.toPx())
                lineTo(bx + 9.dp.toPx(), pivot.y + 4.dp.toPx())
                lineTo(bx + 20.dp.toPx(), floor)
                lineTo(bx - 20.dp.toPx(), floor)
                close()
            }
            drawPath(path, accent.copy(alpha = 0.85f))
            for (k in -3..3) {
                drawLine(Color.Black.copy(alpha = 0.18f), androidx.compose.ui.geometry.Offset(bx + k * 2.5f.dp.toPx(), pivot.y + 5.dp.toPx()),
                    androidx.compose.ui.geometry.Offset(bx + k * 5.5f.dp.toPx(), floor - 1.dp.toPx()), 1.dp.toPx())
            }
        }
        // A little dust puff behind the broom while it moves.
        val puff = (kotlin.math.abs(vel) / (w * 2f)).coerceIn(0f, 1f)
        for (k in 0 until 3) {
            val off = (if (vel > 0) -1f else 1f) * (16.dp.toPx() + k * 7.dp.toPx())
            drawCircle(line.copy(alpha = 0.25f * puff * (1f - k / 3f)), (4f + k * 2f).dp.toPx(), androidx.compose.ui.geometry.Offset(bx + off, floor - 4.dp.toPx() - k * 2.dp.toPx()))
        }
    }
}
