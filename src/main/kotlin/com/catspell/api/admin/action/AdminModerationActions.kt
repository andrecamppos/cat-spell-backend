package com.catspell.api.admin.action

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.event.ModerationNoticeEvent
import com.catspell.api.moderation.event.NoticeKind
import com.catspell.api.moderation.event.noticeLabel
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.WarningService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Result of a warn action: the id of the appended warning row. */
data class WarnResult(val warningId: UUID)

/**
 * Audited moderation mutations (SANC-07, D-01, D-03, D-05). Each method opens ONE transaction, runs the domain call inside
 * it (the services join the outer transaction) and then writes exactly one audit row through the MANDATORY-propagation
 * [AdminAuditService.record]. Anything that rolls the mutation back therefore also removes its audit row, and a mutation
 * can never commit without one.
 *
 * The acting admin comes only from the authenticated [AdminPrincipal]. A business rejection (unknown user) throws before
 * the audit write and leaves no row. Audit `details` never name a reporter.
 *
 * The user notice (ADM-06) is published from here, inside the transaction, after the audit row; it is delivered only after
 * commit, so a rolled-back action sends nothing. Publishing from this wrapper and not from the domain services keeps
 * no-ops and lifts silent (D-08).
 */
@Service
class AdminModerationActions(
    private val userRepository: UserRepository,
    private val warningService: WarningService,
    private val auditService: AdminAuditService,
    private val eventPublisher: ApplicationEventPublisher
) {

    /**
     * Appends one warning for [userId] (D-06) and one `USER_WARNED` audit row. Warning changes no access and is allowed on
     * an already sanctioned user; repeated calls append repeated rows (D-07).
     */
    @Transactional
    fun warn(
        principal: AdminPrincipal,
        userId: UUID,
        reasonCode: SanctionReasonCode,
        reason: String,
        meta: AdminRequestMeta
    ): WarnResult {
        if (!userRepository.existsById(userId)) throw ResourceNotFoundException("User not found")
        val text = reason.trim()
        val warning = warningService.warn(userId, principal.adminId, reasonCode, text)
        val warningId = requireNotNull(warning.id)
        auditService.record(
            action = AdminAuditAction.USER_WARNED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_USER,
            targetId = userId.toString(),
            reason = text,
            details = "warningId=$warningId; reasonCode=${reasonCode.name}"
        )
        eventPublisher.publishEvent(
            ModerationNoticeEvent(userId, NoticeKind.WARNING, warningId, reasonCode.noticeLabel(), text, null)
        )
        return WarnResult(warningId)
    }

    private companion object {
        const val TARGET_USER = "USER"
    }
}
