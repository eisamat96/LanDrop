package dev.emili.landrop

import dev.emili.landrop.core.net.LanDropJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The parts of a Google service account key that sending needs. Its URLs are ignored: the hosts are fixed below. */
class ServiceAccount(val projectId: String, val email: String, val key: RSAPrivateKey) {
    companion object {
        @Serializable
        private class KeyFile(
            @SerialName("project_id") val projectId: String,
            @SerialName("client_email") val email: String,
            @SerialName("private_key") val privateKey: String,
        )

        /** Null when there is no usable key: the wake ping is then off. */
        fun load(file: File): ServiceAccount? = runCatching { parse(file.readText()) }.getOrNull()

        internal fun parse(json: String): ServiceAccount {
            val k = LanDropJson.decodeFromString<KeyFile>(json)
            require(Regex("[a-z0-9-]{4,64}").matches(k.projectId))
            val der = Base64.getMimeDecoder().decode(k.privateKey.lines().filterNot { it.startsWith("-----") }.joinToString(""))
            return ServiceAccount(k.projectId, k.email, KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateKey)
        }
    }

    /** Signed request for an access token that can only use FCM. */
    internal fun assertion(nowSeconds: Long): String {
        val header = buildJsonObject { put("alg", "RS256"); put("typ", "JWT") }
        val claims = buildJsonObject {
            put("iss", email)
            put("scope", "https://www.googleapis.com/auth/firebase.messaging")
            put("aud", FcmSender.TOKEN_URL)
            put("iat", nowSeconds)
            put("exp", nowSeconds + 3600)
        }
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val unsigned = listOf(header, claims).joinToString(".") { encoder.encodeToString(it.toString().toByteArray()) }
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(key); update(unsigned.toByteArray()); sign() }
        return "$unsigned.${encoder.encodeToString(signature)}"
    }
}

/**
 * Sends the empty wake ping through FCM HTTP v1. This is the only code that talks to the internet: normal CA
 * validation, fixed Google hosts, no redirects. Never log the push token, the access token or a response body.
 */
class FcmSender(
    private val account: ServiceAccount,
    private val tokenUrl: String = TOKEN_URL,
    private val fcmUrl: String = FCM_URL,
    private val now: () -> Long = System::currentTimeMillis,
) : PushSender {
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).followRedirects(false).build()
    }
    private val mutex = Mutex()
    private var access: Pair<String, Long>? = null // token to expiry

    override suspend fun send(token: String): PushResult = withContext(Dispatchers.IO) {
        val bearer = accessToken() ?: return@withContext PushResult.Failed("sign-in")
        val body = buildJsonObject {
            putJsonObject("message") {
                put("token", token)
                putJsonObject("data") { put("t", "sync") }
                putJsonObject("android") {
                    put("priority", "HIGH")
                    put("collapse_key", "sync")
                    put("ttl", "3600s")
                }
            }
        }
        val request = Request.Builder()
            .url("$fcmUrl/v1/projects/${account.projectId}/messages:send")
            .header("Authorization", "Bearer $bearer")
            .post(body.toString().toRequestBody(JSON))
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> PushResult.Sent
                response.code == 404 -> PushResult.Unregistered
                else -> {
                    if (response.code == 401) mutex.withLock { access = null }
                    PushResult.Failed("http ${response.code}")
                }
            }
        }
    }

    private suspend fun accessToken(): String? = mutex.withLock {
        access?.takeIf { it.second > now() }?.let { return it.first }
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer")
            .add("assertion", account.assertion(now() / 1000))
            .build()
        client.newCall(Request.Builder().url(tokenUrl).post(form).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val json = LanDropJson.parseToJsonElement(response.body.string()).jsonObject
            val token = json["access_token"]?.jsonPrimitive?.content ?: return null
            val seconds = json["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0
            access = token to now() + (seconds - 120) * 1000
            token
        }
    }

    companion object {
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val FCM_URL = "https://fcm.googleapis.com"
        private val JSON = "application/json".toMediaType()
    }
}
