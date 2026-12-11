package com.catspell.api.admin

import com.catspell.api.admin.auth.TotpService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class TotpServiceTest {

    private val rfcSecret = "12345678901234567890".toByteArray(Charsets.US_ASCII)

    private fun serviceAt(epochSecond: Long) =
        TotpService(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC))

    @Test
    fun `reproduces the six RFC 6238 SHA-1 vectors with 8 digits`() {
        val service = serviceAt(0)
        val vectors = mapOf(
            59L to "94287082",
            1111111109L to "07081804",
            1111111111L to "14050471",
            1234567890L to "89005924",
            2000000000L to "69279037",
            20000000000L to "65353130"
        )
        vectors.forEach { (time, expected) ->
            assertEquals(expected, service.code(rfcSecret, time / 30, 8), "T=$time")
        }
    }

    @Test
    fun `six digit code reduces the same truncation and keeps leading zeros`() {
        val service = serviceAt(0)
        assertEquals("287082", service.code(rfcSecret, 59L / 30))
        assertEquals("081804", service.code(rfcSecret, 1111111109L / 30))
    }

    @Test
    fun `step changes exactly at the 30 second boundary`() {
        assertEquals(0L, serviceAt(29).currentStep())
        assertEquals(1L, serviceAt(30).currentStep())
        assertEquals(1L, serviceAt(59).currentStep())
        assertEquals(2L, serviceAt(60).currentStep())
    }

    @Test
    fun `matchingStep accepts now-1 now and now+1 and returns that step`() {
        val now = 1111111111L
        val service = serviceAt(now)
        val step = service.currentStep()
        assertEquals(step - 1, service.matchingStep(rfcSecret, service.code(rfcSecret, step - 1)))
        assertEquals(step, service.matchingStep(rfcSecret, service.code(rfcSecret, step)))
        assertEquals(step + 1, service.matchingStep(rfcSecret, service.code(rfcSecret, step + 1)))
    }

    @Test
    fun `matchingStep rejects now-2 and now+2`() {
        val service = serviceAt(1111111111L)
        val step = service.currentStep()
        assertNull(service.matchingStep(rfcSecret, service.code(rfcSecret, step - 2)))
        assertNull(service.matchingStep(rfcSecret, service.code(rfcSecret, step + 2)))
    }

    @Test
    fun `matchingStep rejects anything that is not exactly six ASCII digits`() {
        val service = serviceAt(1111111111L)
        listOf("12345", "1234567", " 12345", "12 345", "abcdef", "", "١٢٣٤٥٦")
            .forEach { assertNull(service.matchingStep(rfcSecret, it), "input='$it'") }
    }

    @Test
    fun `generateSecret returns 20 random bytes with a 32 char unpadded Base32 form`() {
        val service = serviceAt(0)
        val a = service.generateSecret()
        val b = service.generateSecret()
        assertEquals(20, a.size)
        assertEquals(20, b.size)
        assertFalse(a.contentEquals(b))
        val base32 = service.base32Secret(a)
        assertEquals(32, base32.length)
        assertFalse(base32.contains("="))
    }

    @Test
    fun `otpauthUri carries issuer algorithm digits period and percent-encodes spaces as %20`() {
        val service = serviceAt(0)
        val uri = service.otpauthUri("ops+a b@example.com", rfcSecret)
        assertTrue(uri.startsWith("otpauth://totp/CatSpell%20Admin:"), uri)
        assertTrue(uri.contains("secret=" + service.base32Secret(rfcSecret)), uri)
        assertTrue(uri.contains("issuer=CatSpell%20Admin"), uri)
        assertTrue(uri.contains("algorithm=SHA1"), uri)
        assertTrue(uri.contains("digits=6"), uri)
        assertTrue(uri.contains("period=30"), uri)
        // The literal '+' in the email is encoded as %2B and spaces as %20; no raw '+' remains.
        assertFalse(uri.contains("+"), uri)
        assertTrue(uri.contains("ops%2Ba%20b%40example.com"), uri)
        assertNotEquals(-1, uri.indexOf('?'))
    }
}
