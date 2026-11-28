package com.photos.files.ui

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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photos.files.data.FileCategory
import com.photos.files.data.FileItem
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
    var recents by remember { mutableStateOf<List<FileItem>?>(null) }
    LaunchedEffect(store.version) { recents = store.recents(20) }
    val cats = rememberCategories()
    val downloads = remember(store.version) { "${store.root}/Download" }
    var downloadCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(store.version) {
        downloadCount = withContext(Dispatchers.IO) { File(downloads).list()?.count { !it.startsWith(".") } }
    }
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
            item { SearchFieldStub { app.selectTab(FilesTab.Search) } }
            item {
                SectionTitle("Recent") {
                    Text(
                        "See All", fontSize = 17.sp, color = c.accent,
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
                                val files = cats?.get(cat)
                                val detail = when {
                                    cat == FileCategory.Downloads -> downloadCount?.let { Fmt.items(it) } ?: ""
                                    files == null -> ""
                                    else -> "${Fmt.items(files.size)} · ${Fmt.size(files.sumOf { it.size })}"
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
    val list = cats?.get(cat) ?: emptyList()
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
                ViewMenuButton(showSort = false, folder = null)
            }
        }
        if (app.selecting) SelectionBar(list, Modifier.align(Alignment.BottomCenter))
    }
}
