package com.catspell.api.admin.account

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.auth.AdminLockoutPolicy
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.admin.session.AdminSessionRepository
import com.catspell.api.common.exception.AdminAuthException
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Minimal admin account management (D-04). Every mutation writes exactly one audit row with its mandatory reason in
 * the same transaction (D-08, D-09); business rejections throw before any write, so they roll back and leave no row.
 * No method ever returns, stores in audit text or logs a password hash, temporary password or TOTP secret.
 */
@Service
class AdminAccountService(
    private val adminRepository: AdminRepository,
    private val sessionRepository: AdminSessionRepository,
    private val passwordService: AdminPasswordService,
    private val lockoutPolicy: AdminLockoutPolicy,
    private val auditService: AdminAuditService,
    private val clock: Clock
) {

    /** Ordered by creation time ascending with the id as tie-breaker, so the order is total and stable. */
    @Transactional(readOnly = true)
    fun list(): List<AdminSummary> {
        val now = clock.instant()
        return adminRepository.findAllByOrderByCreatedAtAsc()
            .sortedWith(compareBy<Admin> { it.createdAt }.thenBy { it.id })
            .map { toSummary(it, now) }
    }

    /**
     * Creates an admin whose temporary password only leads to the forced-change state (D-07): `must_change_password`
     * is true and no TOTP material exists. `saveAndFlush` makes a unique-email race surface inside this method.
     */
    @Transactional
    fun create(principal: AdminPrincipal, request: CreateAdminRequest, meta: AdminRequestMeta): AdminSummary {
        val email = requireNotNull(request.email).trim().lowercase()
        val temporaryPassword = requireNotNull(request.temporaryPassword)
        val reason = requireNotNull(request.reason).trim()
        require(EMAIL_SHAPE.matches(email)) { "Invalid email address" }

        if (adminRepository.existsByEmail(email)) {
            throw AdminConflictException("ADMIN_EMAIL_EXISTS", "An admin with this email already exists")
        }
        passwordService.requireValidNewPassword(temporaryPassword)

        val now = clock.instant()
        val saved = adminRepository.saveAndFlush(
            Admin(
                email = email,
                passwordHash = passwordService.hash(temporaryPassword),
                enabled = true,
                mustChangePassword = true,
                createdByAdminId = principal.adminId,
                createdAt = now,
                updatedAt = now
            )
        )
        val id = requireNotNull(saved.id)
        auditService.record(
            action = AdminAuditAction.ADMIN_CREATED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_TYPE,
            targetId = id.toString(),
            reason = reason,
            details = "email=$email"
        )
        return toSummary(saved, now)
    }

    /**
     * Disables another admin (D-05, D-06). Order matters for concurrency: refuse a self-action, lock every enabled admin
     * row in id order, then lock and check the target, then guard against stranding the deployment, then confirm the actor is still active. Two admins
     * disabling each other therefore serialize on the first locked row, and the loser re-reads the winner's committed
     * state and finds itself the last active admin. The target's sessions are revoked in the same transaction, so the
     * very next request of the target is refused although its access token has not expired.
     */
    @Transactional
    fun disable(principal: AdminPrincipal, targetId: UUID, reason: String, meta: AdminRequestMeta): AdminSummary {
        refuseSelfAction(principal, targetId)
        val activeIds = adminRepository.lockActiveAdminIds()
        val target = loadForUpdate(targetId)
        if (!target.enabled) {
            throw AdminConflictException("ADMIN_STATE_UNCHANGED", "Admin is already disabled")
        }
        if (activeIds.none { it != targetId }) {
            throw AdminConflictException("LAST_ACTIVE_ADMIN", "The last active admin cannot be disabled")
        }
        // An actor disabled between the filter check and this lock must not keep mutating other admins.
        if (activeIds.none { it == principal.adminId }) {
            throw AdminAuthException()
        }

        val now = clock.instant()
        target.enabled = false
        target.updatedAt = now
        val revoked = sessionRepository.revokeAllForAdmin(targetId, now, REASON_DISABLED)
        record(AdminAuditAction.ADMIN_DISABLED, principal, target, reason, meta, "sessions_revoked=$revoked")
        return toSummary(target, now)
    }

    /** Re-enables another admin. Already enabled is a 409 and writes nothing. */
    @Transactional
    fun enable(principal: AdminPrincipal, targetId: UUID, reason: String, meta: AdminRequestMeta): AdminSummary {
        refuseSelfAction(principal, targetId)
        val target = loadForUpdate(targetId)
        if (target.enabled) {
            throw AdminConflictException("ADMIN_STATE_UNCHANGED", "Admin is already enabled")
        }

        val now = clock.instant()
        target.enabled = true
        target.updatedAt = now
        record(AdminAuditAction.ADMIN_ENABLED, principal, target, reason, meta, null)
        return toSummary(target, now)
    }

    /**
     * Clears another admin's TOTP secret, confirmation and last-used step and revokes their sessions (D-02), so the
     * next login returns an enrollment challenge. Resetting your own TOTP is refused.
     */
    @Transactional
    fun resetTotp(principal: AdminPrincipal, targetId: UUID, reason: String, meta: AdminRequestMeta): AdminSummary {
        refuseSelfAction(principal, targetId)
        val target = loadForUpdate(targetId)

        val now = clock.instant()
        target.totpSecretEnc = null
        target.totpConfirmedAt = null
        target.totpLastUsedStep = null
        target.updatedAt = now
        val revoked = sessionRepository.revokeAllForAdmin(targetId, now, REASON_TOTP_RESET)
        record(AdminAuditAction.ADMIN_TOTP_RESET, principal, target, reason, meta, "sessions_revoked=$revoked")
        return toSummary(target, now)
    }

    /**
     * Replaces another admin's password with a new temporary one (D-07): only the BCrypt hash is stored,
     * `must_change_password` becomes true and every session is revoked. Lockout state is left alone (unlock is separate).
     */
    @Transactional
    fun resetPassword(
        principal: AdminPrincipal,
        targetId: UUID,
        temporaryPassword: String,
        reason: String,
        meta: AdminRequestMeta
    ): AdminSummary {
        refuseSelfAction(principal, targetId)
        passwordService.requireValidNewPassword(temporaryPassword)
        val target = loadForUpdate(targetId)

        val now = clock.instant()
        target.passwordHash = passwordService.hash(temporaryPassword)
        target.mustChangePassword = true
        target.updatedAt = now
        val revoked = sessionRepository.revokeAllForAdmin(targetId, now, REASON_PASSWORD_RESET)
        record(AdminAuditAction.ADMIN_PASSWORD_RESET, principal, target, reason, meta, "sessions_revoked=$revoked")
        return toSummary(target, now)
    }

    /** Clears another admin's failure counters and lock immediately (D-12). Idempotent for an unlocked admin. */
    @Transactional
    fun unlock(principal: AdminPrincipal, targetId: UUID, reason: String, meta: AdminRequestMeta): AdminSummary {
        refuseSelfAction(principal, targetId)
        val target = loadForUpdate(targetId)

        val now = clock.instant()
        val wasLocked = target.lockedUntil?.isAfter(now) == true
        lockoutPolicy.recordSuccess(target)
        target.updatedAt = now
        record(AdminAuditAction.ADMIN_UNLOCKED, principal, target, reason, meta, "was_locked=$wasLocked")
        return toSummary(target, now)
    }

    /** A hijacked session must not rewrite its own factors or state; D-04 and D-12 define these as actions on another admin. */
    private fun refuseSelfAction(principal: AdminPrincipal, targetId: UUID) {
        if (principal.adminId == targetId) {
            throw AdminConflictException("SELF_ACTION_NOT_ALLOWED", "You cannot perform this action on your own account")
        }
    }

    private fun loadForUpdate(targetId: UUID): Admin =
        adminRepository.findByIdForUpdate(targetId) ?: throw ResourceNotFoundException("Admin not found")

    private fun record(
        action: AdminAuditAction,
        principal: AdminPrincipal,
        target: Admin,
        reason: String,
        meta: AdminRequestMeta,
        extra: String?
    ) {
        auditService.record(
            action = action,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_TYPE,
            targetId = requireNotNull(target.id).toString(),
            reason = reason,
            details = listOfNotNull("email=${target.email}", extra).joinToString(";")
        )
    }

    private fun toSummary(admin: Admin, now: Instant): AdminSummary = AdminSummary(
        id = requireNotNull(admin.id),
        email = admin.email,
        enabled = admin.enabled,
        mustChangePassword = admin.mustChangePassword,
        totpEnrolled = admin.totpConfirmedAt != null,
        locked = admin.lockedUntil?.isAfter(now) == true,
        lockedUntil = admin.lockedUntil,
        createdAt = admin.createdAt
    )

    private companion object {
        const val TARGET_TYPE = "ADMIN"

        // Session revocation reason codes; each fits the 32-character revoked_reason column.
        const val REASON_DISABLED = "ADMIN_DISABLED"
        const val REASON_TOTP_RESET = "TOTP_RESET"
        const val REASON_PASSWORD_RESET = "PASSWORD_RESET"

        val EMAIL_SHAPE = Regex("^[^@\\s]+@[^@\\s]+$")
    }
}
