package com.catspell.api.admin

import com.catspell.api.admin.auth.AdminPasswordService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class AdminPasswordServiceTest {

    private val service = AdminPasswordService()

    @Test
    fun `hash is a BCrypt string that matches only the original password`() {
        val hash = service.hash("correct horse battery")
        assertNotEquals("correct horse battery", hash)
        assertTrue(hash.startsWith("\$2"))
        assertTrue(service.matches("correct horse battery", hash))
        assertFalse(service.matches("wrong horse battery!", hash))
    }

    @Test
    fun `matches returns false instead of throwing for over-length passwords`() {
        val hash = service.hash("correct horse battery")
        assertFalse(service.matches("a".repeat(73), hash))
        assertFalse(service.matches("a".repeat(100), hash))
    }

    @Test
    fun `requireValidNewPassword enforces the 12 character minimum`() {
        assertDoesNotThrow { service.requireValidNewPassword("a".repeat(12)) }
        val ex = assertThrows<IllegalArgumentException> { service.requireValidNewPassword("a".repeat(11)) }
        assertEquals("Password must be at least 12 characters", ex.message)
    }

    @Test
    fun `requireValidNewPassword enforces the 72 byte maximum in UTF-8 bytes not characters`() {
        // 24 three-byte characters = exactly 72 bytes.
        val exactly72 = "€".repeat(24)
        assertEquals(72, exactly72.toByteArray(Charsets.UTF_8).size)
        assertDoesNotThrow { service.requireValidNewPassword(exactly72) }

        // 24 three-byte characters plus one ASCII character = 73 bytes in only 25 characters.
        val bytes73 = exactly72 + "a"
        assertEquals(73, bytes73.toByteArray(Charsets.UTF_8).size)
        val ex = assertThrows<IllegalArgumentException> { service.requireValidNewPassword(bytes73) }
        assertEquals("Password must be at most 72 bytes", ex.message)
    }

    @Test
    fun `hash of an over-length password throws a fixed message without the password`() {
        val password = "secret-".repeat(11)
        assertTrue(password.toByteArray(Charsets.UTF_8).size > 72)
        val ex = assertThrows<IllegalArgumentException> { service.hash(password) }
        assertEquals("Password must be at most 72 bytes", ex.message)
        assertFalse(ex.message!!.contains("secret-"))
    }

    @Test
    fun `dummyMatches performs a real BCrypt comparison and never throws`() {
        // Warm up JIT so timing reflects BCrypt cost 12, not class loading.
        service.dummyMatches("warmup")
        val started = System.nanoTime()
        assertDoesNotThrow { service.dummyMatches("whatever") }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs >= 20, "dummyMatches took only ${elapsedMs}ms; expected a real BCrypt-12 comparison")
        assertDoesNotThrow { service.dummyMatches("x".repeat(200)) }
    }
}
