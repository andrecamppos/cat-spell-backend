package com.catspell.api.moderation.sanction

import com.catspell.api.moderation.model.BannedEmailRepository
import com.catspell.api.moderation.service.BannedEmailService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class BannedEmailServiceTest {

    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val repository = mockk<BannedEmailRepository>()
    private val service = BannedEmailService(repository, clock)

    @Test
    fun `normalize trims, lowercases and strips the plus suffix`() {
        assertEquals("foo@example.com", service.normalize("  Foo+Promo@Example.COM "))
    }

    @Test
    fun `hash is 64 lowercase hex characters`() {
        val hash = service.hash("someone@example.com")
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' }, "hash must be lowercase hex but was $hash")
    }

    @Test
    fun `hash is equal for every spelling of one mailbox and differs for another mailbox`() {
        val canonical = service.hash("foo@example.com")
        assertEquals(canonical, service.hash("Foo@Example.com"))
        assertEquals(canonical, service.hash("  foo@example.com  "))
        assertEquals(canonical, service.hash("foo+promo@example.com"))
        assertEquals(canonical, service.hash("  FOO+Tag@EXAMPLE.COM "))
        assertNotEquals(canonical, service.hash("bar@example.com"))
        assertNotEquals(canonical, service.hash("foo@example.org"))
    }

    @Test
    fun `hash does not contain the raw address`() {
        assertFalse(service.hash("foo@example.com").contains("foo"))
    }

    @Test
    fun `deny inserts the hash with the source ids and the clock instant`() {
        val userId = UUID.randomUUID()
        val sanctionId = UUID.randomUUID()
        val expectedHash = service.hash("Foo+x@Example.com")
        every { repository.insertIfAbsent(any(), any(), any(), any()) } returns 1

        service.deny("Foo+x@Example.com", userId, sanctionId)

        verify(exactly = 1) { repository.insertIfAbsent(expectedHash, userId, sanctionId, now) }
    }

    @Test
    fun `isDenied is true only when the hash row exists`() {
        val hash = service.hash("foo@example.com")
        every { repository.existsByEmailHash(hash) } returns true
        every { repository.existsByEmailHash(not(hash)) } returns false

        assertTrue(service.isDenied("FOO+tag@example.com"))
        assertFalse(service.isDenied("other@example.com"))
    }

    @Test
    fun `releaseForSanction returns the number of rows deleted`() {
        val sanctionId = UUID.randomUUID()
        every { repository.deleteBySourceSanctionId(sanctionId) } returns 2

        assertEquals(2, service.releaseForSanction(sanctionId))
    }
}
