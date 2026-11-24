package dev.emili.landrop

import dev.emili.landrop.core.net.sha256Fingerprint
import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.extensions.HashAlgorithm
import io.ktor.network.tls.extensions.SignatureAlgorithm
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import javax.security.auth.x500.X500Principal

/**
 * The desktop's TLS identity: a self-signed certificate created on first run and kept forever,
 * because paired phones pin its fingerprint. The keystore password is not a secret (file mode 600 is
 * the protection); it only exists because PKCS12 requires one.
 */
class Identity(val keyStore: KeyStore) {
    val certificate get() = keyStore.getCertificate(ALIAS) as X509Certificate
    val fingerprint: String get() = sha256Fingerprint(certificate.encoded)
    val keyType: String get() = certificate.publicKey.let { key ->
        when (key) {
            is RSAPublicKey -> "RSA-${key.modulus.bitLength()}"
            is ECPublicKey -> "EC-${key.params.order.bitLength()}"
            else -> key.algorithm
        } + " " + certificate.sigAlgName
    }
    /** Created before 0.4.2 (RSA-1024, SHA-1). Keeps working until the user renews it: phones pin it. */
    val isWeak: Boolean get() = certificate.publicKey !is ECPublicKey || "SHA1" in certificate.sigAlgName.uppercase()

    companion object {
        const val ALIAS = "landrop"
        const val PASSWORD = "landrop"

        fun loadOrCreate(dir: File): Identity {
            val file = File(dir, "identity.p12")
            if (file.exists()) {
                val ks = KeyStore.getInstance("PKCS12")
                file.inputStream().use { ks.load(it, PASSWORD.toCharArray()) }
                return Identity(ks)
            }
            dir.mkdirs()
            return create().also { save(it, file) }
        }

        /** ECDSA P-256 with SHA-256. */
        private fun create() = Identity(
            buildKeyStore {
                certificate(ALIAS) {
                    password = PASSWORD
                    hash = HashAlgorithm.SHA256
                    sign = SignatureAlgorithm.ECDSA
                    keySizeInBits = 256
                    subject = X500Principal("CN=LanDrop")
                    domains = listOf("landrop.local")
                    daysValid = 36500
                }
            },
        )

        /** Private from the first byte, and complete or not there at all. */
        private fun save(identity: Identity, file: File) {
            val tmp = Files.createTempFile(file.parentFile.toPath(), "identity", ".tmp") // created with mode 600
            try {
                Files.newOutputStream(tmp).use { identity.keyStore.store(it, PASSWORD.toCharArray()) }
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"))
                Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        /**
         * Replaces the identity, which unpairs every phone. Only ever called when the user asks for it.
         * The old one is kept as `identity.p12.bak-<time>`; any failure leaves it in place.
         */
        fun rotate(dir: File, stamp: String): Identity {
            val file = File(dir, "identity.p12")
            val fresh = create()
            if (file.exists()) Files.copy(file.toPath(), File(dir, "identity.p12.bak-$stamp").toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            save(fresh, file)
            return fresh
        }
    }
}
