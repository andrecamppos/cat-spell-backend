package com.catspell.api.admin

import com.catspell.api.admin.auth.TotpSecretCipher
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64

class TotpSecretCipherTest {

    private val key = ByteArray(32) { (it + 1).toByte() }
    private val secret = ByteArray(20) { (it * 7).toByte() }

    @Test
    fun `round trip returns the original bytes`() {
        val cipher = TotpSecretCipher(key)
        assertArrayEquals(secret, cipher.decrypt(cipher.encrypt(secret)))
    }

    @Test
    fun `two encryptions of the same secret differ`() {
        val cipher = TotpSecretCipher(key)
        assertNotEquals(cipher.encrypt(secret), cipher.encrypt(secret))
    }

    @Test
    fun `tampered ciphertext makes decrypt throw`() {
        val cipher = TotpSecretCipher(key)
        val raw = Base64.getDecoder().decode(cipher.encrypt(secret))
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 0x01).toByte()
        val tampered = Base64.getEncoder().encodeToString(raw)
        assertThrows<Exception> { cipher.decrypt(tampered) }

        val firstByteFlipped = Base64.getDecoder().decode(cipher.encrypt(secret))
        firstByteFlipped[20] = (firstByteFlipped[20].toInt() xor 0x01).toByte()
        assertThrows<Exception> { cipher.decrypt(Base64.getEncoder().encodeToString(firstByteFlipped)) }
    }

    @Test
    fun `wrong length key fails fast with a fixed message that never echoes the key`() {
        listOf(31, 33).forEach { size ->
            val badKey = ByteArray(size) { 'k'.code.toByte() }
            val ex = assertThrows<IllegalArgumentException> { TotpSecretCipher(badKey) }
            assertTrue(ex.message!!.contains("app.admin.totp-encryption-key"))
            assertFalse(ex.message!!.contains("kkkk"))
        }
    }

    @Test
    fun `fromBase64 rejects invalid Base64 and empty input with the same fixed message`() {
        val invalid = "not*base64*at*all!!"
        val ex1 = assertThrows<IllegalArgumentException> { TotpSecretCipher.fromBase64(invalid) }
        assertTrue(ex1.message!!.contains("app.admin.totp-encryption-key"))
        assertFalse(ex1.message!!.contains(invalid))
        val ex2 = assertThrows<IllegalArgumentException> { TotpSecretCipher.fromBase64("") }
        assertTrue(ex2.message!!.contains("app.admin.totp-encryption-key"))
        assertTrue(ex1.message == ex2.message)
    }

    @Test
    fun `fromBase64 accepts a valid 32 byte key`() {
        val cipher = TotpSecretCipher.fromBase64(Base64.getEncoder().encodeToString(key))
        assertArrayEquals(secret, cipher.decrypt(cipher.encrypt(secret)))
    }

    @Test
    fun `ciphertext under one key cannot be decrypted under another key`() {
        val stored = TotpSecretCipher(key).encrypt(secret)
        val other = TotpSecretCipher(ByteArray(32) { 0x55 })
        assertThrows<Exception> { other.decrypt(stored) }
    }
}
