package dev.emili.landrop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.emili.landrop.core.Protocol
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Finds the paired desktop via mDNS (`_landrop._tcp`), matching its certificate fingerprint in TXT. */
object NsdDiscovery {
    suspend fun find(context: Context, fingerprint: String, timeoutMs: Long = 2500): List<String> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val host = withTimeoutOrNull(timeoutMs) {
            callbackFlow {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(info: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val fp = info.attributes[Protocol.TXT_FINGERPRINT]?.decodeToString()
                                @Suppress("DEPRECATION")
                                val address = info.host?.hostAddress
                                if (fp == fingerprint && address != null) trySend(address)
                            }
                        })
                    }
                    override fun onServiceLost(info: NsdServiceInfo) {}
                    override fun onDiscoveryStarted(serviceType: String) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                }
                nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
            }.first()
        }
        return listOfNotNull(host)
    }
}
