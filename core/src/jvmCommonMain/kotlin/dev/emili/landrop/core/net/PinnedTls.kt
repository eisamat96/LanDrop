package dev.emili.landrop.core.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** SHA-256 of a DER certificate, lowercase hex. This is what the pairing QR carries. */
fun sha256Fingerprint(der: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

/** Something answered with TLS, but it isn't the paired desktop (or the desktop renewed its identity). */
class PinMismatchException : CertificateException("Certificate pin mismatch")

/**
 * Trusts exactly one certificate: the desktop's self-signed leaf, identified by its SHA-256.
 * No CA chain is involved, so hostname checks are pointless (we connect by IP); the pin is the identity.
 */
class PinnedTrustManager(pin: String) : X509TrustManager {
    private val pin = pin.lowercase().toByteArray()

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Empty certificate chain")
        val actual = sha256Fingerprint(leaf.encoded).toByteArray()
        if (!MessageDigest.isEqual(actual, pin)) throw PinMismatchException()
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

fun pinnedOkHttpClient(pin: String): OkHttpClient {
    val trustManager = PinnedTrustManager(pin)
    val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }
    return OkHttpClient.Builder()
        .sslSocketFactory(ssl.socketFactory, trustManager)
        .hostnameVerifier { _, _ -> true }
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
}

val LanDropJson = Json { ignoreUnknownKeys = true }

/** Ktor client that only talks to the desktop whose certificate matches [pin]. */
fun pinnedHttpClient(pin: String): HttpClient = HttpClient(OkHttp) {
    engine { preconfigured = pinnedOkHttpClient(pin) }
    install(ContentNegotiation) { json(LanDropJson) }
    expectSuccess = true
}
