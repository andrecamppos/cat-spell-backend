package com.catspell.api.admin.action

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.service.PhotoReviewService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Result of a photo approval: the photo id and whether this call approved it (false: it was already approved). */
data class ApprovePhotoResult(val photoId: UUID, val applied: Boolean)

/**
 * Audited photo review mutations (ADM-02, D-08, D-14). [approve] opens ONE transaction, runs the domain change inside it and
 * then writes exactly one audit row through the MANDATORY-propagation [AdminAuditService.record], so a rolled-back approval
 * removes its audit row and an applied approval can never commit without one.
 *
 * The acting admin comes only from the authenticated [AdminPrincipal]. The reason is optional here (D-08): blank counts as
 * absent. A repeat approval and every rejection write no audit row. No notice event and no quarantine event is published,
 * because approval is not a sanction. Reports are never read or changed (D-10).
 */
@Service
class AdminPhotoReviewActions(
    private val photoReviewService: PhotoReviewService,
    private val auditService: AdminAuditService
) {

    /** Approves a user or cat photo and writes one `PHOTO_APPROVED` audit row; an already approved photo is a silent no-op. */
    @Transactional
    fun approve(
        principal: AdminPrincipal,
        kind: PhotoKind,
        photoId: UUID,
        reason: String?,
        meta: AdminRequestMeta
    ): ApprovePhotoResult {
        val text = reason?.trim()?.takeIf { it.isNotEmpty() }
        val outcome = photoReviewService.approve(kind, photoId, principal.adminId)
        if (!outcome.applied) return ApprovePhotoResult(photoId, applied = false)
        auditService.record(
            action = AdminAuditAction.PHOTO_APPROVED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = kind.auditTargetType,
            targetId = photoId.toString(),
            reason = text,
            details = "ownerUserId=${outcome.ownerUserId}"
        )
        return ApprovePhotoResult(photoId, applied = true)
    }
}
