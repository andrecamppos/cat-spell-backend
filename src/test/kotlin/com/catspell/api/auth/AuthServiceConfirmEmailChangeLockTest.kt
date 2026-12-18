package com.catspell.api.auth

import com.catspell.api.age.AgeVerifier
import com.catspell.api.auth.model.EmailChangeRequest
import com.catspell.api.auth.model.EmailChangeRequestRepository
import com.catspell.api.auth.model.EmailVerificationTokenRepository
import com.catspell.api.auth.model.PasswordResetTokenRepository
import com.catspell.api.auth.model.RefreshToken
import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.auth.service.AuthService
import com.catspell.api.auth.service.EmailVerificationService
import com.catspell.api.common.exception.AccountRestrictedException
import com.catspell.api.common.exception.InvalidTokenException
import com.catspell.api.common.security.JwtService
import com.catspell.api.invite.service.InviteService
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * CR-01: deterministic proof of the confirmEmailChange contract with strict mocks and no Spring context. The users-row
 * lock is the first decision-relevant statement, the BAN is read from user_sanctions, and the cached AccountAccessGate is
 * never consulted: its mock has no stubs, so any call to it inside confirmEmailChange fails the test.
 */
class AuthServiceConfirmEmailChangeLockTest {

    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val ageVerifier = mockk<AgeVerifier>()
    private val userRepository = mockk<UserRepository>()
    private val refreshTokenRepository = mockk<RefreshTokenRepository>()
    private val passwordResetTokenRepository = mockk<PasswordResetTokenRepository>()
    private val emailVerificationTokenRepository = mockk<EmailVerificationTokenRepository>()
    private val emailChangeRequestRepository = mockk<EmailChangeRequestRepository>()
    private val emailVerificationService = mockk<EmailVerificationService>()
    private val inviteService = mockk<InviteService>()
    private val passwordEncoder = mockk<PasswordEncoder>()
    private val jwtService = mockk<JwtService>()
    private val accountAccessGate = mockk<AccountAccessGate>()
    private val bannedEmailService = mockk<BannedEmailService>()
    private val userSanctionRepository = mockk<UserSanctionRepository>()

    private val service = AuthService(
        ageVerifier, userRepository, refreshTokenRepository, passwordResetTokenRepository,
        emailVerificationTokenRepository, emailChangeRequestRepository, emailVerificationService, inviteService,
        passwordEncoder, jwtService, accountAccessGate, bannedEmailService, userSanctionRepository, clock, 30L, false
    )

    private val userId = UUID.randomUUID()
    private val requestId = UUID.randomUUID()
    private val newEmail = "new-address@example.com"
    private val user = User(id = userId, email = "old-address@example.com", passwordHash = "x")

    private fun pendingRequest() = EmailChangeRequest(
        id = requestId,
        user = user,
        newEmail = newEmail,
        tokenHash = "placeholder-hash",
        // The expiry check reads the real clock, so the request must expire relative to the real now.
        expiresAt = Instant.now().plusSeconds(3600)
    )

    private fun stubTokenLookupAndSwap() {
        every { emailChangeRequestRepository.findByTokenHash(any()) } returns pendingRequest()
        every { userRepository.save(any<User>()) } answers { firstArg() }
        every { refreshTokenRepository.findAllByUserAndRevokedFalse(any()) } returns emptyList()
        every { refreshTokenRepository.saveAll(any<List<RefreshToken>>()) } returns emptyList()
    }

    private fun sanction(type: SanctionType, endsAt: Instant?) = UserSanction(
        id = UUID.randomUUID(),
        userId = userId,
        type = type,
        reasonCode = SanctionReasonCode.SPAM,
        startsAt = now.minusSeconds(60),
        endsAt = endsAt,
        createdByAdminId = UUID.randomUUID()
    )

    @Test
    fun `the users-row lock precedes the denylist check, the token claim and the sanction read`() {
        stubTokenLookupAndSwap()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { bannedEmailService.isDenied(newEmail) } returns false
        every { emailChangeRequestRepository.markUsed(requestId, any()) } returns 1
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns emptyList()

        service.confirmEmailChange("raw-token")

        verifyOrder {
            userRepository.lockById(userId)
            bannedEmailService.isDenied(newEmail)
            emailChangeRequestRepository.markUsed(requestId, any())
            userSanctionRepository.findOpenByUserIds(listOf(userId), now)
        }
    }

    @Test
    fun `an open BAN read from the database denies the new mailbox under that BAN`() {
        val ban = sanction(SanctionType.BAN, endsAt = null)
        stubTokenLookupAndSwap()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { bannedEmailService.isDenied(newEmail) } returns false
        every { emailChangeRequestRepository.markUsed(requestId, any()) } returns 1
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(ban)
        every { bannedEmailService.deny(newEmail, userId, ban.id!!) } returns Unit

        service.confirmEmailChange("raw-token")

        verify(exactly = 1) { bannedEmailService.deny(newEmail, userId, ban.id!!) }
    }

    @Test
    fun `an open suspension denies nothing`() {
        val suspension = sanction(SanctionType.SUSPENSION, endsAt = now.plusSeconds(3600))
        stubTokenLookupAndSwap()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { bannedEmailService.isDenied(newEmail) } returns false
        every { emailChangeRequestRepository.markUsed(requestId, any()) } returns 1
        every { userSanctionRepository.findOpenByUserIds(listOf(userId), now) } returns listOf(suspension)

        service.confirmEmailChange("raw-token")

        verify(exactly = 0) { bannedEmailService.deny(any(), any(), any()) }
    }

    @Test
    fun `an unknown user after the token lookup throws InvalidTokenException before any other read or write`() {
        every { emailChangeRequestRepository.findByTokenHash(any()) } returns pendingRequest()
        every { userRepository.lockById(userId) } returns emptyList()

        assertThrows<InvalidTokenException> { service.confirmEmailChange("raw-token") }

        verify(exactly = 0) { bannedEmailService.isDenied(any()) }
        verify(exactly = 0) { emailChangeRequestRepository.markUsed(any(), any()) }
        verify(exactly = 0) { userSanctionRepository.findOpenByUserIds(any(), any()) }
        verify(exactly = 0) { userRepository.save(any<User>()) }
    }

    @Test
    fun `a denied target throws AccountRestrictedException after the lock and leaves the token unclaimed`() {
        every { emailChangeRequestRepository.findByTokenHash(any()) } returns pendingRequest()
        every { userRepository.lockById(userId) } returns listOf(userId)
        every { bannedEmailService.isDenied(newEmail) } returns true

        assertThrows<AccountRestrictedException> { service.confirmEmailChange("raw-token") }

        verify(exactly = 1) { userRepository.lockById(userId) }
        verify(exactly = 0) { emailChangeRequestRepository.markUsed(any(), any()) }
    }
}
