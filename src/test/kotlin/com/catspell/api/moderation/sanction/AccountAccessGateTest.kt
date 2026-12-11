package com.catspell.api.moderation.sanction

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class AccountAccessGateTest {

    /** A clock the test can move; defined here so the test does not depend on any admin test clock. */
    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private val t0: Instant = Instant.parse("2026-12-11T12:00:00Z")
    private val clock = MutableClock(t0)
    private val repository = mockk<UserSanctionRepository>()
    private val gate = AccountAccessGate(repository, clock, 60L, 1000L)

    private fun row(
        userId: UUID,
        type: SanctionType = SanctionType.SUSPENSION,
        endsAt: Instant? = t0.plus(Duration.ofHours(1)),
        startsAt: Instant = t0.minusSeconds(60),
        id: UUID = UUID.randomUUID()
    ) = UserSanction(
        id = id, userId = userId, type = type, reasonCode = SanctionReasonCode.SPAM,
        startsAt = startsAt, endsAt = endsAt, createdByAdminId = UUID.randomUUID()
    )

    private fun rows(vararg rows: UserSanction) {
        every { repository.findOpenByUserIds(any(), any()) } answers {
            val ids = firstArg<Collection<UUID>>()
            rows.filter { it.userId in ids }
        }
    }

    @Test
    fun `no rows gives no restriction and the second call is served from the cache`() {
        val user = UUID.randomUUID()
        rows()

        assertNull(gate.restrictionOf(user))
        assertNull(gate.restrictionOf(user))

        verify(exactly = 1) { repository.findOpenByUserIds(any(), any()) }
    }

    @Test
    fun `restrictedAmong of an empty collection never queries`() {
        rows()

        assertTrue(gate.restrictedAmong(emptyList()).isEmpty())

        verify(exactly = 0) { repository.findOpenByUserIds(any(), any()) }
    }

    @Test
    fun `a ban beats a suspension that ends later`() {
        val user = UUID.randomUUID()
        rows(
            row(user, endsAt = t0.plus(Duration.ofDays(30))),
            row(user, type = SanctionType.BAN, endsAt = null)
        )

        assertEquals(SanctionType.BAN, gate.restrictionOf(user)!!.type)
    }

    @Test
    fun `the later ending suspension wins`() {
        val user = UUID.randomUUID()
        val later = row(user, endsAt = t0.plus(Duration.ofHours(5)))
        rows(row(user, endsAt = t0.plus(Duration.ofHours(2))), later)

        assertEquals(later.id, gate.restrictionOf(user)!!.sanctionId)
    }

    @Test
    fun `equal end instants fall to the newest start and then the larger id`() {
        val user = UUID.randomUUID()
        val end = t0.plus(Duration.ofHours(3))
        val older = row(user, endsAt = end, startsAt = t0.minusSeconds(100))
        val newer = row(user, endsAt = end, startsAt = t0.minusSeconds(10))
        rows(older, newer)
        assertEquals(newer.id, gate.restrictionOf(user)!!.sanctionId)

        val other = UUID.randomUUID()
        val lowOther = row(other, endsAt = end, startsAt = t0.minusSeconds(10), id = UUID(0L, 1L))
        val highOther = row(other, endsAt = end, startsAt = t0.minusSeconds(10), id = UUID(0L, 2L))
        rows(lowOther, highOther)
        assertEquals(highOther.id, gate.restrictionOf(other)!!.sanctionId)
    }

    @Test
    fun `an end instant equal to now is not restricted and one millisecond later is`() {
        val user = UUID.randomUUID()
        rows(row(user, endsAt = t0))
        assertFalse(gate.isRestricted(user))

        val other = UUID.randomUUID()
        rows(row(other, endsAt = t0.plusMillis(1)))
        assertTrue(gate.isRestricted(other))
    }

    @Test
    fun `a cached restriction expires at read time without a reload and invalidate forces a reload`() {
        val user = UUID.randomUUID()
        rows(row(user, endsAt = t0.plusSeconds(30)))

        assertTrue(gate.isRestricted(user))
        clock.now = t0.plusSeconds(31)
        assertFalse(gate.isRestricted(user))
        verify(exactly = 1) { repository.findOpenByUserIds(any(), any()) }

        gate.invalidate(user)
        assertFalse(gate.isRestricted(user))
        verify(exactly = 2) { repository.findOpenByUserIds(any(), any()) }
    }

    @Test
    fun `restrictedAmong of three ids makes one repository call and returns only the restricted ids`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        rows(row(a), row(c, type = SanctionType.BAN, endsAt = null))

        assertEquals(setOf(a, c), gate.restrictedAmong(listOf(a, b, c)))

        verify(exactly = 1) { repository.findOpenByUserIds(any(), any()) }
    }
}
