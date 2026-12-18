package com.catspell.api.auth.service

import com.catspell.api.auth.model.*
import com.catspell.api.common.exception.AccountRestrictedException
import com.catspell.api.common.exception.DuplicateEmailException
import com.catspell.api.common.exception.EmailNotVerifiedException
import com.catspell.api.common.exception.InvalidCredentialsException
import com.catspell.api.common.exception.InvalidCurrentPasswordException
import com.catspell.api.common.exception.InvalidTokenException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.common.security.JwtService
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

@Service
class AuthService(
    private val ageVerifier: com.catspell.api.age.AgeVerifier,
    private val userRepository: UserRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val passwordResetTokenRepository: PasswordResetTokenRepository,
    private val emailVerificationTokenRepository: EmailVerificationTokenRepository,
    private val emailChangeRequestRepository: EmailChangeRequestRepository,
    private val emailVerificationService: EmailVerificationService,
    private val inviteService: com.catspell.api.invite.service.InviteService,
    private val passwordEncoder: PasswordEncoder,
    private val jwtService: JwtService,
    private val accountAccessGate: AccountAccessGate,
    private val bannedEmailService: BannedEmailService,
    private val userSanctionRepository: UserSanctionRepository,
    private val clock: Clock,
    @Value("\${jwt.refresh-token-expiry-days:30}") private val refreshTokenExpiryDays: Long,
    @Value("\${app.invite.enabled:false}") private val inviteEnabled: Boolean
) {

    // @Transactional so validate → save → consume are atomic: a raced/failed consume rolls back the user
    // insert, leaving no orphan account (D-08, Pitfall 3).
    @Transactional
    fun register(request: RegisterRequest) {
        // Hard age gate FIRST (D-01/D-02): a cheap, always-on server-side <18 check via the AgeVerifier
        // seam runs before the duplicate-email check and before any row is written, so no under-18 account
        // is ever persisted and the 422 rejection reveals nothing about account existence.
        ageVerifier.requireAdult(request.dateOfBirth)

        // Invite gate (INV-01/INV-03, D-08/D-09): only when enabled server-side. When the gate is off the
        // invite path never runs, so a missing/empty/garbage inviteCode is ignored. A missing/invalid/
        // consumed code when gated throws the single generic InviteRequiredException (403, INVITE_REQUIRED).
        val invite = if (inviteEnabled) inviteService.validate(request.inviteCode) else null

        // Denylist (SANC-06, D-06): a banned mailbox cannot register again, in any normalized spelling. Placed after the age
        // gate and invite validation to limit probing, and before the duplicate-email check. Writes nothing, so repeated
        // attempts return the same 403 and create no row.
        if (bannedEmailService.isDenied(request.email)) {
            throw AccountRestrictedException(SanctionType.BAN)
        }

        if (userRepository.existsByEmail(request.email)) {
            throw DuplicateEmailException()
        }

        // Create the account unverified (emailVerifiedAt = null) and send the first verification email.
        // No session is minted — the user must verify then log in fresh (breaking contract, D-01, VERIFY-01).
        val user = User(
            email = request.email,
            passwordHash = passwordEncoder.encode(request.password)!!,
            dateOfBirth = request.dateOfBirth
        )
        val savedUser = userRepository.save(user)

        // Claim the invite (and write referral attribution) only after the account exists. A failed claim
        // throws the generic 403 and rolls back the whole transaction (INV-04, D-07).
        invite?.let { inviteService.consume(it, savedUser) }

        emailVerificationService.issueAndSend(savedUser)
    }

    fun login(request: LoginRequest): AuthResponse {
        val user = userRepository.findByEmail(request.email)
            ?: throw InvalidCredentialsException()

        if (!passwordEncoder.matches(request.password, user.passwordHash)) {
            throw InvalidCredentialsException()
        }

        // Sanction gate (SANC-02, D-01): only after the password matched, so an unknown email or a wrong password stays a
        // generic 401 and sanction status is never revealed to someone who does not know the password. It runs before
        // EMAIL_NOT_VERIFIED (A5) and before any token is minted.
        accountAccessGate.restrictionOf(user.id!!)?.let { throw AccountRestrictedException(it) }

        // Login hard-gate (VERIFY-03, D-03): evaluated AFTER the password check so an unknown email or a
        // wrong password still yields a generic 401; only a correct-password-but-unverified attempt reveals
        // the distinct EMAIL_NOT_VERIFIED (403) gate, which the app uses to route to the resend screen.
        if (user.emailVerifiedAt == null) {
            throw EmailNotVerifiedException()
        }

        val accessToken = jwtService.generateAccessToken(user.id!!, user.email)
        val refreshToken = createRefreshToken(user)

        return AuthResponse(
            accessToken = accessToken,
            refreshToken = refreshToken
        )
    }

    @Transactional(noRollbackFor = [InvalidTokenException::class])
    fun refreshToken(request: RefreshRequest): AuthResponse {
        val storedToken = refreshTokenRepository.findByToken(request.refreshToken)
            ?: throw InvalidTokenException()

        // Sanction gate BEFORE the revoked branch (D-09): sanctioning revoked this user's refresh tokens, so a sanctioned
        // refresh would otherwise hit the reuse branch, answer 401 "Token reuse detected" and revoke the user's other
        // sessions. The refusal revokes nothing and never mentions reuse.
        accountAccessGate.restrictionOf(storedToken.user.id!!)?.let { throw AccountRestrictedException(it) }

        if (storedToken.revoked) {
            revokeAllUserTokens(storedToken.user)
            throw InvalidTokenException("Token reuse detected")
        }

        if (storedToken.expiresAt.isBefore(Instant.now())) {
            throw InvalidTokenException()
        }

        val newRefreshTokenString = createRefreshToken(storedToken.user)

        storedToken.revoked = true
        storedToken.replacedBy = newRefreshTokenString
        refreshTokenRepository.save(storedToken)

        val accessToken = jwtService.generateAccessToken(storedToken.user.id!!, storedToken.user.email)

        return AuthResponse(
            accessToken = accessToken,
            refreshToken = newRefreshTokenString
        )
    }

    @Transactional
    fun resetPassword(rawToken: String, newPassword: String) {
        val tokenHash = hashToken(rawToken)
        val resetToken = passwordResetTokenRepository.findByTokenHash(tokenHash)
            ?: throw InvalidTokenException()

        if (resetToken.expiresAt.isBefore(Instant.now())) {
            throw InvalidTokenException()
        }

        // Atomically claim the token. If another concurrent request already consumed it, the
        // conditional update matches zero rows and we reject — enforcing single-use without a
        // read-check-write race (a plain usedAt check + save would let two callers both succeed).
        if (passwordResetTokenRepository.markUsed(resetToken.id!!, Instant.now()) == 0) {
            throw InvalidTokenException()
        }

        val user = resetToken.user
        user.passwordHash = passwordEncoder.encode(newPassword)!!
        user.updatedAt = Instant.now()
        userRepository.save(user)

        revokeAllUserTokens(user)
    }

    @Transactional
    fun verifyEmail(rawToken: String) {
        val tokenHash = hashToken(rawToken)
        val verificationToken = emailVerificationTokenRepository.findByTokenHash(tokenHash)
            ?: throw InvalidTokenException()

        if (verificationToken.expiresAt.isBefore(Instant.now())) {
            throw InvalidTokenException()
        }

        // Atomically claim the token. If another concurrent request already consumed it, the conditional
        // update matches zero rows and we reject — enforcing single-use without a read-check-write race.
        if (emailVerificationTokenRepository.markUsed(verificationToken.id!!, Instant.now()) == 0) {
            throw InvalidTokenException()
        }

        // Stamp the account verified. Mint NO session and do NOT revoke refresh tokens (D-02):
        // register created no session, so the user simply logs in fresh afterward.
        val user = verificationToken.user
        user.emailVerifiedAt = Instant.now()
        user.updatedAt = Instant.now()
        userRepository.save(user)
    }

    @Transactional
    fun changePassword(userId: UUID, currentPassword: String, newPassword: String) {
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        // Re-verify the current password BEFORE any mutation (D-01/D-02, ACCT-01). A wrong password
        // yields a distinct 403 INVALID_CURRENT_PASSWORD and leaves the hash + all sessions untouched.
        if (!passwordEncoder.matches(currentPassword, user.passwordHash)) {
            throw InvalidCurrentPasswordException()
        }

        user.passwordHash = passwordEncoder.encode(newPassword)!!
        user.updatedAt = Instant.now()
        userRepository.save(user)

        // A credential change forces a fresh login (D-03, ACCT-02): revoke every active session and
        // mint no new tokens.
        revokeAllUserTokens(user)
    }

    @Transactional
    fun confirmEmailChange(rawToken: String) {
        val tokenHash = hashToken(rawToken)
        val request = emailChangeRequestRepository.findByTokenHash(tokenHash)
            ?: throw InvalidTokenException()

        if (request.expiresAt.isBefore(Instant.now())) {
            throw InvalidTokenException()
        }

        // Serialize with admin ban, suspend and lift on this user (CR-01): the users row is locked before any decision read
        // or write, the same lock SanctionService.ban and the admin wrappers take. Nothing of request.user is touched before
        // this call, so the lazy entity is never loaded and written back from a pre-lock read.
        val userId = request.user.id!!
        if (userRepository.lockById(userId).isEmpty()) {
            // The user vanished after the token lookup, so the token is no longer valid.
            throw InvalidTokenException()
        }

        // Denylist (SANC-06, D-06): the target may have become denied after the request was issued. Checked before the claim
        // so a denied target leaves the single-use token unconsumed and every other row untouched.
        if (bannedEmailService.isDenied(request.newEmail)) {
            throw AccountRestrictedException(SanctionType.BAN)
        }

        // Atomically claim the token. If another concurrent request already consumed it, the conditional
        // update matches zero rows and we reject — the email swaps at most once (D-08).
        if (emailChangeRequestRepository.markUsed(request.id!!, Instant.now()) == 0) {
            throw InvalidTokenException()
        }

        // Only now — after a valid single-use claim — swap the account email, stamp it verified, and
        // revoke ALL sessions so the identity change forces a fresh login (D-08, ACCT-04). Mint no tokens.
        val user = request.user
        user.email = request.newEmail
        user.emailVerifiedAt = Instant.now()
        user.updatedAt = Instant.now()
        userRepository.save(user)

        revokeAllUserTokens(user)

        // A banned account must not shed its denied address by swapping it (Pitfall 10): deny the new mailbox under the
        // same ban so lifting the ban releases both rows. The swap itself is not blocked; suspensions are unaffected. The BAN
        // is read from user_sanctions inside the lock because the 60 s gate cache can be older than this transaction
        // (CR-01); Phase 20 D-02 keeps the cache for read paths only.
        userSanctionRepository.findOpenByUserIds(listOf(userId), clock.instant())
            .firstOrNull { it.type == SanctionType.BAN }
            ?.let { bannedEmailService.deny(request.newEmail, userId, it.id!!) }
    }

    private fun hashToken(rawToken: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(rawToken.toByteArray(Charsets.UTF_8))
        return HexFormat.of().formatHex(hash)
    }

    private fun createRefreshToken(user: User): String {
        val tokenString = UUID.randomUUID().toString()
        val refreshToken = RefreshToken(
            user = user,
            token = tokenString,
            expiresAt = Instant.now().plus(refreshTokenExpiryDays, ChronoUnit.DAYS)
        )
        refreshTokenRepository.save(refreshToken)
        return tokenString
    }

    private fun revokeAllUserTokens(user: User) {
        val activeTokens = refreshTokenRepository.findAllByUserAndRevokedFalse(user)
        activeTokens.forEach { it.revoked = true }
        refreshTokenRepository.saveAll(activeTokens)
    }
}
