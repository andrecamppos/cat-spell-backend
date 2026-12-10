package com.catspell.api.admin.account

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/**
 * Minimal admin account management (D-04). Every mutation writes exactly one audit row with its mandatory reason in
 * the same transaction (D-08, D-09); business rejections throw before any write, so they roll back and leave no row.
 * No method ever returns, stores in audit text or logs a password hash, temporary password or TOTP secret.
 */
@Service
class AdminAccountService(
    private val adminRepository: AdminRepository,
    private val passwordService: AdminPasswordService,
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
        val EMAIL_SHAPE = Regex("^[^@\\s]+@[^@\\s]+$")
    }
}
