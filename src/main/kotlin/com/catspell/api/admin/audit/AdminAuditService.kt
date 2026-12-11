package com.catspell.api.admin.audit

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Writes append-only audit rows in the SAME transaction as the mutation they record (ADM-12, D-09).
 *
 * [record] is `Propagation.MANDATORY`: calling it outside a transaction throws instead of silently writing an
 * orphan row, and the row commits or rolls back together with the caller. `occurredAt` is stamped from the
 * injected [Clock], never `Instant.now()`. Over-long values are truncated to the column bounds rather than
 * failing, because a formatting problem in the audit text must never abort the audited mutation.
 *
 * `reason` and `details` are free text. Callers must NEVER pass raw invite codes, passwords, temporary
 * passwords, TOTP secrets, refresh tokens or challenge tokens in them. Mandatory-reason rules belong in
 * request DTOs; this writer accepts a null reason (own-session and password events carry none, D-08).
 */
@Service
class AdminAuditService(
    private val auditLogRepository: AdminAuditLogRepository,
    private val clock: Clock
) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun record(
        action: AdminAuditAction,
        outcome: AdminAuditOutcome,
        actorAdminId: UUID?,
        meta: AdminRequestMeta,
        attemptedEmail: String? = null,
        targetType: String? = null,
        targetId: String? = null,
        reason: String? = null,
        details: String? = null
    ): AdminAuditLog =
        auditLogRepository.save(
            AdminAuditLog(
                occurredAt = clock.instant(),
                actorAdminId = actorAdminId,
                attemptedEmail = attemptedEmail?.take(MAX_EMAIL),
                action = action.name,
                targetType = targetType?.take(MAX_TARGET_TYPE),
                targetId = targetId?.take(MAX_TARGET_ID),
                reason = reason?.take(MAX_REASON),
                outcome = outcome.name,
                ip = meta.ip?.take(MAX_IP),
                userAgent = meta.userAgent?.take(MAX_USER_AGENT),
                details = details?.take(MAX_DETAILS)
            )
        )

    private companion object {
        const val MAX_EMAIL = 255
        const val MAX_TARGET_TYPE = 32
        const val MAX_TARGET_ID = 64
        const val MAX_REASON = 1000
        const val MAX_DETAILS = 4000
        const val MAX_IP = 45
        const val MAX_USER_AGENT = 512
    }
}
