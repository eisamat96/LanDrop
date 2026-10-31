package dev.emili.landrop

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private val random = SecureRandom()

fun randomToken(bytes: Int = 32): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

fun sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * One pairing code at a time, valid for [ttlMs] while the QR window is open, and single use.
 * The code only travels inside the QR, so it can be long (128 bits).
 */
class PairingManager(private val ttlMs: Long = 5 * 60_000, private val now: () -> Long = System::currentTimeMillis) {
    private data class Active(val code: String, val expiresAt: Long)

    private val active = MutableStateFlow<Active?>(null)
    private val _paired = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Emits the phone's name each time a pairing succeeds. */
    val paired = _paired.asSharedFlow()

    @Synchronized
    fun start(): String = randomToken(16).also { active.value = Active(it, now() + ttlMs) }

    @Synchronized
    fun cancel() { active.value = null }

    /** Constant-time check; consumes the code on success. */
    @Synchronized
    fun consume(code: String): Boolean {
        val current = active.value ?: return false
        if (now() > current.expiresAt) { active.value = null; return false }
        val ok = MessageDigest.isEqual(current.code.toByteArray(), code.toByteArray())
        if (ok) active.value = null
        return ok
    }

    fun notifyPaired(name: String) { _paired.tryEmit(name) }
}
