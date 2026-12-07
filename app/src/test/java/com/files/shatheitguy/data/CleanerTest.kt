package com.files.shatheitguy.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CleanerTest {
    private val vol = "/storage/emulated/0"
    private val now = 1_800_000_000_000L
    private fun days(n: Int) = now - n * CleanRules.DAY
    private fun f(rel: String, size: Long = 2048, modified: Long = now) =
        CleanFile("$vol/$rel", rel.substringAfterLast('/'), size, modified)

    @Test
    fun keepPrefersCameraThenOldestThenPlainName() {
        val camera = f("DCIM/Camera/IMG_1.jpg", modified = days(1))
        val older = f("Pictures/IMG_1.jpg", modified = days(10))
        val groups = CleanRules.duplicateGroups(vol, listOf(older, camera), full = { "same" })
        assertEquals(1, groups.size)
        assertEquals(camera, groups[0].keep)
        assertEquals(listOf(older), groups[0].extras)

        // Same place and time: the one without "(1)" or "copy" stays.
        val a = f("Pictures/photo (1).jpg", modified = days(5))
        val b = f("Pictures/photo.jpg", modified = days(5))
        val c = f("Pictures/photo copy.jpg", modified = days(5))
        assertEquals(b, CleanRules.duplicateGroups(vol, listOf(a, c, b), full = { "x" })[0].keep)

        // Otherwise the oldest.
        val new = f("Music/a.mp3", modified = days(1))
        val old = f("Documents/a.mp3", modified = days(9))
        assertEquals(old, CleanRules.duplicateGroups(vol, listOf(new, old), full = { "y" })[0].keep)

        // Download counts as a preferred place too.
        val dl = f("Download/a.pdf", modified = days(1))
        val other = f("Documents/a.pdf", modified = days(30))
        assertEquals(dl, CleanRules.duplicateGroups(vol, listOf(other, dl), full = { "z" })[0].keep)
    }

    @Test
    fun duplicatesNeedSameSizeAndHashAndSkipTinyFiles() {
        val a = f("A/a.bin", 5000)
        val b = f("B/b.bin", 5000)
        val c = f("C/c.bin", 6000)
        val tiny1 = f("A/t1", 500)
        val tiny2 = f("B/t2", 500)
        var hashed = 0
        val groups = CleanRules.duplicateGroups(vol, listOf(a, b, c, tiny1, tiny2), full = { hashed++; if (it === c) "other" else "h" })
        assertEquals(1, groups.size)
        assertEquals(setOf(a, b), groups[0].files.toSet())
        assertEquals(2, hashed) // only the two same-size files were hashed
        // Different content, same size: not duplicates.
        assertTrue(CleanRules.duplicateGroups(vol, listOf(a, b), full = { it.path }).isEmpty())
        // Unreadable files are left out.
        assertTrue(CleanRules.duplicateGroups(vol, listOf(a, b), full = { null }).isEmpty())
        assertEquals(5000L, groups[0].wasted)
    }

    @Test
    fun reportWithoutDropsSettledGroups() {
        val a = f("A/a", 3000); val b = f("B/a", 3000); val c = f("C/a", 3000)
        val r = CleanReport(CleanKind.Duplicates, emptyList(), listOf(DupGroup(listOf(a, b, c))))
        assertEquals(6000L, r.bytes)
        assertEquals(2, r.count)
        val r2 = r.without(setOf(b.path))
        assertEquals(1, r2.count)
        assertTrue(r.without(setOf(b.path, c.path)).isEmpty)
    }

    @Test
    fun junkRules() {
        assertTrue(CleanRules.isJunkFileName("crash.log"))
        assertTrue(CleanRules.isJunkFileName("x.TMP"))
        assertTrue(CleanRules.isJunkFileName("db.bak"))
        assertFalse(CleanRules.isJunkFileName("photo.jpg"))
        assertFalse(CleanRules.isJunkFileName(".hidden.log"))
        assertFalse(CleanRules.isJunkFileName("catalog"))
        assertTrue(CleanRules.isThumbnailsDir(".thumbnails"))
        assertTrue(CleanRules.isTrashLeftover(".Trash-1000"))
        assertTrue(CleanRules.isTrashLeftover(".trashed-1700000000-IMG.jpg"))
        assertFalse(CleanRules.isTrashLeftover(CleanRules.OwnTrash)) // the app's own Recently Deleted
        assertTrue(CleanRules.isExpiredTrash(".trashed-1-a.jpg", days(31), now))
        assertFalse(CleanRules.isExpiredTrash(".trashed-1-a.jpg", days(10), now))
        assertTrue(CleanRules.isSkippedDir("Android/data"))
        assertTrue(CleanRules.isSkippedDir("Android/obb/com.game"))
        assertFalse(CleanRules.isSkippedDir("Android/media"))
        assertFalse(CleanRules.canRemoveEmptyDir("Download"))
        assertFalse(CleanRules.canRemoveEmptyDir("DCIM/Camera"))
        assertFalse(CleanRules.canRemoveEmptyDir("Android/media/x"))
        assertFalse(CleanRules.canRemoveEmptyDir(""))
        assertTrue(CleanRules.canRemoveEmptyDir("Old stuff"))
        assertTrue(CleanRules.canRemoveEmptyDir("Documents/empty"))
    }

    @Test
    fun ageAndPlaceFilters() {
        val shotOld = f("Pictures/Screenshots/s1.png", modified = days(40))
        val shotNew = f("DCIM/Screenshots/s2.png", modified = days(3))
        val notShot = f("Pictures/s3.png", modified = days(40))
        assertEquals(listOf(shotOld), CleanRules.oldScreenshots(vol, listOf(shotOld, shotNew, notShot), now))

        val dlOld = f("Download/old.zip", modified = days(61))
        val dlNew = f("Download/new.zip", modified = days(59))
        val dlDeep = f("Download/sub/deep.pdf", modified = days(100))
        assertEquals(setOf(dlOld, dlDeep), CleanRules.oldDownloads(vol, listOf(dlOld, dlNew, dlDeep), now).toSet())

        val wa = f("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-1.jpg", modified = days(100))
        val waNew = f("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-2.jpg", modified = days(10))
        val waDb = f("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14", modified = days(100))
        val tg = f("Telegram/Telegram Video/v.mp4", modified = days(200))
        assertEquals(setOf(wa, tg), CleanRules.oldMessaging(vol, listOf(wa, waNew, waDb, tg), now).toSet())

        assertTrue(CleanRules.isInstaller("app.apk"))
        assertTrue(CleanRules.isInstaller("bundle.XAPK"))
        assertTrue(CleanRules.isInstaller("split.apks"))
        assertFalse(CleanRules.isInstaller("apk.txt"))

        val big = f("Movies/big.mkv", 150_000_000)
        val small = f("Movies/small.mkv", 99_000_000)
        assertEquals(listOf(big), CleanRules.large(listOf(small, big)))

        assertFalse(CleanRules.olderThan(0L, now, 1)) // unknown dates are never "old"
        assertNull(CleanRules.rel(vol, "/storage/ABCD-1234/x"))
        assertNull(CleanRules.rel(vol, "/storage/emulated/0x/y"))
    }

    @Test
    fun walkFindsJunkAndFilesAndSkipsPrivateData() {
        val root = Files.createTempDirectory("clean").toFile()
        try {
            fun mk(rel: String, bytes: Int = 2048, age: Int = 0): File =
                File(root, rel).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes) { (it % 7).toByte() }); setLastModified(now - age * CleanRules.DAY) }
            mk("DCIM/Camera/a.jpg")
            mk("Pictures/a.jpg")
            mk("Download/notes.log")
            mk("DCIM/.thumbnails/t1.jpg", 4000)
            mk("Android/data/com.app/cache/secret.tmp")
            mk(".Trash-Files/123_x.jpg") // the app's own Recently Deleted
            mk("Pictures/.trashed-1-old.jpg", 3000).setLastModified(System.currentTimeMillis() - 40 * CleanRules.DAY)
            File(root, "Empty/Inner").mkdirs()
            File(root, "Download").mkdirs()
            File(root, "Music").mkdirs()

            val scan = CleanScanner.walk(root, System.currentTimeMillis())
            val base = root.absolutePath.replace(File.separatorChar, '/')
            val rel = { p: String -> CleanRules.rel(base, p) }
            assertEquals(setOf("DCIM/Camera/a.jpg", "Pictures/a.jpg"), scan.files.map { rel(it.path) }.toSet())
            val junk = scan.junk.associate { rel(it.path) to it.junk }
            assertEquals(JunkType.TempFile, junk["Download/notes.log"])
            assertEquals(JunkType.Thumbnails, junk["DCIM/.thumbnails"])
            assertEquals(JunkType.TrashLeftover, junk["Pictures/.trashed-1-old.jpg"])
            assertEquals(JunkType.EmptyFolder, junk["Empty/Inner"])
            assertFalse("Music" in junk) // standard folders stay
            assertTrue(junk.keys.none { it!!.startsWith("Android/data") || it.startsWith(".Trash-Files") })
            assertEquals(4000L, scan.junk.first { it.junk == JunkType.Thumbnails }.size)

            // Real hashing: the two identical photos are one set, the camera copy is kept.
            val groups = CleanRules.duplicateGroups(base, scan.files, { CleanHashes.quick(it) }, { CleanHashes.full(it) })
            assertEquals(1, groups.size)
            assertEquals("DCIM/Camera/a.jpg", rel(groups[0].keep.path))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun quickHashSeparatesLargeFilesThatDifferInTheMiddleOnlyByFullHash() {
        val dir = Files.createTempDirectory("hash").toFile()
        try {
            val size = 400_000
            val a = File(dir, "a").apply { writeBytes(ByteArray(size)) }
            val b = File(dir, "b").apply { writeBytes(ByteArray(size).also { it[size / 2] = 1 }) }
            val fa = CleanFile.of(a); val fb = CleanFile.of(b)
            assertEquals(CleanHashes.quick(fa), CleanHashes.quick(fb))
            assertFalse(CleanHashes.full(fa) == CleanHashes.full(fb))
            assertTrue(CleanRules.duplicateGroups(dir.absolutePath, listOf(fa, fb), { CleanHashes.quick(it) }, { CleanHashes.full(it) }).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
