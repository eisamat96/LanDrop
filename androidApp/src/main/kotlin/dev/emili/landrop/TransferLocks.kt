package dev.emili.landrop

import android.content.Context
import android.net.wifi.WifiManager

/**
 * Keeps the Wi-Fi radio out of power save while a big file moves, so throughput doesn't drop when the
 * screen goes off. Low-latency mode only works while the app is on screen; high-perf covers the rest where
 * the system still honours it. WorkManager already holds a CPU wake lock while the worker runs.
 */
class TransferLocks(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val locks = mutableListOf<WifiManager.WifiLock>()

    @Suppress("DEPRECATION") // WIFI_MODE_FULL_HIGH_PERF: deprecated in API 34, still the only screen-off option
    fun acquire() {
        if (locks.isNotEmpty() || wifi == null) return
        for (mode in listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF)) {
            runCatching {
                wifi.createWifiLock(mode, "LanDrop:transfer").apply { setReferenceCounted(false); acquire() }
            }.onSuccess { locks += it }
        }
    }

    fun release() {
        locks.forEach { runCatching { it.release() } }
        locks.clear()
    }
}
