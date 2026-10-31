package dev.emili.landrop.core

import kotlinx.serialization.Serializable

/** Wire constants shared by the desktop server and the phone client. */
object Protocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 47820
    const val SERVICE_TYPE = "_landrop._tcp"
}

@Serializable
data class PingResponse(val name: String, val version: Int = Protocol.VERSION)
