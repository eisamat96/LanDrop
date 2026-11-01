package dev.emili.landrop

import java.net.Inet6Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalOnlyTest {
    private val home = setOf(prefix64(InetAddress.getByName("2001:db8:1234:5600::1") as Inet6Address))
    private fun local(ip: String) = isLocalPeer(InetAddress.getByName(ip), home)

    @Test fun homeNetworkIsAllowed() {
        listOf(
            "127.0.0.1", "::1", "192.168.1.131", "10.0.2.2", "172.20.0.5", "169.254.10.1", "fe80::1",
            "fd12:3456::7", "::ffff:192.168.1.131", "2001:db8:1234:5600:abcd::42",
        ).forEach { assertTrue(local(it), it) }
    }

    @Test fun internetIsRefused() {
        listOf("8.8.8.8", "203.0.113.7", "::ffff:8.8.8.8", "2001:db8:1234:5601::1", "2001:4860:4860::8888", "100.64.0.1")
            .forEach { assertFalse(local(it), it) }
    }
}
