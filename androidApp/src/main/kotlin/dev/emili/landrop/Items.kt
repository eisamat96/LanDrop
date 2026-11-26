package dev.emili.landrop

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.widget.Toast
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.classifyText
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.linkUrl
import java.util.UUID

/** Queues items for the desktop; callers trigger [Sync.now] afterwards. */
object Outgoing {
    suspend fun text(app: LanDropApp, text: String) {
        val t = text.trim().ifEmpty { return }
        app.db.items().insert(ItemEntity(UUID.randomUUID().toString(), System.currentTimeMillis(), Direction.OUT, classifyText(t), target(app), text = t))
    }

    /** Prepares each URI now (share grants end with the activity: those get copied). Returns how many were queued. */
    suspend fun uris(app: LanDropApp, uris: List<Uri>): Int {
        val target = target(app)
        var n = 0
        for (uri in uris) {
            val copied = runCatching { app.files.prepareOutgoing(uri) }.getOrNull() ?: continue
            val id = UUID.randomUUID().toString()
            if (copied.mime.startsWith("image/")) app.files.saveThumbnail(uri, id)
            app.db.items().insert(
                ItemEntity(
                    id, System.currentTimeMillis(), Direction.OUT, Kind.FILE, target,
                    fileName = copied.name, mime = copied.mime, size = copied.size, localPath = copied.path,
                ),
            )
            n++
        }
        return n
    }

    /** Zips the picked folder into the outbox and queues it. */
    suspend fun folder(app: LanDropApp, treeUri: Uri): Boolean {
        val zipped = runCatching { app.files.zipTreeToOutbox(treeUri) }.getOrNull() ?: return false
        app.db.items().insert(
            ItemEntity(
                UUID.randomUUID().toString(), System.currentTimeMillis(), Direction.OUT, Kind.FILE, target(app),
                fileName = zipped.name, mime = zipped.mime, size = zipped.size, localPath = zipped.path,
            ),
        )
        return true
    }

    private suspend fun target(app: LanDropApp) = app.engine.desktop()?.name ?: "desktop"
}

fun viewIntent(context: Context, item: ItemEntity): Intent? = when {
    item.kind == Kind.LINK -> Intent(Intent.ACTION_VIEW, linkUrl(item.text.orEmpty()).toUri())
    item.kind == Kind.FILE && item.direction == Direction.IN && item.localPath != null ->
        Intent(Intent.ACTION_VIEW).setDataAndType(item.localPath!!.toUri(), item.mime ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    else -> null
}?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

fun copyToClipboard(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LanDrop", text))
    // Android 13+ shows its own confirmation
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

fun openItem(context: Context, item: ItemEntity) {
    if (item.kind == Kind.TEXT) return copyToClipboard(context, item.text.orEmpty())
    val intent = viewIntent(context, item)
    if (intent == null) {
        Toast.makeText(context, "Sent files aren't kept on the phone", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this", Toast.LENGTH_SHORT).show()
    }
}

/** Android share sheet for a history item: received files by URI, text as text. */
fun shareIntent(item: ItemEntity): Intent? {
    val send = when {
        item.kind == Kind.FILE && item.direction == Direction.IN && item.localPath != null ->
            Intent(Intent.ACTION_SEND).setType(item.mime ?: "*/*")
                .putExtra(Intent.EXTRA_STREAM, item.localPath!!.toUri())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        item.kind != Kind.FILE -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, item.text)
        else -> return null
    }
    return Intent.createChooser(send, null)
}
