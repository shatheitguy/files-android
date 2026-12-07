package com.files.shatheitguy.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The suggestion cards on the Clean page, in the order they are shown. */
enum class CleanKind { Junk, Duplicates, Large, Screenshots, Downloads, Installers, Messaging }

/** Why something counts as junk. */
enum class JunkType(val label: String) {
    Thumbnails("Thumbnail caches"),
    TempFile("Temporary, log and backup files"),
    EmptyFolder("Empty folders"),
    TrashLeftover("Old trash leftovers"),
    AppCache("Files app cache"),
}

/** One file (or, for junk, possibly a folder) found by a clean scan. */
data class CleanFile(
    val path: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val isDir: Boolean = false,
    val junk: JunkType? = null,
) {
    /** The name of the folder it is in. */
    val folder: String get() = path.substringBeforeLast('/').substringAfterLast('/')
    fun toItem() = FileItem(path, name, isDir, size, modified)

    companion object {
        fun of(f: File, junk: JunkType? = null, size: Long = if (f.isDirectory) 0L else f.length()) =
            CleanFile(f.absolutePath.replace(File.separatorChar, '/'), f.name, size, f.lastModified(), f.isDirectory, junk)
    }
}

/** A set of identical files; the first one is the copy that is kept. */
data class DupGroup(val files: List<CleanFile>) {
    val keep: CleanFile get() = files.first()
    val extras: List<CleanFile> get() = files.drop(1)
    val each: Long get() = files.first().size
    val wasted: Long get() = each * (files.size - 1)
}

class CleanReport(val kind: CleanKind, val files: List<CleanFile>, val groups: List<DupGroup> = emptyList()) {
    /** Space that can be freed: for duplicates only the extra copies count. */
    val bytes: Long = if (kind == CleanKind.Duplicates) groups.sumOf { it.wasted } else files.sumOf { it.size }
    val count: Int = if (kind == CleanKind.Duplicates) groups.sumOf { it.files.size - 1 } else files.size
    val isEmpty: Boolean get() = if (kind == CleanKind.Duplicates) groups.isEmpty() else files.isEmpty()

    /** The same report without [gone] (paths that were deleted). Duplicate groups left with one file disappear. */
    fun without(gone: Set<String>): CleanReport =
        if (kind == CleanKind.Duplicates) CleanReport(kind, emptyList(), groups.map { g -> DupGroup(g.files.filter { it.path !in gone }) }.filter { it.files.size > 1 })
        else CleanReport(kind, files.filter { it.path !in gone })
}

/** The rules behind each card. Plain Kotlin, so it can be unit tested. */
object CleanRules {
    const val DAY = 24L * 3600 * 1000
    const val LargeSize = 100L * 1000 * 1000
    const val MinDupSize = 1024L
    const val TrashDays = 30
    const val ScreenshotDays = 30
    const val DownloadDays = 60
    const val MessagingDays = 90

    /** The app's own Recently Deleted folder: never junk. */
    const val OwnTrash = ".Trash-Files"

    private val junkExt = setOf("tmp", "log", "bak")
    private val installerExt = setOf("apk", "apks", "xapk", "apkm")

    /** Folder names that stay even when empty, wherever they are. */
    private val keepNames = setOf("camera", "screenshots", "screen recordings")

    /** Top-level folders that stay even when empty. */
    private val standardDirs = setOf(
        "alarms", "android", "audiobooks", "dcim", "documents", "download", "downloads", "movies", "music",
        "notifications", "pictures", "podcasts", "recordings", "ringtones", "screenshots",
    )

    fun ext(name: String) = if (name.startsWith(".") && name.indexOf('.', 1) < 0) "" else name.substringAfterLast('.', "").lowercase()

    fun olderThan(modified: Long, now: Long, days: Int) = modified > 0 && now - modified > days * DAY

    /** Path relative to [volume], or null when it is not inside it. */
    fun rel(volume: String, path: String): String? {
        val v = volume.trimEnd('/')
        return if (path.startsWith("$v/") && path.length > v.length + 1) path.substring(v.length + 1) else null
    }

    fun inside(volume: String, path: String) = rel(volume, path) != null

    /** Folders the scan never walks into: other apps' private data. */
    fun isSkippedDir(rel: String): Boolean {
        val r = rel.lowercase()
        return r == "android/data" || r == "android/obb" || r.startsWith("android/data/") || r.startsWith("android/obb/")
    }

    fun isJunkFileName(name: String) = !name.startsWith(".") && ext(name) in junkExt
    fun isThumbnailsDir(name: String) = name.equals(".thumbnails", ignoreCase = true)
    fun isTrashLeftover(name: String) =
        name != OwnTrash && (name.startsWith(".Trash-") || name.startsWith(".trashed-"))

