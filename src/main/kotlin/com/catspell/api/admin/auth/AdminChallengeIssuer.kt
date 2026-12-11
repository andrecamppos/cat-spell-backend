package com.catspell.api.admin.auth

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/**
 * Derives the next login step from the admin's CURRENT database state and issues the matching challenge token (D-13).
 * Joins the caller's transaction ([Propagation.MANDATORY]) because a fresh enrollment writes the pending TOTP secret
 * onto the managed admin row. The pending secret is never logged.
 */
@Component
class AdminChallengeIssuer(
    private val jwtService: AdminJwtService,
    private val totpService: TotpService,
    private val totpSecretCipher: TotpSecretCipher,
    private val clock: Clock
) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun issueFor(admin: Admin): AdminChallenge {
        val adminId = requireNotNull(admin.id)
        if (admin.mustChangePassword) {
            return AdminChallenge(
                status = AdminLoginStatus.PASSWORD_CHANGE_REQUIRED,
                challengeToken = jwtService.issueChallenge(adminId, AdminChallengePurpose.PASSWORD_CHANGE)
            )
        }
        if (admin.totpConfirmedAt == null) {
            // D-01: a fresh pending secret replaces any earlier unconfirmed one, stored encrypted, shown exactly once.
            val secret = totpService.generateSecret()
            admin.totpSecretEnc = totpSecretCipher.encrypt(secret)
            admin.updatedAt = clock.instant()
            return AdminChallenge(
                status = AdminLoginStatus.TOTP_ENROLLMENT_REQUIRED,
                challengeToken = jwtService.issueChallenge(adminId, AdminChallengePurpose.TOTP_ENROLL),
                otpauthUri = totpService.otpauthUri(admin.email, secret),
                totpSecret = totpService.base32Secret(secret)
            )
        }
        return AdminChallenge(
            status = AdminLoginStatus.TOTP_REQUIRED,
            challengeToken = jwtService.issueChallenge(adminId, AdminChallengePurpose.TOTP)
        )
    }
}
