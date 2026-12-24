package gastos.identity

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** PBKDF2 from the JDK. The iteration count is stored in the hash, so it can be raised later. */
object Passwords {
    private const val ITERATIONS = 600_000
    private val random = SecureRandom()

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        return "pbkdf2-sha256$$ITERATIONS$${encode(salt)}$${encode(derive(password, salt, ITERATIONS))}"
    }

    fun verify(password: String, hash: String): Boolean {
        val (_, iterations, salt, expected) = hash.split('$')
        val actual = derive(password, Base64.getDecoder().decode(salt), iterations.toInt())
        return MessageDigest.isEqual(actual, Base64.getDecoder().decode(expected))
    }

    fun newToken(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    /** Easy to read aloud: no 0/O, 1/I or L. */
    fun newInvitationCode(): String =
        (1..10).map { "ABCDEFGHJKMNPQRSTUVWXYZ23456789"[random.nextInt(31)] }.joinToString("")

    /** Only the token digest is stored: reading a backup is not enough to sign in. */
    fun tokenDigest(token: String): String =
        encode(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded

    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
}