    fun isExpiredTrash(name: String, modified: Long, now: Long) = isTrashLeftover(name) && olderThan(modified, now, TrashDays)

    /** Empty folders worth removing: not the volume itself, not a standard top-level folder, nothing under Android/. */
    fun canRemoveEmptyDir(rel: String): Boolean {
        if (rel.isEmpty()) return false
        val top = rel.substringBefore('/').lowercase()
        if (top == "android") return false
        if ('/' !in rel && top in standardDirs) return false
        val parts = rel.split('/')
        if (parts.any { it.startsWith(".") || it.lowercase() in keepNames }) return false
        // Messaging apps expect their own folder layout to stay.
        return parts.none { it == "WhatsApp" || it == "WhatsApp Business" || it == "Telegram" }
    }

    fun isScreenshot(rel: String) = rel.split('/').dropLast(1).any { it.equals("Screenshots", true) }
    fun isDownload(rel: String) = rel.startsWith("Download/", true) || rel.startsWith("Downloads/", true)
    fun isInstaller(name: String) = ext(name) in installerExt

    /** Photos, videos, voice notes and documents sent or received in WhatsApp or Telegram. */
    fun isMessagingMedia(rel: String): Boolean {
        val parts = rel.split('/')
        if (parts.size < 2 || parts.any { it.startsWith(".") }) return false
        for (i in parts.indices) {
            val p = parts[i]
            if ((p == "WhatsApp" || p == "WhatsApp Business") && parts.getOrNull(i + 1) == "Media" && parts.size > i + 3) return true
            if (p == "Telegram" && parts.getOrNull(i + 1)?.startsWith("Telegram ") == true && parts.size > i + 2) return true
        }
        return false
    }

    private val numbered = Regex("""\(\d+\)""")

    /** "photo (1).jpg", "photo copy.jpg", "Copy of photo.jpg" and the like. */
    fun hasCopyMarker(name: String): Boolean {
        val base = name.substringBeforeLast('.', name).lowercase()
        return numbered.containsMatchIn(base) || Regex("""(^|[\s_\-])copy($|[\s_\-\d])""").containsMatchIn(base)
    }

    fun preferredLocation(rel: String) =
        rel.startsWith("DCIM/Camera/", true) || isDownload(rel)

    /** Which copy to keep comes first: camera or Download folder, then the oldest, then one without "(1)"/"copy". */
    fun keepComparator(volume: String): Comparator<CleanFile> =
        compareByDescending<CleanFile> { preferredLocation(rel(volume, it.path) ?: "") }
            .thenBy { it.modified }
            .thenBy { hasCopyMarker(it.name) }
            .thenBy { it.path.length }
            .thenBy { it.path }

    /** Files that might be duplicates: at least [MinDupSize], and another file has the same size. */
    fun sameSize(files: List<CleanFile>): List<List<CleanFile>> =
        files.filter { !it.isDir && it.size >= MinDupSize }.groupBy { it.size }.values.filter { it.size > 1 }

    /**
     * Groups identical files. Files are compared by size first, then by [quick] (a cheap partial hash), then by
     * [full] (SHA-256 of the whole file). A file whose hash can't be read is left out. Biggest waste first.
     */
    fun duplicateGroups(
        volume: String,
        files: List<CleanFile>,
        quick: (CleanFile) -> String? = { "" },
        full: (CleanFile) -> String?,
        alive: () -> Boolean = { true },
    ): List<DupGroup> {
        val out = ArrayList<DupGroup>()
        val order = keepComparator(volume)
        for (bySize in sameSize(files)) {
            if (!alive()) break
            val byQuick = bySize.groupBy { quick(it) }.filterKeys { it != null }.values.filter { it.size > 1 }
            for (q in byQuick) {
                if (!alive()) break
                q.groupBy { full(it) }.filterKeys { it != null }.values.filter { it.size > 1 }
                    .forEach { out += DupGroup(it.sortedWith(order)) }
            }
        }
        return out.sortedByDescending { it.wasted }
    }

    fun large(files: List<CleanFile>) = files.filter { it.size >= LargeSize }.sortedByDescending { it.size }

    fun oldScreenshots(volume: String, files: List<CleanFile>, now: Long) =
        files.filter { f -> isScreenshot(rel(volume, f.path) ?: "") && olderThan(f.modified, now, ScreenshotDays) }.sortedByDescending { it.size }

    fun oldDownloads(volume: String, files: List<CleanFile>, now: Long) =
        files.filter { f -> isDownload(rel(volume, f.path) ?: "") && olderThan(f.modified, now, DownloadDays) }.sortedByDescending { it.size }

    fun installers(files: List<CleanFile>) = files.filter { isInstaller(it.name) }.sortedByDescending { it.size }

