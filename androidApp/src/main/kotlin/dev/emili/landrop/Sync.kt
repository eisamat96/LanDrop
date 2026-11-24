package dev.emili.landrop

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.emili.landrop.core.sync.SyncResult
import java.util.concurrent.TimeUnit

object Sync {
    const val KEY_MANUAL = "manual"
    const val KEY_WOKEN = "woken"

    /** App open, share, tile, pull, wake ping ([woken]). Runs right away; queued after a running sync. */
    fun now(context: Context, manual: Boolean = false, woken: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(KEY_MANUAL to manual, KEY_WOKEN to woken))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("sync-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Background pull: only on unmetered (Wi-Fi) networks, ~every 15 min, stretched by Doze. */
    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync-periodic", ExistingPeriodicWorkPolicy.KEEP, request)
    }

}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.landrop
        val manual = inputData.getBoolean(Sync.KEY_MANUAL, false)
        if (!Permissions.localNetworkGranted(applicationContext)) {
            if (app.engine.desktop() != null) app.status.value = SyncStatus.Failed("Open LanDrop and allow \"Local network\" access")
            return Result.success()
        }
        app.status.value = SyncStatus.Syncing
        val result = runCatching { app.engine.syncNow() }
        runCatching { app.runAutoClean() }
        val pending = app.db.items().pendingOut().size
        app.status.value = result.fold(
            onSuccess = {
                when (it) {
                    is SyncResult.Done -> SyncStatus.Synced(System.currentTimeMillis())
                    SyncResult.Unreachable -> SyncStatus.Unreachable
                    SyncResult.Unauthorized -> SyncStatus.Unauthorized
                    SyncResult.IdentityChanged -> SyncStatus.IdentityChanged
                    SyncResult.NotPaired -> SyncStatus.Idle
                }
            },
            onFailure = { SyncStatus.Failed(it.message ?: it::class.simpleName.orEmpty()) },
        )
        val r = result.getOrNull()
        // Woken up but the desktop can't be reached from here (mobile data, another network): say so
        if (r == SyncResult.Unreachable && inputData.getBoolean(Sync.KEY_WOKEN, false)) {
            app.engine.desktop()?.let { Notifications.waiting(applicationContext, it.name) }
        }
        if (r is SyncResult.Done) Notifications.clearWaiting(applicationContext)
        if (r is SyncResult.Done && r.received.isNotEmpty()) Notifications.received(applicationContext, r.desktop, r.received)
        if (manual) {
            val desktop = app.engine.desktop()?.name ?: "desktop"
            val text = when {
                r is SyncResult.Done && r.received.isEmpty() && r.sent == 0 -> "Up to date with $desktop"
                r is SyncResult.Done && r.sent > 0 -> "Sent ${r.sent} to $desktop"
                r == SyncResult.Unreachable -> if (pending > 0) "$desktop not reachable. $pending waiting, sent when you're on the same Wi-Fi" else "$desktop not reachable"
                r == SyncResult.Unauthorized -> "$desktop revoked this phone. Pair again"
                r == SyncResult.IdentityChanged -> "$desktop's identity changed. If you renewed it, pair again"
                else -> null
            }
            text?.let { Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, it, Toast.LENGTH_LONG).show() } }
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        Notifications.SYNC_ID,
        Notifications.syncing(applicationContext),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )
}
