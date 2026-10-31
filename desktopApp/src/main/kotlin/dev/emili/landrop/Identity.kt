package dev.emili.landrop

import dev.emili.landrop.core.net.sha256Fingerprint
import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.certificates.saveToFile
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.cert.X509Certificate

/**
 * The desktop's TLS identity: a self-signed certificate created on first run and kept forever,
 * because paired phones pin its fingerprint. The keystore password is not a secret (file mode 600 is
 * the protection); it only exists because PKCS12 requires one.
 */
class Identity(val keyStore: KeyStore) {
    val certificate get() = keyStore.getCertificate(ALIAS) as X509Certificate
    val fingerprint: String get() = sha256Fingerprint(certificate.encoded)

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
            val ks = buildKeyStore {
                certificate(ALIAS) {
                    password = PASSWORD
                    domains = listOf("landrop.local")
                    daysValid = 36500
                }
            }
            ks.saveToFile(file, PASSWORD)
            runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
            return Identity(ks)
        }
    }
}
