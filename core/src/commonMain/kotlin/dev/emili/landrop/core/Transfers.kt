package dev.emili.landrop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** A file transfer in flight. [fraction] is 0..1; [incoming] = arriving at this device. */
data class Transfer(val id: String, val name: String, val fraction: Float, val incoming: Boolean)

/** Live progress of file transfers, keyed by item id. Updates are throttled to whole percents. */
class TransferTracker {
    private val _transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    val transfers: StateFlow<Map<String, Transfer>> = _transfers

    fun progress(id: String, name: String, done: Long, total: Long?, incoming: Boolean) {
        val fraction = if (total == null || total <= 0) 0f else (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
        val current = _transfers.value[id]
        if (current != null && (current.fraction * 100).toInt() == (fraction * 100).toInt()) return
        _transfers.update { it + (id to Transfer(id, name, fraction, incoming)) }
    }

    fun finished(id: String) = _transfers.update { it - id }
}

/** "Receiving a.jpg… 42%" for the transfers arriving here, or null. */
fun incomingBanner(transfers: Map<String, Transfer>): String? {
    val incoming = transfers.values.filter { it.incoming }
    if (incoming.isEmpty()) return null
    val first = incoming.first()
    val more = if (incoming.size > 1) " (+${incoming.size - 1} more)" else ""
    return "Receiving ${first.name}… ${(first.fraction * 100).toInt()}%$more"
}
