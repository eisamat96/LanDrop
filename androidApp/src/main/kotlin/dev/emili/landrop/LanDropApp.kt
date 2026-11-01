package dev.emili.landrop

import android.app.Application
import android.content.Context
import android.os.Build
import android.provider.Settings
import dev.emili.landrop.core.db.LanDropDatabase
import dev.emili.landrop.core.db.createDatabase
import dev.emili.landrop.core.sync.SyncEngine
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Syncing : SyncStatus
    data class Synced(val at: Long) : SyncStatus
    data object Unreachable : SyncStatus
    data object Unauthorized : SyncStatus
    data class Failed(val message: String) : SyncStatus
}

class LanDropApp : Application() {
    lateinit var db: LanDropDatabase
        private set
    lateinit var files: AndroidFileStore
        private set
    lateinit var engine: SyncEngine
        private set

    /** Last sync outcome, shown as the banner in the app (worker and UI share the process). */
    val status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)

    override fun onCreate() {
        super.onCreate()
        db = createDatabase(this)
        files = AndroidFileStore(this)
        engine = SyncEngine(db, files, discover = { peer -> NsdDiscovery.find(this, peer.fingerprint) })
        Notifications.createChannels(this)
        Sync.schedulePeriodic(this)
    }

    /** Random per-install id sent when pairing, so re-pairing replaces this phone on the desktop. */
    val deviceId: String by lazy {
        val prefs = getSharedPreferences("landrop", MODE_PRIVATE)
        prefs.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
    }

    val deviceName: String
        get() = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
}

val Context.landrop get() = applicationContext as LanDropApp
