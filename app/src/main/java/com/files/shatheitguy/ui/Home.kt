package com.files.shatheitguy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.files.shatheitguy.data.FileCategory
import com.files.shatheitguy.data.FileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Files found by the last category scan, shared by Home and the category screens. */
private var lastCategories by mutableStateOf<Map<FileCategory, List<FileItem>>?>(null)

@Composable
private fun rememberCategories(): Map<FileCategory, List<FileItem>>? {
    val store = LocalFileStore.current
    LaunchedEffect(store.version) { lastCategories = store.categories() }
    return lastCategories
}

/**
 * What Home showed last time, kept on disk so it appears straight away when Files opens.
 * It is refreshed quietly in the background, so nothing waits on a scan.
 */
private object HomeCache {
    private var loaded = false
    var recents by mutableStateOf<List<FileItem>?>(null)
    var summary by mutableStateOf<Map<FileCategory, Pair<Int, Long>>?>(null)
    var downloads by mutableStateOf<Int?>(null)

    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("home_cache", android.content.Context.MODE_PRIVATE)

    fun load(ctx: android.content.Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val p = prefs(ctx)
            p.getString("recents", null)?.let { s ->
                val a = org.json.JSONArray(s)
                recents = List(a.length()) { i ->
                    val o = a.getJSONObject(i)
                    FileItem(o.getString("p"), o.getString("n"), false, o.getLong("s"), o.getLong("m"))
                }
            }
            p.getString("summary", null)?.let { s ->
                val o = org.json.JSONObject(s)
                summary = FileCategory.entries.filter { o.has(it.name) }.associateWith { cat ->
                    o.getJSONArray(cat.name).let { it.getInt(0) to it.getLong(1) }
                }
            }
            if (p.contains("downloads")) downloads = p.getInt("downloads", 0)
        }
    }

    fun save(ctx: android.content.Context) {
        runCatching {
            val a = org.json.JSONArray()
            recents.orEmpty().forEach { f ->
                a.put(org.json.JSONObject().put("p", f.path).put("n", f.name).put("s", f.size).put("m", f.modified))
            }
            val o = org.json.JSONObject()
            summary.orEmpty().forEach { (k, v) -> o.put(k.name, org.json.JSONArray().put(v.first).put(v.second)) }
            prefs(ctx).edit().putString("recents", a.toString()).putString("summary", o.toString())
                .putInt("downloads", downloads ?: 0).apply()
        }
    }
}

private fun FileCategory.icon(): ImageVector = when (this) {
    FileCategory.Downloads -> IosIcons.Download
    FileCategory.Images -> IosIcons.Photo
    FileCategory.Videos -> IosIcons.VideoCam
    FileCategory.Audio -> IosIcons.Music
    FileCategory.Documents -> IosIcons.Doc
    FileCategory.Apps -> IosIcons.Package
    FileCategory.Archives -> IosIcons.Zip
}

