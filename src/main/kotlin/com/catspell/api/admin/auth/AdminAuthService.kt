package com.catspell.api.admin.auth

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.session.AdminSessionService
import com.catspell.api.admin.session.AdminSessionTokens
import com.catspell.api.common.exception.AdminAuthException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/** Sealed outcome of the password step. A failure is a value, never a throw, so its evidence commits (ADM-12). */
sealed interface LoginResult {
    data class Challenge(val challenge: AdminChallenge) : LoginResult
    data object Failed : LoginResult
}

/** Sealed outcome of the TOTP step. Only [Success] carries a session; every refusal is [Failed] (generic 401). */
sealed interface TotpResult {
    data class Success(val tokens: AdminSessionTokens) : TotpResult
    data object Failed : TotpResult
}

/**
 * Two-step admin login (ADM-08, ADM-10, D-12, D-13). A correct password yields only a state-derived challenge, never a
 * session; [verifyTotp] is the only place a session is created.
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
    private val sessionService: AdminSessionService,
    private val totpService: TotpService,
    private val totpSecretCipher: TotpSecretCipher,
    private val jwtService: AdminJwtService,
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

    /**
     * Second step (D-01, D-03, D-12, D-13). Re-derives everything from the row under a row lock: the challenge only
     * proves the first factor was passed, so a disabled, locked, must-change or state-changed account is refused here
     * even with a valid challenge. The code is accepted for the current step and one either side, and the replay guard
     * is the conditional [AdminRepository.claimTotpStep]: of two parallel requests with the same code exactly one claims
     * the step. Failures return [TotpResult.Failed] after writing their counter and audit row, so the evidence commits.
     */
    @Transactional
    fun verifyTotp(challengeToken: String, code: String, meta: AdminRequestMeta): TotpResult {
        val claims = try {
            jwtService.parseChallenge(challengeToken, setOf(AdminChallengePurpose.TOTP, AdminChallengePurpose.TOTP_ENROLL))
        } catch (_: AdminAuthException) {
            // No account can be named from an unparseable challenge, so there is nothing to audit.
            return TotpResult.Failed
        }
        val adminId = claims.adminId
        val admin = adminRepository.findByIdForUpdate(adminId) ?: return TotpResult.Failed

        val now = clock.instant()
        val hadLock = admin.lockedUntil != null
        lockoutPolicy.clearIfExpired(admin, now)
        if (hadLock && admin.lockedUntil == null) admin.updatedAt = now

        if (!admin.enabled) return totpRefused(admin, meta, "account_disabled")
        if (lockoutPolicy.isLocked(admin, now)) return totpRefused(admin, meta, "locked_until=${admin.lockedUntil}")
        if (admin.mustChangePassword) return totpRefused(admin, meta, "password_change_pending")

        val enrolling = claims.purpose == AdminChallengePurpose.TOTP_ENROLL
        val secretEnc = admin.totpSecretEnc
        val stateMatches = secretEnc != null && (admin.totpConfirmedAt == null) == enrolling
        if (!stateMatches || secretEnc == null) return totpRefused(admin, meta, "state_changed")

        val step = totpService.matchingStep(totpSecretCipher.decrypt(secretEnc), code)
        if (step == null) return totpCodeFailed(admin, meta, now, "bad_code")
        if (adminRepository.claimTotpStep(adminId, step) == 0) return totpCodeFailed(admin, meta, now, "replay")
        // The bulk update bypassed the persistence context; align the managed entity so the flush agrees.
        admin.totpLastUsedStep = step

        if (enrolling) {
            admin.totpConfirmedAt = now
            auditService.record(
                action = AdminAuditAction.ADMIN_TOTP_ENROLLED,
                outcome = AdminAuditOutcome.SUCCESS,
                actorAdminId = adminId,
                meta = meta,
                targetType = "ADMIN",
                targetId = adminId.toString()
            )
        }
        lockoutPolicy.recordSuccess(admin)
        admin.updatedAt = now

        val tokens = sessionService.issue(admin, meta, now)
        auditService.record(
            action = AdminAuditAction.ADMIN_LOGIN_SUCCESS,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = adminId,
            meta = meta,
            targetType = "SESSION",
            targetId = tokens.sessionId.toString()
        )
        return TotpResult.Success(tokens)
    }

    /** Refusal that does not touch the counters (account state, not a guess). */
    private fun totpRefused(admin: Admin, meta: AdminRequestMeta, details: String): TotpResult {
        totpFailureRow(admin, meta, details)
        return TotpResult.Failed
    }

    /** A wrong or replayed code counts in the same per-account counter as a wrong password (D-12). */
    private fun totpCodeFailed(admin: Admin, meta: AdminRequestMeta, now: Instant, details: String): TotpResult {
        val justLocked = lockoutPolicy.recordFailure(admin, now)
        admin.updatedAt = now
        totpFailureRow(admin, meta, details)
        if (justLocked) {
            auditService.record(
                action = AdminAuditAction.ADMIN_ACCOUNT_LOCKED,
                outcome = AdminAuditOutcome.FAILURE,
                actorAdminId = admin.id,
                meta = meta,
                details = "locked_until=${admin.lockedUntil}"
            )
        }
        return TotpResult.Failed
    }

    private fun totpFailureRow(admin: Admin, meta: AdminRequestMeta, details: String) {
        auditService.record(
            action = AdminAuditAction.ADMIN_TOTP_FAILED,
            outcome = AdminAuditOutcome.FAILURE,
            actorAdminId = admin.id,
            meta = meta,
            details = details
        )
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