    fun oldMessaging(volume: String, files: List<CleanFile>, now: Long) =
        files.filter { f -> isMessagingMedia(rel(volume, f.path) ?: "") && olderThan(f.modified, now, MessagingDays) }.sortedByDescending { it.size }
}

/** What one walk over a storage found. */
class CleanScan(val volume: String) {
    val files = ArrayList<CleanFile>()
    val junk = ArrayList<CleanFile>()
    var truncated = false
}

/** Walks a storage once, collecting every ordinary file and anything that counts as junk. Plain java.io. */
object CleanScanner {
    const val MaxVisits = 400_000
    const val MaxDepth = 30

    /** Files and folders looked at so far in the current walk, for the scanning animation. */
    @Volatile var seen = 0

    private fun isLink(f: File) = runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(true)

    /** Size of a folder, with a cap on how many entries it looks at. */
    fun dirSize(dir: File, cap: Int = 50_000): Long {
        var total = 0L
        var seen = 0
        val stack = ArrayDeque<File>().apply { add(dir) }
        while (stack.isNotEmpty() && seen < cap) {
            val d = stack.removeLast()
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                seen++
                if (isLink(k)) continue
                if (k.isDirectory) stack.add(k) else total += k.length()
            }
        }
        return total
    }

    fun walk(volumeDir: File, now: Long, alive: () -> Boolean = { true }): CleanScan {
        val volume = volumeDir.absolutePath.replace(File.separatorChar, '/').trimEnd('/')
        val scan = CleanScan(volume)
        var visits = 0
        seen = 0
        // Each folder with its depth and its path relative to the volume.
        val stack = ArrayDeque<Triple<File, Int, String>>().apply { add(Triple(volumeDir, 0, "")) }
        while (stack.isNotEmpty()) {
            if (!alive()) break
            val (dir, depth, dirRel) = stack.removeLast()
            val kids = runCatching { dir.listFiles() }.getOrNull() ?: continue
            if (kids.isEmpty() && depth > 0 && CleanRules.canRemoveEmptyDir(dirRel)) {
                scan.junk += CleanFile.of(dir, JunkType.EmptyFolder, 0L)
                continue
            }
            for (k in kids) {
                if (++visits > MaxVisits) { scan.truncated = true; stack.clear(); break }
                seen = visits
                val name = k.name
                if (isLink(k)) continue
                val rel = if (dirRel.isEmpty()) name else "$dirRel/$name"
                if (k.isDirectory) {
                    if (CleanRules.isSkippedDir(rel)) continue
                    if (name.startsWith(".")) {
                        when {
                            CleanRules.isThumbnailsDir(name) -> scan.junk += CleanFile.of(k, JunkType.Thumbnails, dirSize(k))
                            CleanRules.isExpiredTrash(name, k.lastModified(), now) -> scan.junk += CleanFile.of(k, JunkType.TrashLeftover, dirSize(k))
                        }
                        continue
                    }
                    if (depth + 1 <= MaxDepth) stack.add(Triple(k, depth + 1, rel)) else scan.truncated = true
                } else {
                    if (name.startsWith(".")) {
                        if (CleanRules.isExpiredTrash(name, k.lastModified(), now)) scan.junk += CleanFile.of(k, JunkType.TrashLeftover)
                        continue
                    }
                    val f = CleanFile.of(k)
                    if (CleanRules.isJunkFileName(name) && !rel.startsWith("Android/", true)) scan.junk += f.copy(junk = JunkType.TempFile)
                    else scan.files += f
                }
            }
        }
        return scan
    }
}

/** SHA-256 hashes, remembered by path + size + modified time for the life of the app. */
object CleanHashes {
    private val cache = ConcurrentHashMap<String, String>()
    private const val Edge = 64 * 1024

    private fun key(f: CleanFile, kind: Char) = "${f.path}|${f.size}|${f.modified}|$kind"

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Hash of the first and last 64 KB: cheap way to rule out most same-size files. */
    fun quick(f: CleanFile): String? {
        if (f.size <= Edge * 2L) return full(f)
        cache[key(f, 'q')]?.let { return it }
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(f.path, "r").use { raf ->
                val buf = ByteArray(Edge)
                raf.readFully(buf); md.update(buf)
                raf.seek(f.size - Edge); raf.readFully(buf); md.update(buf)
            }
            hex(md.digest())
        }.getOrNull()?.also { cache[key(f, 'q')] = it }
    }

    fun full(f: CleanFile, alive: () -> Boolean = { true }): String? {
        cache[key(f, 'f')]?.let { return it }
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(f.path).use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    if (!alive()) return null
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            hex(md.digest())
        }.getOrNull()?.also { cache[key(f, 'f')] = it }
    }
}

