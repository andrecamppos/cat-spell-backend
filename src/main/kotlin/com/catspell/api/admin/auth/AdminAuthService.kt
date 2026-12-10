package com.catspell.api.admin.auth

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/** Sealed outcome of the password step. A failure is a value, never a throw, so its evidence commits (ADM-12). */
sealed interface LoginResult {
    data class Challenge(val challenge: AdminChallenge) : LoginResult
    data object Failed : LoginResult
}

/**
 * Password step of the two-step admin login (ADM-08, ADM-10, D-12, D-13). A correct password yields only a
 * state-derived challenge, never a session; the TOTP step that issues one is added by plan 19-10.
 *
 * Every failure path returns [LoginResult.Failed] after writing its counter and audit row, and the controller throws
 * the generic 401 only after this transaction has committed: throwing here would roll the evidence back. Unknown,
 * disabled and locked accounts still spend one BCrypt comparison so timing does not separate them from a wrong
 * password. Neither the password nor the email is ever logged.
 */
@Service
class AdminAuthService(
    private val adminRepository: AdminRepository,
    private val passwordService: AdminPasswordService,
    private val lockoutPolicy: AdminLockoutPolicy,
    private val challengeIssuer: AdminChallengeIssuer,
    private val auditService: AdminAuditService,
    private val clock: Clock
) {

    @Transactional
    fun login(email: String, password: String, meta: AdminRequestMeta): LoginResult {
        val normalized = email.trim().lowercase()
        val admin = adminRepository.findByEmailForUpdate(normalized)

        if (admin == null) {
            passwordService.dummyMatches(password)
            audit(AdminAuditAction.ADMIN_LOGIN_FAILED, null, meta, normalized, "unknown_account")
            return LoginResult.Failed
        }

        val now = clock.instant()
        val hadLock = admin.lockedUntil != null
        lockoutPolicy.clearIfExpired(admin, now)
        if (hadLock && admin.lockedUntil == null) admin.updatedAt = now

        if (!admin.enabled) {
            passwordService.dummyMatches(password)
            audit(AdminAuditAction.ADMIN_LOGIN_FAILED, admin, meta, normalized, "account_disabled")
            return LoginResult.Failed
        }
        if (lockoutPolicy.isLocked(admin, now)) {
            passwordService.dummyMatches(password)
            audit(AdminAuditAction.ADMIN_LOGIN_FAILED, admin, meta, normalized, "locked_until=${admin.lockedUntil}")
            return LoginResult.Failed
        }

        if (!passwordService.matches(password, admin.passwordHash)) {
            val justLocked = lockoutPolicy.recordFailure(admin, now)
            admin.updatedAt = now
            audit(AdminAuditAction.ADMIN_LOGIN_FAILED, admin, meta, normalized, "bad_password")
            if (justLocked) {
                audit(AdminAuditAction.ADMIN_ACCOUNT_LOCKED, admin, meta, normalized, "locked_until=${admin.lockedUntil}")
            }
            return LoginResult.Failed
        }

        // Correct password: no audit row and no counter reset. Only a completed second step resets the counters, so
        // alternating a correct password with wrong codes cannot dodge the lock (D-12).
        return LoginResult.Challenge(challengeIssuer.issueFor(admin))
    }

    private fun audit(
        action: AdminAuditAction,
        admin: Admin?,
        meta: AdminRequestMeta,
        attemptedEmail: String,
        details: String
    ) {
        auditService.record(
            action = action,
            outcome = AdminAuditOutcome.FAILURE,
            actorAdminId = admin?.id,
            meta = meta,
            attemptedEmail = attemptedEmail,
            details = details
        )
    }
}
