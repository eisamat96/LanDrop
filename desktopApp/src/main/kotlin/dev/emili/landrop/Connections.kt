package dev.emili.landrop

import io.ktor.server.netty.NettyApplicationEngine
import io.netty.buffer.ByteBuf
import io.netty.channel.Channel
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.handler.ssl.SslHandshakeCompletionEvent
import io.netty.util.AttributeKey
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** One TCP connection, from accept to close. */
class Connection(val id: Long, val ip: String, val port: Int, val openedAt: Long, private val channel: Channel? = null) {
    val bytesIn = AtomicLong()
    val bytesOut = AtomicLong()
    val requests = AtomicInteger()
    @Volatile var tlsDone = false
    @Volatile var tlsFailed = false

    /** Ends it now: a stalled transfer, or one a newer attempt of the same upload replaces. */
    fun close() {
        channel?.close()
    }

    /** Ktor keeps a connection open while its request body is unread; this ends it after the answer had time to go out. */
    fun closeSoon() {
        channel?.let { it.eventLoop().schedule({ it.close() }, 300, TimeUnit.MILLISECONDS) }
    }
}

/**
 * Sees every TCP connection before TLS: closes the ones that aren't from the home network and audits the
 * rest, including port scans and failed handshakes that never become an HTTP request.
 */
class ConnectionGuard(
    private val audit: AuditSink,
    private val allow: (InetAddress) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val open = ConcurrentHashMap<String, Connection>()

    /** The connection an HTTP call came through. */
    fun find(ip: String, port: Int): Connection? = open["${canonical(ip)}|$port"]

    fun install(configuration: NettyApplicationEngine.Configuration) {
        configuration.configureBootstrap = { handler(Acceptor()) }
        configuration.channelPipelineConfig = { addLast("landrop-tls", Watcher()) }
    }

    /** On the listening channel: each read is a freshly accepted, not yet registered, connection. */
    @ChannelHandler.Sharable
    private inner class Acceptor : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            val child = msg as? Channel ?: return ctx.fireChannelRead(msg).let { }
            val remote = child.remoteAddress() as? InetSocketAddress
            val address = remote?.address
            val ok = address != null && runCatching { allow(address) }.getOrDefault(false)
            if (!ok) {
                audit.event("conn.refused", "ip" to address?.let(::ipText), "port" to remote?.port, "reason" to "non-local")
                child.unsafe().closeForcibly()
                return
            }
            val conn = Connection(ids.incrementAndGet(), ipText(address), remote.port, now(), child)
            child.attr(KEY).set(conn)
            child.pipeline().addFirst("landrop-bytes", ByteCounter(conn))
            open["${conn.ip}|${conn.port}"] = conn
            audit.event("conn.open", "conn" to conn.id, "ip" to conn.ip, "port" to conn.port)
            child.closeFuture().addListener { closed(conn) }
            ctx.fireChannelRead(msg)
        }
    }

    private fun closed(conn: Connection) {
        open.remove("${conn.ip}|${conn.port}", conn)
        // Closed before TLS finished and no handshake error was reported: a port scan or a non-TLS client
        if (!conn.tlsDone && !conn.tlsFailed) {
            audit.event("tls.failed", "conn" to conn.id, "ip" to conn.ip, "error" to "closed before handshake")
        }
        audit.event(
            "conn.close", "conn" to conn.id, "ip" to conn.ip, "ms" to now() - conn.openedAt,
            "in" to conn.bytesIn.get(), "out" to conn.bytesOut.get(), "requests" to conn.requests.get(),
        )
    }

    private class ByteCounter(private val conn: Connection) : ChannelDuplexHandler() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            if (msg is ByteBuf) conn.bytesIn.addAndGet(msg.readableBytes().toLong())
            ctx.fireChannelRead(msg)
        }

        override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
            if (msg is ByteBuf) conn.bytesOut.addAndGet(msg.readableBytes().toLong())
            ctx.write(msg, promise)
        }
    }

    private inner class Watcher : ChannelInboundHandlerAdapter() {
        override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
            if (evt is SslHandshakeCompletionEvent) {
                val conn = ctx.channel().attr(KEY).get()
                if (evt.isSuccess) {
                    conn?.tlsDone = true
                } else if (conn != null && !conn.tlsFailed) {
                    conn.tlsFailed = true
                    audit.event("tls.failed", "conn" to conn.id, "ip" to conn.ip, "error" to describe(evt.cause()))
                }
            }
            ctx.fireUserEventTriggered(evt)
        }

        override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
            val conn = ctx.channel().attr(KEY).get()
            // A failed handshake also arrives here; it's already audited above
            if (conn != null && conn.tlsDone) audit.event("conn.error", "conn" to conn.id, "ip" to conn.ip, "error" to describe(cause))
            ctx.close()
        }
    }

    private fun describe(t: Throwable?): String {
        val root = generateSequence(t) { it.cause }.lastOrNull() ?: return "unknown"
        return "${root::class.simpleName}: ${root.message.orEmpty().take(120)}"
    }

    companion object {
        /** Shared, so ids stay unique when the server restarts after an identity renewal. */
        private val ids = AtomicLong()
        private val KEY: AttributeKey<Connection> = AttributeKey.valueOf("landrop.connection")

        /** IPv4-mapped addresses as IPv4, no scope id, so the same client always looks the same. */
        fun ipText(a: InetAddress): String = unmapped(a).hostAddress.substringBefore('%')

        /** [ip] must be a literal (never resolves names). */
        fun canonical(ip: String): String = runCatching { ipText(InetAddress.getByName(ip.substringBefore('%'))) }.getOrDefault(ip)
    }
}
