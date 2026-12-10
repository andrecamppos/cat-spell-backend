package com.catspell.api.admin.auth

import org.springframework.security.crypto.encrypt.AesBytesEncryptor
import org.springframework.security.crypto.keygen.KeyGenerators
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM encryption of the TOTP secret for storage at rest (D-01). The key arrives from the
 * `app.admin.totp-encryption-key` property (Base64 of exactly 32 bytes). Plain class, no Spring annotation: plan
 * 19-04 builds the bean.
 *
 * The stored form is Base64 of the [AesBytesEncryptor] GCM output (nonce, ciphertext, tag). Spring's encryptor has no
 * AAD, so ciphertext could be swapped between admin rows by someone who can already write the database (accepted
 * residual; raw `AES/GCM/NoPadding` with the admin id as AAD is the upgrade path).
 *
 * Exception messages are fixed and never contain the key, a secret or ciphertext.
 */
class TotpSecretCipher(key: ByteArray) {

    private val encryptor: AesBytesEncryptor

    init {
        require(key.size == KEY_BYTES) { KEY_MESSAGE }
        encryptor = AesBytesEncryptor(
            SecretKeySpec(key, "AES"),
            KeyGenerators.secureRandom(IV_BYTES),
            AesBytesEncryptor.CipherAlgorithm.GCM
        )
    }

    /** Encrypts [secret] and returns Base64 text for the `totp_secret_enc` column. */
    fun encrypt(secret: ByteArray): String = Base64.getEncoder().encodeToString(encryptor.encrypt(secret))

    /** Decrypts text produced by [encrypt]; tampering or a wrong key surfaces as the library exception. */
    fun decrypt(stored: String): ByteArray = encryptor.decrypt(Base64.getDecoder().decode(stored))

    companion object {
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 16
        private const val KEY_MESSAGE = "app.admin.totp-encryption-key must decode to exactly 32 bytes"

        /** Builds a cipher from a Base64-encoded 32-byte key; any decoding failure yields the fixed message. */
        fun fromBase64(encodedKey: String): TotpSecretCipher {
            val key = try {
                Base64.getDecoder().decode(encodedKey)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException(KEY_MESSAGE)
            }
            return TotpSecretCipher(key)
        }
    }
}
