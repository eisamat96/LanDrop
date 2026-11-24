package dev.emili.landrop

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.db.LanDropDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

sealed interface PushResult {
    data object Sent : PushResult
    /** The phone no longer has that token (reinstalled, data cleared). */
    data object Unregistered : PushResult
    /** [reason] is an HTTP status or exception name, safe to log. */
    data class Failed(val reason: String) : PushResult
}

fun interface PushSender {
    suspend fun send(token: String): PushResult
}

/**
 * Wakes a phone that isn't connected when something is queued for it. The ping carries no data: the phone
 * answers it by syncing over the LAN as usual. At most one ping per phone until it collects its outbox.
 */
class WakePing(
    private val db: LanDropDatabase,
    private val sender: PushSender,
    private val audit: AuditSink = NoAudit,
    /** A connected phone (`/wait` open) collects by itself; others are pinged after this. */
    private val settleMs: Long = 2_000,
    /** A phone that looked connected but hasn't collected by then is pinged too: its `/wait` can outlive the app. */
    private val connectedMs: Long = 8_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val waiting = ConcurrentHashMap<String, Int>()
    private val lastWait = ConcurrentHashMap<String, Long>()
    private val lastCollected = ConcurrentHashMap<String, Long>()
    private val pinged = ConcurrentHashMap.newKeySet<String>()

    fun waitOpened(peerId: String) { waiting.merge(peerId, 1, Int::plus) }

    fun waitClosed(peerId: String) {
        waiting.computeIfPresent(peerId) { _, n -> (n - 1).takeIf { it > 0 } }
        lastWait[peerId] = now()
    }

    /** The phone asked for its outbox: it's awake, so the next item may ping again. */
    fun collected(peerId: String) {
        lastCollected[peerId] = now()
        pinged -= peerId
    }

    fun start(scope: CoroutineScope): Job = scope.launch {
        var last = 0
        var job: Job? = null
        db.items().observeDeliverableOut().collect { count ->
            if (count > last) { // several files dropped at once end up as one ping
                job?.cancel()
                job = launch { ping(now()) }
            }
            last = count
        }
    }

    private suspend fun ping(queuedAt: Long) {
        val connected = db.peers().all().map { it.id }.filter { waiting.containsKey(it) || now() - (lastWait[it] ?: 0) < RECENT_WAIT_MS }.toSet()
        delay(settleMs)
        pingIdle(queuedAt) { it !in connected }
        if (connected.isEmpty()) return
        delay((connectedMs - settleMs).coerceAtLeast(0))
        pingIdle(queuedAt) { it in connected }
    }

    private suspend fun pingIdle(queuedAt: Long, filter: (String) -> Boolean) = withContext(NonCancellable) {
        if (db.items().pendingOut().none { it.error == null }) return@withContext
        for (peer in db.peers().all()) {
            val token = peer.pushToken ?: continue
            if (!filter(peer.id) || (lastCollected[peer.id] ?: 0) >= queuedAt || !pinged.add(peer.id)) continue
            val result = try {
                sender.send(token)
            } catch (e: Exception) {
                PushResult.Failed(e::class.simpleName ?: "error")
            }
            when (result) {
                PushResult.Sent -> audit.event("push.sent", "peer" to peer.name, "peerId" to peer.id)
                PushResult.Unregistered -> {
                    pinged -= peer.id
                    db.peers().setPushToken(peer.id, null) // asked for again on its next sync
                    audit.event("push.failed", "peer" to peer.name, "peerId" to peer.id, "reason" to "unregistered")
                }
                is PushResult.Failed -> {
                    pinged -= peer.id // the next item tries again; the 15 min sync still covers this one
                    Logger.w { "Wake ping failed: ${result.reason}" }
                    audit.event("push.failed", "peer" to peer.name, "peerId" to peer.id, "reason" to result.reason)
                }
            }
        }
    }

    companion object {
        private const val RECENT_WAIT_MS = 3_000L
        private val TOKEN = Regex("[A-Za-z0-9_:\\-]{32,1024}")

        fun isToken(token: String) = TOKEN.matches(token)
    }
}
