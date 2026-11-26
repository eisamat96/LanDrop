package dev.emili.landrop.core

import kotlinx.serialization.Serializable

/** Wire constants shared by the desktop server and the phone client. */
object Protocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 47820
    const val SERVICE_TYPE = "_landrop._tcp"
    const val TXT_FINGERPRINT = "fp"
}

@Serializable
enum class Kind { TEXT, LINK, FILE }

@Serializable
data class PingResponse(
    val name: String,
    val version: Int = Protocol.VERSION,
    /** Wake ping: null = off (or an older desktop), true = the desktop needs this phone's push token, false = it has one. */
    val needsPushToken: Boolean? = null,
)

/** `POST /push-token`: where to send this phone's wake ping. */
@Serializable
data class PushTokenRequest(val token: String)

@Serializable
data class PairRequest(
    val code: String,
    val deviceName: String,
    /** Stable per-install id: pairing again replaces the old entry instead of adding a duplicate. */
    val deviceId: String? = null,
)

@Serializable
data class PairResponse(val token: String, val desktopName: String)

/** An item on the wire. For files the body travels separately (`GET`/`PUT /files/{id}`). */
@Serializable
data class ItemDto(
    val id: String,
    val createdAt: Long,
    val kind: Kind,
    val text: String? = null,
    val fileName: String? = null,
    val mime: String? = null,
    val size: Long? = null,
)

@Serializable
data class OutboxResponse(val items: List<ItemDto>)

/** Answer to the `GET /wait` long-poll: how many items wait for the phone (0 = timed out, nothing new). */
@Serializable
data class WaitResponse(val pending: Int)

/** How long the desktop holds a `/wait` request open before answering "nothing". */
const val WAIT_TIMEOUT_MS = 25_000L

@Serializable
data class AckRequest(val ids: List<String>)

/** Answer to `GET /files/{id}/upload`: bytes of an interrupted upload the desktop kept, to resume from (0 = start over). */
@Serializable
data class UploadStatus(val received: Long)
