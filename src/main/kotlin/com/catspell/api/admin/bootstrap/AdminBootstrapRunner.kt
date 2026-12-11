package com.catspell.api.admin.bootstrap

import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.session.AdminSessionRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

/**
 * Startup runner for the two environment-driven admin operations.
 *
 * Bootstrap (D-16): when `app.admin.bootstrap-email` and `app.admin.bootstrap-password` are set and the `admins`
 * table is empty, creates the first admin (ADMIN role, enabled, must change password) and audits it. Idempotent:
 * any existing admin row makes it a no-op, and the insert itself is race-free (empty-table gate, unique email,
 * conflict-ignoring insert), so two instances starting together create exactly one admin and one audit row.
 *
 * Recovery (D-02): when `app.admin.recovery-totp-email` and `app.admin.recovery-request-id` are set, clears that
 * admin's TOTP enrollment, revokes their sessions and audits it, once per distinct request id. TOTP only: the
 * password is never read or written here, and no account is created.
 *
 * Transactions use [TransactionTemplate] because a `@Transactional` method called from [run] on the same instance
 * would not be proxied. No log line, audit column or exception message ever contains the password or the email.
 */
@Component
class AdminBootstrapRunner(
    private val adminRepository: AdminRepository,
    private val adminSessionRepository: AdminSessionRepository,
    private val passwordService: AdminPasswordService,
    private val auditService: AdminAuditService,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
    @Value("\${app.admin.bootstrap-email:}") bootstrapEmail: String,
    @Value("\${app.admin.bootstrap-password:}") private val bootstrapPassword: String,
    @Value("\${app.admin.recovery-totp-email:}") recoveryEmail: String,
    @Value("\${app.admin.recovery-request-id:}") private val recoveryRequestId: String
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(AdminBootstrapRunner::class.java)
    private val transactionTemplate = TransactionTemplate(transactionManager)

    private val normalizedBootstrapEmail: String = bootstrapEmail.trim().lowercase()
    private val normalizedRecoveryEmail: String = recoveryEmail.trim().lowercase()

    init {
        validateConfiguration()
    }

    /**
     * Fails startup on a half-set or malformed configuration instead of silently skipping it. Every message is
     * fixed text: it never contains the supplied email, password or request id.
     */
    private fun validateConfiguration() {
        val hasBootstrapEmail = normalizedBootstrapEmail.isNotEmpty()
        val hasBootstrapPassword = bootstrapPassword.isNotEmpty()
        check(hasBootstrapEmail == hasBootstrapPassword) {
            "app.admin.bootstrap-email and app.admin.bootstrap-password must be set together"
        }
        val hasRecoveryEmail = normalizedRecoveryEmail.isNotEmpty()
        val hasRecoveryRequestId = recoveryRequestId.isNotEmpty()
        check(hasRecoveryEmail == hasRecoveryRequestId) {
            "app.admin.recovery-totp-email and app.admin.recovery-request-id must be set together"
        }

        if (hasBootstrapEmail) {
            val atSigns = normalizedBootstrapEmail.count { it == '@' }
            val local = normalizedBootstrapEmail.substringBefore('@')
            val domain = normalizedBootstrapEmail.substringAfter('@', "")
            check(
                atSigns == 1 && local.isNotEmpty() && domain.isNotEmpty() &&
                    normalizedBootstrapEmail.length <= MAX_EMAIL_LENGTH
            ) { "app.admin.bootstrap-email must be a valid email address" }
            try {
                passwordService.requireValidNewPassword(bootstrapPassword)
            } catch (_: IllegalArgumentException) {
                throw IllegalStateException(
                    "app.admin.bootstrap-password does not meet the password policy " +
                        "(minimum ${AdminPasswordService.MIN_LENGTH} characters, " +
                        "maximum ${AdminPasswordService.MAX_BYTES} bytes)"
                )
            }
        }

        if (hasRecoveryRequestId) {
            check(REQUEST_ID_PATTERN.matches(recoveryRequestId)) {
                "app.admin.recovery-request-id must be 1 to 128 characters from A-Z a-z 0-9 . _ : -"
            }
        }
    }

    override fun run(args: ApplicationArguments) {
        bootstrapFirstAdmin()
        recoverTotpIfRequested()
    }

    private fun bootstrapFirstAdmin() {
        if (normalizedBootstrapEmail.isEmpty() || bootstrapPassword.isEmpty()) return

        val created = transactionTemplate.execute {
            // Cheap guard first so a restart never pays for a BCrypt-12 hash.
            if (adminRepository.count() > 0L) return@execute false

            val id = UUID.randomUUID()
            val inserted = adminRepository.insertFirstAdminIfNone(
                id, normalizedBootstrapEmail, passwordService.hash(bootstrapPassword), clock.instant()
            )
            if (inserted == 1) {
                auditService.record(
                    AdminAuditAction.ADMIN_BOOTSTRAP_CREATED,
                    AdminAuditOutcome.SUCCESS,
                    null,
                    AdminRequestMeta.SYSTEM,
                    targetType = "ADMIN",
                    targetId = id.toString(),
                    reason = "bootstrap from environment"
                )
                true
            } else {
                // A concurrent instance won the race, or the email already exists.
                false
            }
        } == true

        if (created) {
            log.info("Admin bootstrap: first admin created from environment; the password must be changed at first login")
        }
    }

    private fun recoverTotpIfRequested() {
        if (normalizedRecoveryEmail.isEmpty() || recoveryRequestId.isEmpty()) return

        val applied = transactionTemplate.execute {
            val adminId = adminRepository.findByEmail(normalizedRecoveryEmail)?.id
            if (adminId == null) {
                log.warn("Admin TOTP recovery requested for an unknown admin; nothing changed")
                return@execute false
            }

            val now = clock.instant()
            // Single conditional UPDATE: applies once per distinct request id. The loaded entity is not re-saved
            // afterwards because the bulk update changed the row behind the persistence context.
            if (adminRepository.applyEnvTotpRecovery(adminId, recoveryRequestId, now) != 1) {
                return@execute false
            }
            adminSessionRepository.revokeAllForAdmin(adminId, now, "TOTP_RESET_ENV")
            auditService.record(
                AdminAuditAction.ADMIN_TOTP_RESET_ENV,
                AdminAuditOutcome.SUCCESS,
                null,
                AdminRequestMeta.SYSTEM,
                targetType = "ADMIN",
                targetId = adminId.toString(),
                reason = "env recovery",
                details = "request_id=$recoveryRequestId"
            )
            true
        } == true

        if (applied) {
            log.info("Admin TOTP recovery applied from environment; the admin must re-enroll at next login")
        }
    }

    private companion object {
        const val MAX_EMAIL_LENGTH = 255
        val REQUEST_ID_PATTERN = Regex("[A-Za-z0-9._:-]{1,128}")
    }
}
