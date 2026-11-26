package dev.emili.landrop.core.sync

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.PairRequest
import dev.emili.landrop.core.PairingLink
import dev.emili.landrop.core.TransferTracker
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.LanDropDatabase
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.core.db.toIncoming
import dev.emili.landrop.core.net.CountingOutputStream
import dev.emili.landrop.core.net.IO_BUFFER
import dev.emili.landrop.core.net.LanDropApi
import dev.emili.landrop.core.net.PinMismatchException
import dev.emili.landrop.core.net.pinnedHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Where the phone keeps file bodies. Android: cache copy or the picked document for outgoing, MediaStore for incoming. */
interface FileStore {
    /** Reads the outgoing file from byte [offset] on (upload resume). */
    fun openOutgoing(localPath: String, offset: Long = 0): InputStream
    fun deleteOutgoing(localPath: String)
    /** The incoming file for item [itemId]: a new one, or the unfinished one an interrupted download left. */
    fun createIncoming(itemId: String, fileName: String, mime: String?): IncomingFile
}

interface IncomingFile {
    /** Bytes already there from an interrupted download (0 for a new file). */
    val existing: Long
    /** Writes from byte [offset] on: [existing] appends, 0 starts over. */
    fun open(offset: Long): OutputStream
    /** Makes the file visible and returns its location (stored as the item's localPath). */
    fun commit(): String
    /** Deletes it, partial bytes included. */
    fun abort()
}

/** Files at least this big make the sync ask to keep running in the foreground (screen off, app closed). */
const val LARGE_TRANSFER_BYTES = 8L * 1024 * 1024

sealed interface SyncResult {
    data object NotPaired : SyncResult
    data object Unreachable : SyncResult
    data object Unauthorized : SyncResult
    /** Only an unexpected certificate answered. Never trusted automatically: the user has to pair again. */
    data object IdentityChanged : SyncResult
    data class Done(val desktop: String, val sent: Int, val received: List<ItemEntity>, val failed: Int) : SyncResult
}

private const val DESKTOP_ID = "desktop"
private val log = Logger.withTag("Sync")

/**
 * The phone's whole sync, used by every trigger (app open, share, tile, periodic worker):
 * find the desktop → push pending OUT items → pull its outbox → ack. Safe to call concurrently
 * (serialized) and to retry at any point, because every item id is idempotent on both ends.
 */