/** Home tab, like Google Files: recent files on top, then a category for each kind of file. */
@Composable
fun HomeScreen() {
    val store = LocalFileStore.current
    val app = LocalApp.current
    val c = LocalIos.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    remember { HomeCache.load(ctx) }
    val recents = HomeCache.recents
    val downloads = remember { "${store.root}/Download" }
    val downloadCount = HomeCache.downloads
    LaunchedEffect(store.version) {
        // Recent files first (quick), then the full category scan.
        HomeCache.recents = store.recents(20)
        HomeCache.downloads = withContext(Dispatchers.IO) { File(downloads).list()?.count { !it.startsWith(".") } }
        val all = store.categories()
        lastCategories = all
        HomeCache.summary = all.mapValues { (_, l) -> l.size to l.sumOf { it.size } }
        withContext(Dispatchers.IO) { HomeCache.save(ctx) }
    }
    val summary = HomeCache.summary
    val state = rememberLazyListState()
    val scrolled by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize().background(if (c.dark) c.bg else c.grouped)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(bottom = TabBarSpace + 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { LargeHeader("Home") }
            item {
                SectionTitle("Recent") {
                    Text(
                        "See All", fontSize = 17.sp, color = systemAccent(),
                        modifier = Modifier.tap { app.push(Route.Recents) }.padding(start = 8.dp),
                    )
                }
            }
            item {
                val list = recents
                when {
                    list == null -> Spacer(Modifier.height(150.dp))
                    list.isEmpty() -> Text(
                        "Files you open or change will appear here.", fontSize = 15.sp, color = c.secondary,
                        modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    else -> LazyRow(
                        Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(list, key = { it.path }) { f -> RecentTile(f) { app.open(f) } }
                    }
                }
            }
            item { SectionTitle("Categories") }
            item {
                val tiles = FileCategory.entries
                Column(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    tiles.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { cat ->
                                val sum = summary?.get(cat)
                                val detail = when {
                                    cat == FileCategory.Downloads -> downloadCount?.let { Fmt.items(it) } ?: ""
                                    sum == null -> ""
                                    else -> "${Fmt.items(sum.first)} · ${Fmt.size(sum.second)}"
                                }
                                CategoryTile(cat, detail, Modifier.weight(1f)) {
                                    if (cat == FileCategory.Downloads) app.push(Route.Folder(downloads))
                                    else app.push(Route.Category(cat))
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        ScreenTopBar("Home", scrolled, null)
    }
}

@Composable
private fun RecentTile(f: FileItem, onClick: () -> Unit) {
    val c = LocalIos.current
    Column(Modifier.width(96.dp).tap(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(96.dp).clip(RoundedCornerShape(14.dp)).background(if (c.dark) c.card else Color.White),
            contentAlignment = Alignment.Center,
        ) {
            FileIcon(f, Modifier.size(84.dp), px = 256)
        }
        Text(
            f.name, fontSize = 12.sp, color = c.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
            lineHeight = 15.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun CategoryTile(cat: FileCategory, detail: String, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalIos.current
    val tint = Color(cat.argb)
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(if (c.dark) c.card else Color.White)
            .tap(onClick = onClick).padding(14.dp),
    ) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(cat.icon(), null, tint = tint, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(cat.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label, maxLines = 1)
        Text(detail, fontSize = 13.sp, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** All the files of one kind, newest first. */
@Composable
fun CategoryScreen(cat: FileCategory) {
    val store = LocalFileStore.current
    val app = LocalApp.current
    val c = LocalIos.current
    val cats = rememberCategories()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("home_cache", android.content.Context.MODE_PRIVATE) }
    var sortBy by remember { mutableStateOf(com.files.shatheitguy.data.SortBy.entries.getOrElse(prefs.getInt("catSort", 2)) { com.files.shatheitguy.data.SortBy.Date }) }
    var ascending by remember { mutableStateOf(prefs.getBoolean("catAsc", false)) }
    val raw = cats?.get(cat) ?: emptyList()
    // Newest first unless you pick another order; tapping the chosen order again flips it.
    val list = remember(raw, sortBy, ascending) {
        val cmp: Comparator<FileItem> = when (sortBy) {
            com.files.shatheitguy.data.SortBy.Name -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            com.files.shatheitguy.data.SortBy.Kind -> compareBy<FileItem> { it.ext }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            com.files.shatheitguy.data.SortBy.Date -> compareBy { it.modified }
            com.files.shatheitguy.data.SortBy.Size -> compareBy { it.size }
        }
        raw.sortedWith(if (ascending) cmp else cmp.reversed())
    }
    fun pick(s: com.files.shatheitguy.data.SortBy) {
        if (s == sortBy) ascending = !ascending else { sortBy = s; ascending = s == com.files.shatheitguy.data.SortBy.Name || s == com.files.shatheitguy.data.SortBy.Kind }
        prefs.edit().putInt("catSort", sortBy.ordinal).putBoolean("catAsc", ascending).apply()
    }
    val grid = rememberLazyGridState()
    val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
    val footer = remember(list) { "${Fmt.items(list.size)}, ${Fmt.size(list.sumOf { it.size })}" }
    Box(Modifier.fillMaxSize().background(c.bg)) {
        FileCollection(list, store.listView, grid, footer = if (list.isNotEmpty()) footer else null) {
            item(span = { GridItemSpan(maxLineSpan) }) { LargeHeader(cat.label) }
        }
        if (cats != null && list.isEmpty()) EmptyState("No ${cat.label}", "Nothing of this kind on your phone yet.")
        ScreenTopBar(cat.label, scrolled, onBack = backUnlessRoot { app.pop() }, leading = if (app.selecting) ({ SelectAllPill(list) }) else null) {
            if (app.selecting) GlassPill("Done") { app.clearSelection() }
            else {
                GlassPill("Select", enabled = list.isNotEmpty()) { app.startSelecting() }
                CategoryMenu(sortBy, ascending, ::pick)
            }
        }
        if (app.selecting) SelectionBar(list, Modifier.align(Alignment.BottomCenter))
    }
}

/** View and sort options for a category list. */
@Composable
private fun CategoryMenu(sortBy: com.files.shatheitguy.data.SortBy, ascending: Boolean, onSort: (com.files.shatheitguy.data.SortBy) -> Unit) {
    val store = LocalFileStore.current
    val prefs = AppPrefs.get(androidx.compose.ui.platform.LocalContext.current)
    var open by remember { mutableStateOf(false) }
    Box {
        GlassCircle(IosIcons.More) { open = true }
        val actions = buildList {
            add(MenuAction("Icons", IosIcons.Grid, checked = !store.listView) { if (store.listView) store.toggleListView() })
            add(MenuAction("List", IosIcons.ListIcon, checked = store.listView) { if (!store.listView) store.toggleListView() })
            val aspect = prefs.flag(FilesPrefKeys.AspectThumbs, true)
            add(MenuAction("Aspect Ratio Thumbnails", IosIcons.Panorama, checked = aspect) { prefs.setFlag(FilesPrefKeys.AspectThumbs, !aspect) })
            listOf(com.files.shatheitguy.data.SortBy.Date, com.files.shatheitguy.data.SortBy.Name, com.files.shatheitguy.data.SortBy.Size, com.files.shatheitguy.data.SortBy.Kind)
                .forEachIndexed { i, s ->
                    val mark = if (sortBy == s) (if (ascending) "  ↑" else "  ↓") else ""
                    add(MenuAction(s.label + mark, IosIcons.Sort, divider = i == 0, checked = sortBy == s) { onSort(s) })
                }
        }
        IosMenu(open, { open = false }, actions)
    }
}
