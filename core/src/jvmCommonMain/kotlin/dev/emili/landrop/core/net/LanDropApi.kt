package dev.emili.landrop.core.net

import dev.emili.landrop.core.AckRequest
import dev.emili.landrop.core.ItemDto
import dev.emili.landrop.core.OutboxResponse
import dev.emili.landrop.core.PairRequest
import dev.emili.landrop.core.PairResponse
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.PushTokenRequest
import dev.emili.landrop.core.WaitResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import io.ktor.utils.io.writeFully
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

    suspend fun uploadFile(base: String, item: ItemDto, onProgress: (Long) -> Unit = {}, open: () -> InputStream) {
        client.put("$base/files/${item.id}") {
            auth()
            parameter("name", item.fileName)
            parameter("mime", item.mime)
            parameter("createdAt", item.createdAt)
            setBody(StreamContent(open, item.size, item.mime, onProgress))
        }
    }

    /** Long-poll; returns how many items wait for this phone (0 after the desktop's timeout). */
    suspend fun waitForItems(base: String): Int = client.get("$base/wait") { auth() }.body<WaitResponse>().pending

    suspend fun outbox(base: String): List<ItemDto> = client.get("$base/outbox") { auth() }.body<OutboxResponse>().items

    /** Streams the body into [output]; never holds the whole file in memory. */
    suspend fun download(base: String, id: String, output: OutputStream): Long =
        client.prepareGet("$base/files/$id") { auth() }.execute { it.bodyAsChannel().copyTo(output) }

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
    private val onProgress: (Long) -> Unit,
) : OutgoingContent.WriteChannelContent() {
    override val contentType: ContentType =
        mime?.let { runCatching { ContentType.parse(it) }.getOrNull() } ?: ContentType.Application.OctetStream

    override suspend fun writeTo(channel: ByteWriteChannel) {
        open().use { input ->
            val buffer = ByteArray(64 * 1024)
            var sent = 0L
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

/** Counts bytes written through it (download progress). */
class CountingOutputStream(private val out: OutputStream, private val onProgress: (Long) -> Unit) : OutputStream() {
    private var count = 0L
    override fun write(b: Int) { out.write(b); count++; onProgress(count) }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len; onProgress(count) }
    override fun flush() = out.flush()
    override fun close() = out.close()
}
