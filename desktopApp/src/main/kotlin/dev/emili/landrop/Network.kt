package dev.emili.landrop

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.Protocol
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.concurrent.thread

private val VIRTUAL = listOf("docker", "virbr", "veth", "br-", "podman", "tun", "tap", "wg", "proton", "vboxnet", "vmnet")

/** Private IPv4 addresses on real interfaces: what the phone can reach on the same Wi-Fi. */
fun lanAddresses(): List<InetAddress> = NetworkInterface.networkInterfaces().toList()
    .filter { it.isUp && !it.isLoopback && !it.isVirtual && VIRTUAL.none { v -> it.name.startsWith(v) } }
    .flatMap { it.inetAddresses.toList() }
    .filter { it is Inet4Address && it.isSiteLocalAddress }

/** Advertises `_landrop._tcp` on each LAN address so the phone finds the desktop after a DHCP change. */
class MdnsAdvertiser(private val name: String, private val port: Int, private val fingerprint: String) {
    private val instances = mutableListOf<JmDNS>()

    fun start() = thread(name = "mdns", isDaemon = true) {
        for (address in lanAddresses()) {
            try {
                val jmdns = JmDNS.create(address, name)
                jmdns.registerService(
                    ServiceInfo.create("${Protocol.SERVICE_TYPE}.local.", name, port, 0, 0, mapOf(Protocol.TXT_FINGERPRINT to fingerprint)),
                )
                synchronized(instances) { instances += jmdns }
                Logger.i { "mDNS: advertising on ${address.hostAddress}" }
            } catch (e: Exception) {
                Logger.w(e) { "mDNS failed on ${address.hostAddress}" }
            }
        }
    }

    fun stop() = synchronized(instances) {
        instances.forEach { runCatching { it.close() } }
        instances.clear()
    }
}
