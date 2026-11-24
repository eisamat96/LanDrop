package dev.emili.landrop

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.plugins.origin
import io.ktor.server.response.respond
import co.touchlab.kermit.Logger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

private val log = Logger.withTag("LocalOnly")

/**
 * LanDrop is for the home network only. The desktop has a public IPv6 address and the server listens
 * on all interfaces, so whether the internet can reach it would otherwise depend on the router's IPv6
 * firewall. This refuses every connection that doesn't come from: loopback, private IPv4
 * (10/8, 172.16/12, 192.168/16), link-local (169.254/16, fe80::/10), IPv6 ULA (fc00::/7) or the same
 * IPv6 /64 as one of this machine's own addresses (the home LAN's public prefix).
 */
fun isLocalPeer(address: InetAddress, localV6Prefixes: Set<String>): Boolean {
    val a = unmapped(address)
    if (a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress) return true
    if (a is Inet6Address) {
        val b = a.address
        if ((b[0].toInt() and 0xFE) == 0xFC) return true // fc00::/7 unique local
        return prefix64(a) in localV6Prefixes
    }
    return false
}

/** ::ffff:192.168.1.5 → 192.168.1.5 (dual-stack sockets report IPv4 clients this way). */
internal fun unmapped(a: InetAddress): InetAddress {
    if (a !is Inet6Address) return a
    val b = a.address
    val mapped = (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1
    return if (mapped) Inet4Address.getByAddress(b.copyOfRange(12, 16)) else a
}

fun prefix64(a: Inet6Address): String = a.address.copyOfRange(0, 8).joinToString("") { "%02x".format(it) }

/** /64 prefixes of this machine's global IPv6 addresses (re-read periodically: they can change). */
internal object LocalPrefixes {
    @Volatile private var cached: Set<String> = emptySet()
    @Volatile private var readAt = 0L

    fun get(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - readAt > 60_000) {
            cached = runCatching {
                NetworkInterface.networkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet6Address>()
                    .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }.map(::prefix64).toSet()
            }.getOrDefault(cached)
            readAt = now
        }
        return cached
    }
}

/** Installs the local-only check in front of every route. */
fun Application.localOnly(allow: (InetAddress) -> Boolean = { isLocalPeer(it, LocalPrefixes.get()) }) {
    intercept(ApplicationCallPipeline.Plugins) {
        val remote = call.request.origin.remoteAddress
        // remoteAddress is the socket's literal IP here (no proxy), so this doesn't trigger DNS
        val ok = runCatching { allow(InetAddress.getByName(remote)) }.getOrDefault(false)
        if (!ok) {
            log.w { "Refused connection from non-local address $remote" }
            call.respond(HttpStatusCode.Forbidden)
            finish()
        }
    }
}