/** Runs clean scans and junk clean-up for one storage. */
object Cleaner {
    /** The app's own cache folders that belong to [volume]: their contents are junk. */
    private fun cacheDirs(ctx: Context, volume: String, root: String): List<File> = buildList {
        if (volume.trimEnd('/') == root.trimEnd('/')) add(ctx.cacheDir)
        ctx.externalCacheDirs.filterNotNull().forEach { d -> if (CleanRules.inside(volume, d.absolutePath)) add(d) }
    }.distinctBy { it.absolutePath }

    private fun appCacheJunk(ctx: Context, volume: String, root: String): List<CleanFile> =
        cacheDirs(ctx, volume, root).flatMap { d ->
            (d.listFiles() ?: emptyArray()).map { k -> CleanFile.of(k, JunkType.AppCache, if (k.isDirectory) CleanScanner.dirSize(k) else k.length()) }
        }.filter { it.size > 0 || it.isDir }

    /**
     * Scans [volume] on a background thread. Each card's report is handed to [onReport] (on that thread) as soon as
     * it is ready; duplicates come last because they need hashing.
     */
    suspend fun scan(ctx: Context, store: FileStore, volume: String, onReport: (CleanReport) -> Unit, onTruncated: () -> Unit = {}) =
        withContext(Dispatchers.IO) {
            val ctxJob = currentCoroutineContext()
            val alive = { ctxJob.isActive }
            val now = System.currentTimeMillis()
            val scan = CleanScanner.walk(File(volume), now, alive)
            if (!alive()) return@withContext
            if (scan.truncated) onTruncated()
            val junk = scan.junk + runCatching { appCacheJunk(ctx, volume, store.root) }.getOrDefault(emptyList())
            onReport(CleanReport(CleanKind.Junk, junk.sortedByDescending { it.size }))
            val files = scan.files
            onReport(CleanReport(CleanKind.Large, CleanRules.large(files)))
            onReport(CleanReport(CleanKind.Screenshots, CleanRules.oldScreenshots(volume, files, now)))
            onReport(CleanReport(CleanKind.Downloads, CleanRules.oldDownloads(volume, files, now)))
            onReport(CleanReport(CleanKind.Installers, CleanRules.installers(files)))
            onReport(CleanReport(CleanKind.Messaging, CleanRules.oldMessaging(volume, files, now)))
            val groups = CleanRules.duplicateGroups(volume, files, { CleanHashes.quick(it) }, { CleanHashes.full(it, alive) }, alive)
            if (!alive()) return@withContext
            onReport(CleanReport(CleanKind.Duplicates, emptyList(), groups))
        }

    /** True when [f] may be deleted permanently as junk from [volume]: it is still junk and still where it should be. */
    private fun safeJunk(ctx: Context, volume: String, root: String, f: CleanFile): Boolean {
        val file = File(f.path)
        if (!file.exists()) return false
        val canon = runCatching { file.canonicalPath }.getOrNull() ?: return false
        if (f.junk == JunkType.AppCache) {
            return cacheDirs(ctx, volume, root).any { d ->
                val dc = runCatching { d.canonicalPath }.getOrNull() ?: return@any false
                canon.startsWith("$dc/")
            }
        }
        val vol = runCatching { File(volume).canonicalPath }.getOrNull() ?: return false
        val rel = CleanRules.rel(vol, canon) ?: return false
        if (CleanRules.isSkippedDir(rel)) return false
        if (rel.split('/').any { it == CleanRules.OwnTrash }) return false
        return when (f.junk) {
            JunkType.Thumbnails -> file.isDirectory && CleanRules.isThumbnailsDir(file.name)
            JunkType.TrashLeftover -> CleanRules.isTrashLeftover(file.name)
            JunkType.TempFile -> file.isFile && CleanRules.isJunkFileName(file.name)
            JunkType.EmptyFolder -> file.isDirectory && CleanRules.canRemoveEmptyDir(rel)
            else -> false
        }
    }

    /** Deletes junk for good. Returns the paths removed and the bytes freed. */
    suspend fun deleteJunk(
        ctx: Context,
        store: FileStore,
        volume: String,
        files: List<CleanFile>,
        progress: (done: Int, total: Int) -> Unit,
    ): Result<Pair<Set<String>, Long>> = withContext(Dispatchers.IO) {
        runCatching {
            val gone = HashSet<String>()
            var freed = 0L
            files.forEachIndexed { i, f ->
                runCatching {
                    if (safeJunk(ctx, volume, store.root, f)) {
                        val file = File(f.path)
                        // An empty folder is removed with a plain delete, which fails if something appeared in it.
                        val ok = if (f.junk == JunkType.EmptyFolder) file.delete() else file.deleteRecursively()
                        if (ok) { gone += f.path; freed += f.size }
                    }
                }
                progress(i + 1, files.size)
            }
            runCatching { store.scan(gone.filter { CleanRules.inside(volume, it) }) }
            gone to freed
        }
    }
}
