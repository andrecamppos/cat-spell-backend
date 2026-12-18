package com.catspell.api.moderation.sanction

import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.match.service.MatchService
import com.catspell.api.moderation.event.SanctionChangedEvent
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * WR-02 and WR-01: deterministic proof of the ban() and lift() contracts with strict mocks and no Spring context. The
 * users-row lock is the first database statement of both (after ban's argument checks), and the idempotent ban path
 * writes and publishes nothing.
 */
class SanctionServiceBanLockTest {

    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val userSanctionRepository = mockk<UserSanctionRepository>()
    private val refreshTokenRepository = mockk<RefreshTokenRepository>()
    private val userRepository = mockk<UserRepository>()
    private val matchRepository = mockk<MatchRepository>()
    private val matchService = mockk<MatchService>()
    private val bannedEmailService = mockk<BannedEmailService>()
    private val eventPublisher = mockk<ApplicationEventPublisher>()

    private val service = SanctionService(
        userSanctionRepository, refreshTokenRepository, userRepository, matchRepository,
        matchService, bannedEmailService, eventPublisher, clock
    )

    private val userId = UUID.randomUUID()
    private val adminId = UUID.randomUUID()

    private fun existingOpenBan() = UserSanction(
        id = UUID.randomUUID(),
        userId = userId,
        type = SanctionType.BAN,
        reasonCode = SanctionReasonCode.SPAM,
        startsAt = now.minusSeconds(60),
        createdByAdminId = adminId
    )

    private fun verifyNothingWritten() {
        verify(exactly = 0) { userSanctionRepository.save(any<UserSanction>()) }
        verify(exactly = 0) { refreshTokenRepository.revokeAllForUser(any()) }
        verify(exactly = 0) { matchRepository.findByUser1IdOrUser2Id(any()) }
        verify(exactly = 0) { matchService.endMatch(any(), any(), any()) }
        verify(exactly = 0) { bannedEmailService.deny(any(), any(), any()) }
        verify(exactly = 0) { eventPublisher.publishEvent(any<Any>()) }
    }

    @Test
    fun `an already banned user gets the existing open BAN back and nothing is written or published`() {
        val existing = existingOpenBan()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(existing)

        val result = service.ban(userId, adminId, SanctionReasonCode.HARASSMENT)

        assertSame(existing, result)
        verifyNothingWritten()
    }

    @Test
    fun `the users-row lock is taken before the open BAN lookup`() {
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(existingOpenBan())

        service.ban(userId, adminId, SanctionReasonCode.SPAM)

        verifyOrder {
            userRepository.lockById(userId)
            userSanctionRepository.findOpenByUserIds(listOf(userId), now)
        }
    }

    @Test
    fun `a fresh ban saves once, revokes once, denies once with the new sanction id and publishes once after the lock`() {
        val sanctionId = UUID.randomUUID()
        val saved = slot<UserSanction>()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns emptyList()
        every { userRepository.findById(userId) } returns
            Optional.of(User(id = userId, email = "someone@example.com", passwordHash = "x"))
        every { userSanctionRepository.save(capture(saved)) } answers { saved.captured.also { it.id = sanctionId } }
        every { refreshTokenRepository.revokeAllForUser(userId) } returns 0
        every { matchRepository.findByUser1IdOrUser2Id(userId) } returns emptyList()
        every { bannedEmailService.deny("someone@example.com", userId, sanctionId) } returns Unit
        every { eventPublisher.publishEvent(any<Any>()) } returns Unit

        val result = service.ban(userId, adminId, SanctionReasonCode.SPAM)

        assertEquals(sanctionId, result.id)
        assertEquals(SanctionType.BAN, result.type)
        verify(exactly = 1) { userSanctionRepository.save(any<UserSanction>()) }
        verify(exactly = 1) { refreshTokenRepository.revokeAllForUser(userId) }
        verify(exactly = 1) { bannedEmailService.deny("someone@example.com", userId, sanctionId) }
        verify(exactly = 1) { eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = true)) }
        verifyOrder {
            userRepository.lockById(userId)
            userSanctionRepository.save(any<UserSanction>())
        }
    }

    @Test
    fun `an unknown user throws ResourceNotFoundException before any lookup or write`() {
        every { userRepository.lockById(userId) } returns emptyList()

        assertThrows<ResourceNotFoundException> { service.ban(userId, adminId, SanctionReasonCode.SPAM) }

        verify(exactly = 0) { userSanctionRepository.findOpenByUserIds(any(), any()) }
        verify(exactly = 0) { userRepository.findById(any<UUID>()) }
        verifyNothingWritten()
    }

    @Test
    fun `lift takes the users-row lock before the open-sanction lookup`() {
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns emptyList()

        val lifted = service.lift(userId, adminId)

        assertEquals(0, lifted)
        verifyOrder {
            userRepository.lockById(userId)
            userSanctionRepository.findOpenByUserIds(listOf(userId), now)
        }
        verifyNothingWritten()
    }

    @Test
    fun `lift of one open BAN stamps it, releases its denylist rows and publishes once after the lock`() {
        val ban = existingOpenBan()
        val banId = ban.id!!
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(ban)
        every { userSanctionRepository.save(any<UserSanction>()) } answers { firstArg() }
        every { bannedEmailService.releaseForSanction(banId) } returns 1
        every { eventPublisher.publishEvent(any<Any>()) } returns Unit

        val lifted = service.lift(userId, adminId)

        assertEquals(1, lifted)
        assertEquals(now, ban.liftedAt)
        assertEquals(adminId, ban.liftedByAdminId)
        verify(exactly = 1) { userSanctionRepository.save(any<UserSanction>()) }
        verify(exactly = 1) { bannedEmailService.releaseForSanction(banId) }
        verify(exactly = 1) { eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = false)) }
        verifyOrder {
            userRepository.lockById(userId)
            userSanctionRepository.findOpenByUserIds(listOf(userId), now)
            userSanctionRepository.save(any<UserSanction>())
            bannedEmailService.releaseForSanction(banId)
        }
    }

    @Test
    fun `lift of an open suspension releases no denylist rows`() {
        val suspension = UserSanction(
            id = UUID.randomUUID(),
            userId = userId,
            type = SanctionType.SUSPENSION,
            reasonCode = SanctionReasonCode.SPAM,
            startsAt = now.minusSeconds(60),
            endsAt = now.plusSeconds(3600),
            createdByAdminId = adminId
        )
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(suspension)
        every { userSanctionRepository.save(any<UserSanction>()) } answers { firstArg() }
        every { eventPublisher.publishEvent(any<Any>()) } returns Unit

        val lifted = service.lift(userId, adminId)

        assertEquals(1, lifted)
        assertEquals(now, suspension.liftedAt)
        verify(exactly = 0) { bannedEmailService.releaseForSanction(any()) }
        verify(exactly = 1) { eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = false)) }
    }

    @Test
    fun `lift of an unknown user throws ResourceNotFoundException before any lookup or write`() {
        every { userRepository.lockById(userId) } returns emptyList()

        assertThrows<ResourceNotFoundException> { service.lift(userId, adminId) }

        verify(exactly = 0) { userSanctionRepository.findOpenByUserIds(any(), any()) }
        verifyNothingWritten()
    }
}
