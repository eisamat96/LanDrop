package dev.emili.landrop.core.net

import dev.emili.landrop.core.AckRequest
import dev.emili.landrop.core.ItemDto
import dev.emili.landrop.core.OutboxResponse
import dev.emili.landrop.core.PairRequest
import dev.emili.landrop.core.PairResponse
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.PushTokenRequest
import dev.emili.landrop.core.UploadStatus
import dev.emili.landrop.core.WaitResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import io.ktor.client.plugins.ClientRequestException
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Typed calls to one desktop. [base] is `https://host:port`. All calls need the TLS-pinned [client]. */
class LanDropApi(private val client: HttpClient, private val token: String?) {

    private fun HttpRequestBuilder.auth() { token?.let { bearerAuth(it) } }

    suspend fun ping(base: String): PingResponse = client.get("$base/ping") { auth() }.body()

    suspend fun pair(base: String, request: PairRequest): PairResponse = client.post("$base/pair") {
        contentType(ContentType.Application.Json)
        setBody(request)
    }.body()

    /** Tells the desktop to forget this phone (its token stops working). */
    suspend fun unpair(base: String) {
        client.post("$base/unpair") { auth() }
    }

    suspend fun registerPush(base: String, pushToken: String) {
        client.post("$base/push-token") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(PushTokenRequest(pushToken))
        }
    }

    suspend fun sendItem(base: String, item: ItemDto) {
        client.post("$base/items") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(item)
        }
    }

    /** Bytes of an earlier, interrupted upload of [id] the desktop kept. 0 when none, or from a desktop without resume. */
    suspend fun uploadStatus(base: String, id: String): Long = try {
        client.get("$base/files/$id/upload") { auth() }.body<UploadStatus>().received.coerceAtLeast(0)
    } catch (e: ClientRequestException) {
        0
    }

    /**
     * Sends the file from byte [offset] on (0 = whole file); [open] gets the same offset. [sha256] (hex, whole
     * file) lets the desktop check a resumed upload before keeping it: 422 if the bytes don't add up.
     */
    suspend fun uploadFile(
        base: String, item: ItemDto, offset: Long = 0, sha256: String? = null, onProgress: (Long) -> Unit = {},
        open: (offset: Long) -> InputStream,
    ) {
        client.put("$base/files/${item.id}") {
            auth()
            parameter("name", item.fileName)
            parameter("mime", item.mime)
            parameter("createdAt", item.createdAt)
            if (offset > 0) parameter("offset", offset)
            sha256?.let { parameter("sha256", it) }
            setBody(StreamContent({ open(offset) }, item.size?.let { it - offset }, item.mime, offset, onProgress))
        }
    }

    /** Long-poll; returns how many items wait for this phone (0 after the desktop's timeout). */
    suspend fun waitForItems(base: String): Int = client.get("$base/wait") { auth() }.body<WaitResponse>().pending

    suspend fun outbox(base: String): List<ItemDto> = client.get("$base/outbox") { auth() }.body<OutboxResponse>().items

    /**
     * Streams the file into the stream [open] returns, asking for it from byte [from] on (resume).
     * [open] gets where the desktop really starts: [from], or 0 when it sent the whole file (old desktop).
     * Never holds the whole file in memory. Returns that start offset.
     */
    suspend fun download(base: String, id: String, from: Long = 0, open: (start: Long) -> OutputStream): Long =
        client.prepareGet("$base/files/$id") {
            auth()
            if (from > 0) header(HttpHeaders.Range, "bytes=$from-")
        }.execute { response ->
            val start = if (from > 0 && response.status == HttpStatusCode.PartialContent) from else 0L
            val channel = response.bodyAsChannel()
            // Big buffers on both sides: Android's MediaStore files sit behind FUSE, where every small write is a round trip
            BufferedOutputStream(open(start), IO_BUFFER).use { out ->
                val buffer = ByteArray(IO_BUFFER)
                while (true) {
                    val n = channel.readAvailable(buffer, 0, buffer.size)
                    if (n < 0) break
                    if (n > 0) out.write(buffer, 0, n)
                }
            }
            start
        }

    suspend fun ack(base: String, ids: List<String>) {
        if (ids.isEmpty()) return
        client.post("$base/ack") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(AckRequest(ids))
        }
    }
}

private class StreamContent(
    private val open: () -> InputStream,
    override val contentLength: Long?,
    mime: String?,
    private val offset: Long,
    private val onProgress: (Long) -> Unit,
) : OutgoingContent.WriteChannelContent() {
    override val contentType: ContentType =
        mime?.let { runCatching { ContentType.parse(it) }.getOrNull() } ?: ContentType.Application.OctetStream

    override suspend fun writeTo(channel: ByteWriteChannel) {
        open().use { input ->
            val buffer = ByteArray(IO_BUFFER)
            var sent = offset
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                channel.writeFully(buffer, 0, n)
                sent += n
                onProgress(sent)
            }
        }
    }
}

/** Read/write chunk for file bodies. */
const val IO_BUFFER = 1024 * 1024

/** Counts bytes written through it, starting at [start] (download progress, resumed downloads). */
class CountingOutputStream(private val out: OutputStream, start: Long = 0, private val onProgress: (Long) -> Unit) : OutputStream() {
    private var count = start
    override fun write(b: Int) { out.write(b); count++; onProgress(count) }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len; onProgress(count) }
    override fun flush() = out.flush()
    override fun close() = out.close()
}
