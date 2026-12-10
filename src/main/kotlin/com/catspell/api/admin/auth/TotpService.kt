package com.catspell.api.admin.auth

import org.apache.commons.codec.binary.Base32
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 6238 TOTP (HMAC-SHA1, 30 second step) for the admin second factor (D-03). Hand-rolled on [Mac] because the
 * algorithm is ~20 lines; no third-party OTP library is added. Plain class, no Spring annotation: plan 19-04
 * registers the bean.
 *
 * Nothing in this class puts a secret, a submitted code or a key into an exception message or log line.
 */
class TotpService(private val clock: Clock) {

    private val random = SecureRandom()

    /** 20 random bytes (160 bits, the RFC 4226 recommended length). */
    fun generateSecret(): ByteArray = ByteArray(SECRET_BYTES).also { random.nextBytes(it) }

    /**
     * RFC 4226 dynamic truncation of HMAC-SHA1([secret], big-endian [step]) reduced modulo 10^[digits], left-padded
     * with zeros. Integer arithmetic only, so every code is exact.
     */
    fun code(secret: ByteArray, step: Long, digits: Int = 6): String {
        require(digits in 1..POWERS_OF_TEN.lastIndex) { "Unsupported digit count" }
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(secret, HMAC_ALGORITHM))
        val hash = mac.doFinal(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(step).array())
        val offset = hash[hash.size - 1].toInt() and 0x0f
        val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
            ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or
            (hash[offset + 3].toInt() and 0xff)
        val truncated = (binary.toLong() and 0x7fffffffL) % POWERS_OF_TEN[digits]
        return truncated.toString().padStart(digits, '0')
    }

    /** The current 30 second time step: `epochSecond / 30`. */
    fun currentStep(): Long = clock.instant().epochSecond / STEP_SECONDS

    /**
     * Returns the step in now-1..now+1 whose code equals [submitted], or null. The highest matching step wins so the
     * caller's replay guard compares against the latest step. [submitted] must be exactly six ASCII digits, otherwise
     * null is returned without computing any HMAC. Comparison is constant-time.
     */
    fun matchingStep(secret: ByteArray, submitted: String): Long? {
        if (!SIX_ASCII_DIGITS.matches(submitted)) return null
        val submittedBytes = submitted.toByteArray(Charsets.UTF_8)
        val now = currentStep()
        for (step in (now + 1) downTo (now - 1)) {
            val expected = code(secret, step).toByteArray(Charsets.UTF_8)
            if (MessageDigest.isEqual(expected, submittedBytes)) return step
        }
        return null
    }

    /** Unpadded Base32 of [secret] (32 characters for the 20-byte secret). */
    fun base32Secret(secret: ByteArray): String = Base32().encodeToString(secret).trimEnd('=')

    /** The `otpauth://` enrollment URI an authenticator app scans. Spaces are encoded as `%20`, never `+`. */
    fun otpauthUri(accountEmail: String, secret: ByteArray): String {
        val issuer = encode(ISSUER)
        val account = encode(accountEmail)
        return "otpauth://totp/$issuer:$account?secret=${base32Secret(secret)}&issuer=$issuer" +
            "&algorithm=SHA1&digits=6&period=$STEP_SECONDS"
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    companion object {
        const val ISSUER = "CatSpell Admin"
        const val STEP_SECONDS = 30L
        private const val SECRET_BYTES = 20
        private const val HMAC_ALGORITHM = "HmacSHA1"
        private val SIX_ASCII_DIGITS = Regex("^[0-9]{6}$")

        // Index = digit count. Long table, no floating-point power function.
        private val POWERS_OF_TEN = longArrayOf(
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L, 100_000_000L
        )
    }
}
