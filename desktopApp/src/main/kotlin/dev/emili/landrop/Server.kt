package dev.emili.landrop

import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.net.LanDropJson
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

/** HTTPS-only server: there is no plain HTTP connector at all. */
fun startServer(identity: Identity, port: Int, desktopName: String) = embeddedServer(
    Netty,
    configure = {
        sslConnector(
            keyStore = identity.keyStore,
            keyAlias = Identity.ALIAS,
            keyStorePassword = { Identity.PASSWORD.toCharArray() },
            privateKeyPassword = { Identity.PASSWORD.toCharArray() },
        ) {
            this.port = port
            host = "0.0.0.0"
        }
    },
    module = { landropModule(desktopName) },
).start(wait = false)

fun Application.landropModule(desktopName: String) {
    install(ContentNegotiation) { json(LanDropJson) }
    routing {
        get("/ping") { call.respond(PingResponse(desktopName)) }
    }
}

typealias LanDropServer = EmbeddedServer<*, *>
