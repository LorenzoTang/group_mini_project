package club.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal object AdminPasswords {
    private const val ITERATIONS = 600_000
    private val random = SecureRandom()

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(salt) + ":" + encoder.encodeToString(derive(password, salt))
    }

    fun matches(password: String, stored: String): Boolean {
        val parts = stored.split(':', limit = 2)
        if (parts.size != 2 || password.length > 256) return false
        val decoder = Base64.getDecoder()
        return try {
            MessageDigest.isEqual(decoder.decode(parts[1]), derive(password, decoder.decode(parts[0])))
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
