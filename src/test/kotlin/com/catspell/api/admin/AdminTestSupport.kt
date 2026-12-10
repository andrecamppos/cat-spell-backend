package com.catspell.api.admin

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpSecretCipher
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.session.AdminSession
import com.catspell.api.admin.session.AdminSessionRepository
import java.time.Instant
import java.time.temporal.ChronoUnit

/** A seeded admin with a live session, a bearer-ready access token and the plaintext TOTP secret. */
data class AdminSeed(val admin: Admin, val session: AdminSession, val token: String, val totpSecret: ByteArray)

/**
 * Seeding and token-minting helper reused by every later admin test. Bean built by [AdminTestConfig]; tests
 * autowire it and call [resetClock] in `@BeforeEach`. Test infrastructure only, never production code.
 */
class AdminTestSupport(
    val clock: MutableClock,
    private val adminRepository: AdminRepository,
    private val adminSessionRepository: AdminSessionRepository,
    private val adminJwtService: AdminJwtService,
    private val adminPasswordService: AdminPasswordService,
    private val totpSecretCipher: TotpSecretCipher,
    private val totpService: TotpService
) {

    fun resetClock() = clock.reset()

    /**
     * Saves an admin. A non-null [totpSecret] is stored encrypted and confirmed at the clock instant; a non-null
     * [pendingTotpSecret] is stored encrypted but left unconfirmed (enrollment in progress).
     */
    fun createAdmin(
        email: String = "ops@example.com",
        password: String = DEFAULT_PASSWORD,
        enabled: Boolean = true,
        mustChangePassword: Boolean = false,
        totpSecret: ByteArray? = null,
        pendingTotpSecret: ByteArray? = null
    ): Admin {
        val now = clock.instant()
        val admin = Admin(
            email = email,
            passwordHash = adminPasswordService.hash(password),
            enabled = enabled,
            mustChangePassword = mustChangePassword,
            createdAt = now,
            updatedAt = now
        )
        if (totpSecret != null) {
            admin.totpSecretEnc = totpSecretCipher.encrypt(totpSecret)
            admin.totpConfirmedAt = now
        } else if (pendingTotpSecret != null) {
            admin.totpSecretEnc = totpSecretCipher.encrypt(pendingTotpSecret)
        }
        return adminRepository.saveAndFlush(admin)
    }

    fun createSession(
        admin: Admin,
        createdAt: Instant = clock.instant(),
        expiresAt: Instant = createdAt.plus(8, ChronoUnit.HOURS)
    ): AdminSession = adminSessionRepository.saveAndFlush(
        AdminSession(adminId = requireNotNull(admin.id), createdAt = createdAt, expiresAt = expiresAt)
    )

    fun accessToken(admin: Admin, session: AdminSession): String =
        adminJwtService.issueAccess(requireNotNull(admin.id), requireNotNull(session.id), session.expiresAt).token

    /** An admin with a confirmed TOTP secret, a live 8-hour session and a minted access token. */
    fun authenticated(email: String = "ops@example.com"): AdminSeed {
        val secret = totpService.generateSecret()
        val admin = createAdmin(email = email, totpSecret = secret)
        val session = createSession(admin)
        return AdminSeed(admin, session, accessToken(admin, session), secret)
    }

    fun bearer(token: String): String = "Bearer $token"

    /** The TOTP code for the current step shifted by [stepOffset] steps. */
    fun totpCode(secret: ByteArray, stepOffset: Int = 0): String =
        totpService.code(secret, totpService.currentStep() + stepOffset)

    companion object {
        const val DEFAULT_PASSWORD = "Correct-Horse-Battery-1"
    }
}
