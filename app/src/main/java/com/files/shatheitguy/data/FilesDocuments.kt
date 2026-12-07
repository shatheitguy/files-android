package com.files.shatheitguy.data

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import com.files.shatheitguy.R
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * Files inside Android's own file picker. Android 11+ always opens its system picker for "open a
 * document", and no app can replace it, so Files adds itself there: your Favourites, Recents, Tags
 * and network servers show in the picker's side menu, in any app.
 *
 * Document ids: "root", "fav", "recent", "tags", "tag:<Color>", "smb", "smb:<server id>:<path>",
 * "file:<absolute path>".
 */
class FilesDocuments : DocumentsProvider() {
    private val rootCols = arrayOf(
        Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
        Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES,
    )
    private val docCols = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
    )

    override fun onCreate() = true

    private val store get() = FileStore.get(context!!)
    private val smb get() = SmbStore.get(context!!)

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: rootCols).apply {
        newRow().add(Root.COLUMN_ROOT_ID, "files")
            .add(Root.COLUMN_DOCUMENT_ID, "root")
            .add(Root.COLUMN_TITLE, "Files")
            .add(Root.COLUMN_SUMMARY, "Favourites, tags and servers")
            .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_RECENTS)
            .add(Root.COLUMN_MIME_TYPES, "*/*")
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: docCols).apply { row(this, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: docCols)
        when {
            parentDocumentId == "root" -> {
                listOf("fav", "recent", "tags").forEach { row(c, it) }
                if (smb.servers.isNotEmpty()) row(c, "smb")
            }
            parentDocumentId == "fav" -> store.favorites.map { File(it) }.filter { it.exists() }.forEach { file(c, it) }
            parentDocumentId == "recent" -> runCatching { runBlocking { store.recents(100) } }.getOrDefault(emptyList()).forEach { file(c, it.file) }
            parentDocumentId == "tags" -> TagColor.entries.forEach { t -> if (store.tagged(t).isNotEmpty()) row(c, "tag:${t.name}") }
            parentDocumentId.startsWith("tag:") -> {
                val t = TagColor.entries.firstOrNull { it.name == parentDocumentId.removePrefix("tag:") }
                t?.let { store.tagged(it).forEach { i -> file(c, i.file) } }
            }
            parentDocumentId == "smb" -> smb.servers.forEach { s -> row(c, "smb:${s.id}:") }
            parentDocumentId.startsWith("smb:") -> {
                val (s, path) = smbOf(parentDocumentId)
                runBlocking { smb.list(s, path) }.forEach { e ->
                    c.newRow().add(Document.COLUMN_DOCUMENT_ID, "smb:${s.id}:${e.path}")
                        .add(Document.COLUMN_DISPLAY_NAME, e.name)
                        .add(Document.COLUMN_MIME_TYPE, if (e.isDir) Document.MIME_TYPE_DIR else mimeOf(e.name.substringAfterLast('.', "").lowercase()))
                        .add(Document.COLUMN_SIZE, if (e.isDir) null else e.size)
                        .add(Document.COLUMN_LAST_MODIFIED, e.modified)
                        .add(Document.COLUMN_FLAGS, 0)
                }
            }
            parentDocumentId.startsWith("file:") -> {
                val dir = fileOf(parentDocumentId)
                dir.listFiles()?.filter { store.showHidden || !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }?.forEach { file(c, it) }
            }
        }
        return c
    }

    /** The picker's "Recent" view. */
    override fun queryRecentDocuments(rootId: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: docCols)
        runCatching { runBlocking { store.recents(64) } }.getOrDefault(emptyList())
            .filter { it.file.isFile }.forEach { file(c, it.file) }
        return c
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (documentId.startsWith("file:")) {
            return ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.parseMode(mode))
        }
        if (documentId.startsWith("smb:")) {
            if (mode != "r") throw FileNotFoundException("Network files open read-only here.")
            val (s, path) = smbOf(documentId)
            // Copied down first: the picker wants a real file to read.
            val dest = File(context!!.cacheDir, "picker/${s.id}/${path.trimStart('/')}").apply { parentFile?.mkdirs() }
            runBlocking { smb.download(s, path, dest) {} }
            return ParcelFileDescriptor.open(dest, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        throw FileNotFoundException(documentId)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (!parentDocumentId.startsWith("file:")) throw FileNotFoundException("Save into a folder")
        val dir = fileOf(parentDocumentId)
        var f = File(dir, displayName)
        var n = 2
        while (f.exists()) {
            val base = displayName.substringBeforeLast('.', displayName)
            val ext = displayName.substringAfterLast('.', "").let { if (it.isEmpty() || it == displayName) "" else ".$it" }
            f = File(dir, "$base $n$ext"); n++
        }
        if (mimeType == Document.MIME_TYPE_DIR) f.mkdirs() else f.createNewFile()
        store.changed()
        return "file:${f.absolutePath}"
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = when {
        parentDocumentId == "root" -> true
        parentDocumentId.startsWith("file:") && documentId.startsWith("file:") ->
            fileOf(documentId).absolutePath.startsWith(fileOf(parentDocumentId).absolutePath + "/")
        parentDocumentId.startsWith("smb:") && documentId.startsWith("smb:") -> documentId.startsWith(parentDocumentId)
        else -> documentId.startsWith("file:") || documentId.startsWith("tag:") || documentId.startsWith("smb:")
    }

    // ---------- Rows ----------

    private fun row(c: MatrixCursor, id: String) {
        fun folder(name: String) = c.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR).add(Document.COLUMN_FLAGS, 0)
        when {
            id == "root" -> folder("Files")
            id == "fav" -> folder("Favourites")
            id == "recent" -> folder("Recents")
            id == "tags" -> folder("Tags")
            id == "smb" -> folder("Servers")
            id.startsWith("tag:") -> folder(TagColor.entries.firstOrNull { it.name == id.removePrefix("tag:") }?.label ?: "Tag")
            id.startsWith("smb:") -> {
                val (s, path) = smbOf(id)
                if (path.isEmpty() || path == "/") folder(s.title)
                else c.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, path.trimEnd('/').substringAfterLast('/'))
                    .add(Document.COLUMN_MIME_TYPE, if (path.endsWith("/")) Document.MIME_TYPE_DIR else mimeOf(path.substringAfterLast('.', "").lowercase()))
                    .add(Document.COLUMN_FLAGS, 0)
            }
            id.startsWith("file:") -> file(c, fileOf(id))
        }
    }

    private fun file(c: MatrixCursor, f: File) {
        val dir = f.isDirectory
        var flags = 0
        if (dir && f.canWrite()) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        if (!dir && f.canWrite()) flags = flags or Document.FLAG_SUPPORTS_WRITE
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, "file:${f.absolutePath}")
            .add(Document.COLUMN_DISPLAY_NAME, f.name)
            .add(Document.COLUMN_MIME_TYPE, if (dir) Document.MIME_TYPE_DIR else mimeOf(f.extension.lowercase()))
            .add(Document.COLUMN_SIZE, if (dir) null else f.length())
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun fileOf(id: String): File = File(id.removePrefix("file:")).also { if (!it.exists()) throw FileNotFoundException(id) }

    private fun smbOf(id: String): Pair<SmbServer, String> {
        val rest = id.removePrefix("smb:")
        val sid = rest.substringBefore(':')
        val s = smb.byId(sid) ?: throw FileNotFoundException(id)
        return s to rest.substringAfter(':', "")
    }
}
