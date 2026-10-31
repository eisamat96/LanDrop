package dev.emili.landrop.core

import io.ktor.http.encodeURLParameter
import io.ktor.http.parseQueryString

/**
 * What the desktop's pairing QR encodes:
 * `landrop://pair?h=<ip,ip>&p=<port>&fp=<sha256 hex>&c=<one-time code>&n=<desktop name>`.
 */
data class PairingLink(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val code: String,
    val desktopName: String,
) {
    fun toUri(): String =
        "$PREFIX?h=${hosts.joinToString(",")}&p=$port&fp=$fingerprint&c=$code&n=${desktopName.encodeURLParameter()}"

    companion object {
        const val PREFIX = "landrop://pair"
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        fun parse(raw: String): PairingLink? {
            val s = raw.trim()
            if (!s.startsWith("$PREFIX?")) return null
            val q = parseQueryString(s.substringAfter('?'))
            val hosts = q["h"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val fp = q["fp"]?.lowercase()?.takeIf { HEX64.matches(it) } ?: return null
            val code = q["c"]?.takeIf { it.isNotBlank() } ?: return null
            if (hosts.isEmpty()) return null
            return PairingLink(hosts, port, fp, code, q["n"] ?: "Desktop")
        }
    }
}