class SyncEngine(
    private val db: LanDropDatabase,
    private val files: FileStore,
    /** Extra addresses to try (mDNS on Android), given the paired desktop. */
    private val discover: suspend (PeerEntity) -> List<String> = { emptyList() },
    private val clientFactory: (fingerprint: String) -> HttpClient = ::pinnedHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    /** This phone's FCM token; only asked for when the paired desktop has the wake ping on. */
    private val pushToken: suspend () -> String? = { null },
) {
    private val mutex = Mutex()

    /** File transfers in progress (both directions), for progress bars. */
    val transfers = TransferTracker()

    suspend fun desktop(): PeerEntity? = db.peers().all().firstOrNull { it.id == DESKTOP_ID }

    /** Pairs with the desktop in [link], replacing any previous pairing. Returns the desktop name. */
    suspend fun pair(link: PairingLink, deviceName: String, deviceId: String? = null): String = withContext(Dispatchers.IO) {
        clientFactory(link.fingerprint).use { client ->
            val api = LanDropApi(client, token = null)
            var last: Exception? = null
            for (host in link.hosts) {
                val base = "https://${hostPort(host, link.port)}"
                try {
                    val response = api.pair(base, PairRequest(link.code, deviceName, deviceId))
                    db.peers().upsert(
                        PeerEntity(
                            id = DESKTOP_ID, name = response.desktopName, fingerprint = link.fingerprint,
                            token = response.token, hosts = link.hosts.joinToString(","), port = link.port,
                            lastHost = host, lastSeen = now(), pairedAt = now(),
                        ),
                    )
                    return@withContext response.desktopName
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ClientRequestException) {
                    throw PairingException(if (e.response.status == HttpStatusCode.Forbidden) "Pairing code expired, show a new QR" else "Pairing failed: ${e.response.status}")
                } catch (e: Exception) {
                    last = e
                }
            }
            val cause = generateSequence(last as Throwable?) { it.cause }.lastOrNull()
            throw PairingException("Desktop not reachable on this network (${cause?.let { "${it::class.simpleName}: ${it.message}" } ?: "no address"})", last)
        }
    }

    /** Forgets the desktop; also tells it to drop this phone when it's reachable (best effort, short timeout). */
    suspend fun unpair() = withContext(Dispatchers.IO) {
        val peer = desktop() ?: return@withContext
        runCatching {
            withTimeout(4000) {
                clientFactory(peer.fingerprint).use { client ->
                    val api = LanDropApi(client, peer.token)
                    findDesktop(api, peer)?.let { api.unpair(it.base) }
                }
            }
        }
        db.peers().delete(peer)
    }

    /**
     * [onLargeTransfer] runs before each file of [LARGE_TRANSFER_BYTES] or more (or of unknown size) moves,
     * with its name: Android uses it to become a foreground service and hold the Wi-Fi awake.
     */
    suspend fun syncNow(onLargeTransfer: suspend (name: String) -> Unit = {}): SyncResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val peer = desktop() ?: return@withContext SyncResult.NotPaired
            clientFactory(peer.fingerprint).use { client ->
                val api = LanDropApi(client, peer.token)
                try {
                    val found = findDesktop(api, peer) ?: return@withContext SyncResult.Unreachable
                    val base = found.base
                    val (sent, failed) = push(api, base, peer, onLargeTransfer)
                    val received = pull(api, base, peer, onLargeTransfer)
                    registerPush(api, found, peer)
                    SyncResult.Done(peer.name, sent, received, failed)
                } catch (e: ClientRequestException) {
                    if (e.response.status == HttpStatusCode.Unauthorized) SyncResult.Unauthorized else throw e
                } catch (e: IdentityChangedException) {
                    SyncResult.IdentityChanged
                }
            }
        }
    }

    /**
     * Keeps a long-poll open to the desktop and calls [onPending] whenever it has items queued for
     * this phone. Meant to run only while the app is on screen; runs until cancelled.
     * Unreachable desktop or an old desktop without `/wait`: retries every [retryMs].
     */
    suspend fun watch(retryMs: Long = 15_000, onPending: suspend () -> Unit) = withContext(Dispatchers.IO) {
        while (true) {
            val peer = desktop()
            if (peer == null) { delay(retryMs); continue }
            val pending = try {
                clientFactory(peer.fingerprint).use { client ->
                    val api = LanDropApi(client, peer.token)
                    findDesktop(api, peer)?.let { api.waitForItems(it.base) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.d { "watch: ${e::class.simpleName}" }
                null
            }
            when {
                pending == null -> delay(retryMs)
                pending > 0 -> {
                    onPending()
                    delay(1_500) // let the sync ack before asking again
                }
            }
        }
    }

    /** Last known address first (cheap), then mDNS (handles DHCP changes), then the QR addresses. */
    private suspend fun findDesktop(api: LanDropApi, peer: PeerEntity): Found? {
        var mismatch = false
        val onMismatch = { mismatch = true }
        peer.lastHost?.let { host -> tryHost(api, peer, host, onMismatch)?.let { return it } }
        val discovered = runCatching { discover(peer) }.getOrDefault(emptyList())
        val rest = (discovered + peer.hosts.split(',')).map { it.trim() }
            .filter { it.isNotEmpty() && it != peer.lastHost }.distinct()
        for (host in rest) tryHost(api, peer, host, onMismatch)?.let { return it }
        if (mismatch) throw IdentityChangedException()
        return null
    }

    private suspend fun tryHost(api: LanDropApi, peer: PeerEntity, host: String, onMismatch: () -> Unit): Found? {
        val base = "https://${hostPort(host, peer.port)}"
        return try {
            val ping = api.ping(base)
            db.peers().seen(peer.id, host, now())
            // The desktop may have been renamed since pairing
            if (ping.name.isNotBlank() && ping.name != peer.name) db.peers().rename(peer.id, ping.name)
            Found(base, ping.needsPushToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ClientRequestException) {
            if (e.response.status == HttpStatusCode.Unauthorized) throw e
            null
        } catch (e: Exception) {
            if (generateSequence(e as Throwable?) { it.cause }.any { it is PinMismatchException }) onMismatch()
            log.d { "Desktop not at $host: ${e::class.simpleName}" }
            null
        }
    }

    /** Best effort: the items are already through, so a failure here only means no wake ping yet. */
    private suspend fun registerPush(api: LanDropApi, found: Found, peer: PeerEntity) {
        val needed = found.needsPushToken ?: return
        try {
            val token = pushToken() ?: return
            if (!needed && token == peer.pushToken) return
            api.registerPush(found.base, token)
            db.peers().setPushToken(peer.id, token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "Push token not registered: ${e::class.simpleName}" }
        }
    }

    private suspend fun push(api: LanDropApi, base: String, peer: PeerEntity, onLarge: suspend (String) -> Unit): Pair<Int, Int> {
        var sent = 0
        var failed = 0
        for (item in db.items().pendingOut()) {
            try {
                if (item.kind == Kind.FILE) {
                    val path = item.localPath ?: error("File is gone")
                    val name = item.fileName ?: "file"
                    if (isLarge(item.size)) onLarge(name)
                    val size = item.size
                    // Resume what an interrupted attempt left on the desktop, if it's a sane amount
                    val kept = api.uploadStatus(base, item.id).takeIf { size != null && it in 1 until size } ?: 0
                    suspend fun upload(offset: Long) {
                        // Resuming joins bytes from two attempts: the desktop checks the result against the whole file's hash
                        val hash = if (offset > 0) files.openOutgoing(path, 0).use(::sha256Hex) else null
                        api.uploadFile(base, item.toDto(), offset, hash, onProgress = { transfers.progress(item.id, name, it, size, incoming = false) }) {
                            files.openOutgoing(path, it)
                        }
                    }
                    try {
                        try {
                            upload(kept)
                        } catch (e: ClientRequestException) {
                            // The desktop's partial copy no longer matches (409) or didn't add up (422): send it all again
                            val restart = e.response.status == HttpStatusCode.Conflict || e.response.status == HttpStatusCode.UnprocessableEntity
                            if (kept > 0 && restart) upload(0) else throw e
                        }
                    } finally {
                        transfers.finished(item.id)
                    }
                    db.items().update(item.copy(delivered = true, deliveredAt = now(), error = null, localPath = null))
                    runCatching { files.deleteOutgoing(path) }
                } else {
                    api.sendItem(base, item.toDto())
                    db.items().markDelivered(listOf(item.id), now())
                }
                sent++
            } catch (e: CancellationException) {
                throw e
            } catch (e: ClientRequestException) {
                if (e.response.status == HttpStatusCode.Unauthorized) throw e
                failed++
                db.items().setError(item.id, "Desktop refused it (${e.response.status.value})")
            } catch (e: Exception) {
                failed++
                db.items().setError(item.id, e.message ?: e::class.simpleName)
                log.w(e) { "Upload of ${item.id} failed" }
            }
        }
        return sent to failed
    }

    private suspend fun pull(api: LanDropApi, base: String, peer: PeerEntity, onLarge: suspend (String) -> Unit): List<ItemEntity> {
        val received = mutableListOf<ItemEntity>()
        val acked = mutableListOf<String>()
        for (dto in api.outbox(base)) {
            if (db.items().get(dto.id) != null) { // got it before, the ack was lost
                acked += dto.id
                continue
            }
            try {
                val location = if (dto.kind == Kind.FILE) {
                    val name = dto.fileName ?: "file"
                    if (isLarge(dto.size)) onLarge(name)
                    val incoming = files.createIncoming(dto.id, name, dto.mime)
                    try {
                        // Resume an interrupted download; anything odd (bigger than the file, unknown size) starts over
                        val from = incoming.existing.takeIf { dto.size != null && it in 1 until dto.size!! } ?: 0
                        try {
                            api.download(base, dto.id, from) { start ->
                                CountingOutputStream(incoming.open(start), start) { transfers.progress(dto.id, name, it, dto.size, incoming = true) }
                            }
                        } finally {
                            transfers.finished(dto.id)
                        }
                        incoming.commit()
                    } catch (e: CancellationException) {
                        throw e // the sync was stopped: keep the partial file, the next sync resumes it
                    } catch (e: IOException) {
                        throw e // network cut: same
                    } catch (e: Throwable) {
                        runCatching { incoming.abort() }
                        throw e
                    }
                } else null
                val item = dto.toIncoming(peer.name, location, now())
                db.items().insert(item)
                received += item
                acked += dto.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w(e) { "Download of ${dto.id} failed" } // not acked: retried next sync
            }
        }
        api.ack(base, acked)
        return received
    }
}

/** Where the paired desktop answered, and what it said about the wake ping. */
private class Found(val base: String, val needsPushToken: Boolean?)

private class IdentityChangedException : Exception()

class PairingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** IPv6 literals need brackets in URLs. */
private fun sha256Hex(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(IO_BUFFER)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun isLarge(size: Long?) = size == null || size >= LARGE_TRANSFER_BYTES

internal fun hostPort(host: String, port: Int) = if (':' in host) "[$host]:$port" else "$host:$port"
