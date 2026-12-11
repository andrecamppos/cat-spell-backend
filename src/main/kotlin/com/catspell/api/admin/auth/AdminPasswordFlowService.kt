package com.catspell.api.admin.auth

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.admin.session.AdminSessionRepository
import com.catspell.api.common.exception.AdminAuthException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/** Sealed outcome of a password change. A failure is a value so its counter and audit evidence commit (ADM-12). */
sealed interface PasswordChangeResult {
    /** Forced mode succeeded: the next state-derived challenge, never a session. */
    data class NextChallenge(val challenge: AdminChallenge) : PasswordChangeResult

    /** Self-service mode succeeded. */
    data object Done : PasswordChangeResult

    /** Any authentication refusal; the controller throws the generic 401 after the transaction committed. */
    data object Failed : PasswordChangeResult
}

/**
 * Forced and self-service password change (D-07, D-12, D-13, ADM-09, ADM-10, ADM-12).
 *
 * Forced mode authenticates from a PASSWORD_CHANGE challenge, self-service from the access-token principal. Both
 * require the current password, and a wrong one counts in the shared per-account lockout. The admin row is locked
 * before any state is read, so two parallel submissions serialize: the second one observes the changed hash or the
 * cleared flag and is refused. The new password is validated only after the current one is verified, and both
 * policy checks throw before any write, so the rollback loses nothing. No password or token is ever logged or audited.
 */
@Service
class AdminPasswordFlowService(
    private val adminRepository: AdminRepository,
    private val passwordService: AdminPasswordService,
    private val lockoutPolicy: AdminLockoutPolicy,
    private val challengeIssuer: AdminChallengeIssuer,
    private val auditService: AdminAuditService,
    private val sessionRepository: AdminSessionRepository,
    private val jwtService: AdminJwtService,
    private val clock: Clock
) {

    @Transactional
    fun change(
        challengeToken: String?,
        principal: AdminPrincipal?,
        currentPassword: String,
        newPassword: String,
        meta: AdminRequestMeta
    ): PasswordChangeResult {
        val forced = !challengeToken.isNullOrBlank()
        val adminId = if (challengeToken != null && forced) {
            try {
                jwtService.parseChallenge(challengeToken, setOf(AdminChallengePurpose.PASSWORD_CHANGE)).adminId
            } catch (_: AdminAuthException) {
                // No account can be named from an unparseable or wrong-purpose challenge: nothing to audit.
                return PasswordChangeResult.Failed
            }
        } else {
            principal?.adminId ?: return PasswordChangeResult.Failed
        }

        // The row lock must precede every state check so parallel submissions serialize on it.
        val admin = adminRepository.findByIdForUpdate(adminId) ?: return PasswordChangeResult.Failed

        val now = clock.instant()
        val hadLock = admin.lockedUntil != null
        lockoutPolicy.clearIfExpired(admin, now)
        if (hadLock && admin.lockedUntil == null) admin.updatedAt = now

        if (!admin.enabled) return refused(admin, meta, currentPassword, "account_disabled")
        if (lockoutPolicy.isLocked(admin, now)) {
            return refused(admin, meta, currentPassword, "locked_until=${admin.lockedUntil}")
        }
        if (forced && !admin.mustChangePassword) return refused(admin, meta, currentPassword, "state_changed")

        if (!passwordService.matches(currentPassword, admin.passwordHash)) {
            val justLocked = lockoutPolicy.recordFailure(admin, now)
            admin.updatedAt = now
            failureRow(admin, meta, "bad_current_password")
            if (justLocked) {
                auditService.record(
                    action = AdminAuditAction.ADMIN_ACCOUNT_LOCKED,
                    outcome = AdminAuditOutcome.FAILURE,
                    actorAdminId = admin.id,
                    meta = meta,
                    details = "locked_until=${admin.lockedUntil}"
                )
            }
            return PasswordChangeResult.Failed
        }

        // Only now is the caller proven to know the current password, so policy feedback leaks nothing to a guesser.
        passwordService.requireValidNewPassword(newPassword)
        require(newPassword != currentPassword) { SAME_PASSWORD_MESSAGE }

        val id = requireNotNull(admin.id)
        admin.passwordHash = passwordService.hash(newPassword)
        admin.mustChangePassword = false
        admin.passwordChangedAt = now
        admin.updatedAt = now
        sessionRepository.revokeAllForAdmin(id, now, REVOKE_REASON)

        // A correct password alone does not reset the failure counters (D-12): only a completed second step does.
        auditService.record(
            action = AdminAuditAction.ADMIN_PASSWORD_CHANGED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = id,
            meta = meta,
            targetType = "ADMIN",
            targetId = id.toString(),
            details = if (forced) "mode=forced" else "mode=self_service"
        )

        return if (forced) PasswordChangeResult.NextChallenge(challengeIssuer.issueFor(admin)) else PasswordChangeResult.Done
    }

    /** Refusal that does not touch the counters (account state, not a guess); burns one BCrypt compare for timing parity. */
    private fun refused(admin: Admin, meta: AdminRequestMeta, currentPassword: String, details: String): PasswordChangeResult {
        passwordService.dummyMatches(currentPassword)
        failureRow(admin, meta, details)
        return PasswordChangeResult.Failed
    }

    private fun failureRow(admin: Admin, meta: AdminRequestMeta, details: String) {
        auditService.record(
            action = AdminAuditAction.ADMIN_PASSWORD_CHANGED,
            outcome = AdminAuditOutcome.FAILURE,
            actorAdminId = admin.id,
            meta = meta,
            details = details
        )
    }

    companion object {
        /** Fits the 32-character `revoked_reason` column. */
        const val REVOKE_REASON = "PASSWORD_CHANGED"
        const val SAME_PASSWORD_MESSAGE = "New password must differ from the current password"
    }
}
