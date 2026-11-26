package dev.emili.landrop

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.formatSize

object Notifications {
    private const val RECEIVED = "received"
    private const val SYNC = "sync"
    const val SYNC_ID = 1
    private const val RECEIVED_ID = 2
    private const val WAITING_ID = 3

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(RECEIVED, "Received items", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(SYNC, "Syncing", NotificationManager.IMPORTANCE_MIN))
    }

    fun syncing(context: Context): Notification = Notification.Builder(context, SYNC)
        .setSmallIcon(R.drawable.ic_send)
        .setContentTitle("Syncing with desktop")
        .build()

    /** Shown while a big file moves (the sync runs as a foreground service then). */
    fun transferring(context: Context, name: String): Notification = Notification.Builder(context, SYNC)
        .setSmallIcon(R.drawable.ic_send)
        .setContentTitle("Transferring $name")
        .setContentText("Keeps going with the screen off")
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setContentIntent(openApp(context))
        .build()

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** A wake ping arrived away from home. */
    fun waiting(context: Context, desktop: String) {
        if (!allowed(context)) return
        val notification = Notification.Builder(context, RECEIVED)
            .setSmallIcon(R.drawable.ic_send)
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setContentTitle("$desktop has something waiting")
            .setContentText("It arrives when you're on the same network")
            .build()
        context.getSystemService(NotificationManager::class.java).notify(WAITING_ID, notification)
    }

    fun clearWaiting(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(WAITING_ID)

    fun received(context: Context, desktop: String, items: List<ItemEntity>) {
        if (!allowed(context)) return
        val open = openApp(context)
        val builder = Notification.Builder(context, RECEIVED)
            .setSmallIcon(R.drawable.ic_send)
            .setContentIntent(open)
            .setAutoCancel(true)
        val single = items.singleOrNull()
        if (single == null) {
            builder.setContentTitle("${items.size} new items from $desktop")
                .setStyle(Notification.InboxStyle().also { s -> items.take(6).forEach { s.addLine(it.summary()) } })
        } else {
            builder.setContentTitle("From $desktop").setContentText(single.summary())
                .setStyle(Notification.BigTextStyle().bigText(single.summary()))
            if (single.kind != Kind.FILE) {
                val copy = PendingIntent.getBroadcast(
                    context, 1,
                    Intent(context, CopyReceiver::class.java).putExtra(CopyReceiver.EXTRA_TEXT, single.text),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                builder.addAction(Notification.Action.Builder(null, "Copy", copy).build())
            }
            viewIntent(context, single)?.let {
                val pi = PendingIntent.getActivity(context, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                builder.addAction(Notification.Action.Builder(null, "Open", pi).build())
            }
        }
        context.getSystemService(NotificationManager::class.java).notify(RECEIVED_ID, builder.build())
    }

    private fun ItemEntity.summary() = when (kind) {
        Kind.FILE -> "$fileName (${formatSize(size ?: 0)})"
        else -> text.orEmpty().take(300)
    }
}

/** Notification "Copy" action. */
class CopyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra(EXTRA_TEXT) ?: return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LanDrop", text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    companion object { const val EXTRA_TEXT = "text" }
}
