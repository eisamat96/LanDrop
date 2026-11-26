package dev.emili.landrop

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
import dev.emili.landrop.core.sanitizeFileName
import dev.emili.landrop.core.sync.FileStore
import dev.emili.landrop.core.sync.IncomingFile
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Outgoing files: the picked document itself when its permission can be kept, else a private cache copy
 * (share grants expire). Incoming: Downloads/LanDrop via MediaStore, kept pending across interrupted downloads.
 */
class AndroidFileStore(private val context: Context) : FileStore {
    private val outbox = File(context.cacheDir, "outbox").apply { mkdirs() }

    /** Item id → MediaStore URI of a download that hasn't finished yet. */
    private val partials = context.getSharedPreferences("incoming-partials", Context.MODE_PRIVATE)

    override fun openOutgoing(localPath: String, offset: Long): InputStream {
        if (!localPath.startsWith("content://")) return FileInputStream(File(localPath)).also { it.channel.position(offset) }
        val resolver = context.contentResolver
        val uri = localPath.toUri()
        // A real file descriptor seeks; some providers only give a pipe, which has to be skipped through
        resolver.openFileDescriptor(uri, "r")?.let { pfd ->
            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            if (runCatching { stream.channel.position(offset) }.isSuccess) return stream
            stream.close()
        }
        val stream = resolver.openInputStream(uri) ?: error("Cannot read $uri")
        var left = offset
        while (left > 0) {
            val n = stream.skip(left)
            if (n <= 0) { stream.close(); error("Cannot skip to $offset in $uri") }
            left -= n
        }
        return stream
    }

    override fun deleteOutgoing(localPath: String) {
        if (localPath.startsWith("content://")) {
            runCatching { context.contentResolver.releasePersistableUriPermission(localPath.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            return
        }
        File(localPath).takeIf { it.parentFile == outbox }?.delete()
    }

    override fun createIncoming(itemId: String, fileName: String, mime: String?): IncomingFile {
        val resolver = context.contentResolver
        val kept = partials.getString(itemId, null)?.toUri()?.let { uri ->
            // Gone if the user (or Android, after 7 days pending) deleted it
            runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()?.let { uri to it }
        }
        val uri = kept?.first ?: run {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, sanitizeFileName(fileName))
                put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LanDrop")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore refused $fileName")
        }
        partials.edit { putString(itemId, uri.toString()) }
        return object : IncomingFile {
            override val existing = kept?.second?.coerceAtLeast(0) ?: 0
            // "wa" appends to what's there; "wt" starts over
            override fun open(offset: Long) = resolver.openOutputStream(uri, if (offset > 0) "wa" else "wt") ?: error("Cannot write $uri")
            override fun commit(): String {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                partials.edit { remove(itemId) }
                return uri.toString()
            }
            override fun abort() {
                resolver.delete(uri, null, null)
                partials.edit { remove(itemId) }
            }
        }
    }

    data class Copied(val path: String, val name: String, val size: Long, val mime: String)

    private val thumbs = File(context.filesDir, "thumbs").apply { mkdirs() }

    /** Small JPEG kept after the outgoing copy is deleted, so sent photos still show in the history. */
    fun thumbnailFile(itemId: String) = File(thumbs, "$itemId.jpg")

    fun saveThumbnail(uri: Uri, itemId: String) {
        runCatching {
            val bitmap = context.contentResolver.loadThumbnail(uri, android.util.Size(256, 256), null)
            thumbnailFile(itemId).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }

    fun clearThumbnails() { thumbs.listFiles()?.forEach { it.delete() } }

    /** Zips a folder picked with OpenDocumentTree into the outbox as "<folder>.zip". */
    fun zipTreeToOutbox(treeUri: Uri): Copied {
        val resolver = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        var rootName = "folder"
        resolver.query(DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) rootName = c.getString(0) }
        val target = File(outbox, UUID.randomUUID().toString())
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            addTree(treeUri, rootId, sanitizeFileName(rootName), zip)
        }
        return Copied(target.absolutePath, sanitizeFileName("$rootName.zip"), target.length(), "application/zip")
    }

    private fun addTree(tree: Uri, parentId: String, prefix: String, zip: ZipOutputStream) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        resolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = sanitizeFileName(c.getString(1))
                if (c.getString(2) == Document.MIME_TYPE_DIR) {
                    addTree(tree, id, "$prefix/$name", zip)
                } else {
                    zip.putNextEntry(ZipEntry("$prefix/$name"))
                    resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { it.copyTo(zip, 64 * 1024) }
                    zip.closeEntry()
                }
            }
        }
    }

    /**
     * Prepares a shared/picked content URI for sending. Picked documents keep a persistable read permission,
     * so they're streamed from where they are; share-sheet grants end with the activity, so those are copied
     * into the outbox first.
     */
    fun prepareOutgoing(uri: Uri): Copied {
        val resolver = context.contentResolver
        var name: String? = null
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                size = if (c.isNull(1)) null else c.getLong(1)
            }
        }
        val fileName = sanitizeFileName(name ?: uri.lastPathSegment)
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val direct = size != null && runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
        if (direct) return Copied(uri.toString(), fileName, size!!, mime)
        val target = File(outbox, UUID.randomUUID().toString())
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it, 1024 * 1024) } }
            ?: error("Cannot read $uri")
        return Copied(target.absolutePath, fileName, target.length(), mime)
    }
}
