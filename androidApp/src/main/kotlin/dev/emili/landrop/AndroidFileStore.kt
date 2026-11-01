package dev.emili.landrop

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.emili.landrop.core.sanitizeFileName
import dev.emili.landrop.core.sync.FileStore
import dev.emili.landrop.core.sync.IncomingFile
import java.io.File
import java.util.UUID

/** Outgoing files: private cache copies (share grants expire). Incoming: Downloads/LanDrop via MediaStore. */
class AndroidFileStore(private val context: Context) : FileStore {
    private val outbox = File(context.cacheDir, "outbox").apply { mkdirs() }

    override fun openOutgoing(localPath: String) = File(localPath).inputStream()

    override fun deleteOutgoing(localPath: String) {
        File(localPath).takeIf { it.parentFile == outbox }?.delete()
    }

    override fun createIncoming(fileName: String, mime: String?): IncomingFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, sanitizeFileName(fileName))
            put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LanDrop")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore refused $fileName")
        val output = resolver.openOutputStream(uri) ?: error("Cannot write $uri")
        return object : IncomingFile {
            override val output = output
            override fun commit(): String {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                return uri.toString()
            }
            override fun abort() { resolver.delete(uri, null, null) }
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

    /** Copies a shared/picked content URI into the outbox so it survives the share grant. */
    fun copyToOutbox(uri: Uri): Copied {
        val resolver = context.contentResolver
        var name: String? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0)
        }
        val target = File(outbox, UUID.randomUUID().toString())
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
            ?: error("Cannot read $uri")
        return Copied(
            target.absolutePath,
            sanitizeFileName(name ?: uri.lastPathSegment),
            target.length(),
            resolver.getType(uri) ?: "application/octet-stream",
        )
    }
}
