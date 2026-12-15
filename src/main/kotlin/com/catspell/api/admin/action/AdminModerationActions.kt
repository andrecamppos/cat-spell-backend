package com.catspell.api.admin.action

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.event.ModerationNoticeEvent
import com.catspell.api.moderation.event.NoticeKind
import com.catspell.api.moderation.event.PhotoQuarantineRequestedEvent
import com.catspell.api.moderation.event.noticeLabel
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.model.ReportRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.PhotoRemovalService
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.moderation.service.WarningService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Result of a warn action: the id of the appended warning row. */
data class WarnResult(val warningId: UUID)

/** Result of a suspend action: the sanction id and the instant the suspension ends (injected clock plus the duration). */
data class SuspendResult(val sanctionId: UUID, val endsAt: Instant)

/** Result of a ban action: the BAN row id, and whether this call created it (false: the user was already banned, A2). */
data class BanResult(val sanctionId: UUID, val applied: Boolean)

/** Result of a lift action: how many open sanctions were lifted (0 is a silent no-op, D-04). */
data class LiftResult(val liftedCount: Int)

/** Result of a photo removal: the photo id and whether this call removed it (false: it was already removed, A2). */
data class RemovePhotoResult(val photoId: UUID, val applied: Boolean)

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
 *
 * Warn, suspend and ban accept an optional `reportId` that links the action to the report it answers (D-01). The link is
 * record-only metadata stored in the warning or sanction row and appended to the audit details only when present. A ban on
 * an already banned user returns the existing ban with `applied=false` and links nothing.
 */
@Service
class AdminModerationActions(
    private val userRepository: UserRepository,
    private val warningService: WarningService,
    private val sanctionService: SanctionService,
    private val photoRemovalService: PhotoRemovalService,
    private val userSanctionRepository: UserSanctionRepository,
    private val reportRepository: ReportRepository,
    private val auditService: AdminAuditService,
    private val eventPublisher: ApplicationEventPublisher,
    private val clock: Clock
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
        meta: AdminRequestMeta,
        reportId: UUID? = null
    ): WarnResult {
        if (!userRepository.existsById(userId)) throw ResourceNotFoundException("User not found")
        requireReportAbout(reportId, userId)
        val text = reason.trim()
        val warning = warningService.warn(userId, principal.adminId, reasonCode, text, reportId)
        val warningId = requireNotNull(warning.id)
        auditService.record(
            action = AdminAuditAction.USER_WARNED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_USER,
            targetId = userId.toString(),
            reason = text,
            details = "warningId=$warningId; reasonCode=${reasonCode.name}${reportLink(reportId)}"
        )
        eventPublisher.publishEvent(
            ModerationNoticeEvent(userId, NoticeKind.WARNING, warningId, reasonCode.noticeLabel(), text, null)
        )
        return WarnResult(warningId)
    }

    /**
     * Suspends [userId] for [durationDays] days (D-01, D-02) and writes one `USER_SUSPENDED` audit row. The per-user row lock
     * is taken first, so a missing user is a 404 (never an FK failure) and concurrent actions on one user serialize. A user
     * with an open BAN is refused with a 409 conflict (A3); an already suspended user simply gets one more open
     * suspension (D-04). The end is computed from the injected [Clock] only. Revoking refresh tokens and evicting the gate
     * entry is [SanctionService.suspend]'s job, not repeated here.
     */
    @Transactional
    fun suspend(
        principal: AdminPrincipal,
        userId: UUID,
        reasonCode: SanctionReasonCode,
        reason: String,
        durationDays: Int,
        meta: AdminRequestMeta,
        reportId: UUID? = null
    ): SuspendResult {
        if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
        requireReportAbout(reportId, userId)
        val now = clock.instant()
        if (userSanctionRepository.findOpenByUserIds(listOf(userId), now).any { it.type == SanctionType.BAN }) {
            throw AdminConflictException("USER_ALREADY_BANNED", "User is already banned")
        }
        val text = reason.trim()
        val endsAt = now.plus(Duration.ofDays(durationDays.toLong()))
        val sanction = sanctionService.suspend(userId, principal.adminId, endsAt, reasonCode, text, reportId)
        val sanctionId = requireNotNull(sanction.id)
        auditService.record(
            action = AdminAuditAction.USER_SUSPENDED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_USER,
            targetId = userId.toString(),
            reason = text,
            details = "sanctionId=$sanctionId; reasonCode=${reasonCode.name}; durationDays=$durationDays; endsAt=$endsAt${reportLink(reportId)}"
        )
        eventPublisher.publishEvent(
            ModerationNoticeEvent(userId, NoticeKind.SUSPENSION, sanctionId, reasonCode.noticeLabel(), text, endsAt)
        )
        return SuspendResult(sanctionId, endsAt)
    }

    /**
     * Bans [userId] (D-01) and writes one `USER_BANNED` audit row. Matches, the email denylist and refresh token revocation
     * are [SanctionService.ban]'s side effects and are not repeated here. The row lock is taken before the open-BAN lookup
     * so two concurrent requests serialize: the loser sees the winner's committed BAN and returns it with `applied=false`,
     * writing no audit row and publishing no notice (D-04, A2).
     */
    @Transactional
    fun ban(
        principal: AdminPrincipal,
        userId: UUID,
        reasonCode: SanctionReasonCode,
        reason: String,
        meta: AdminRequestMeta,
        reportId: UUID? = null
    ): BanResult {
        if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
        requireReportAbout(reportId, userId)
        userSanctionRepository.findOpenByUserIds(listOf(userId), clock.instant())
            .firstOrNull { it.type == SanctionType.BAN }
            ?.let { return BanResult(requireNotNull(it.id), applied = false) }
        val text = reason.trim()
        val sanction = sanctionService.ban(userId, principal.adminId, reasonCode, text, reportId)
        val sanctionId = requireNotNull(sanction.id)
        auditService.record(
            action = AdminAuditAction.USER_BANNED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_USER,
            targetId = userId.toString(),
            reason = text,
            details = "sanctionId=$sanctionId; reasonCode=${reasonCode.name}${reportLink(reportId)}"
        )
        eventPublisher.publishEvent(
            ModerationNoticeEvent(userId, NoticeKind.BAN, sanctionId, reasonCode.noticeLabel(), text, null)
        )
        return BanResult(sanctionId, applied = true)
    }

    /**
     * Lifts every open sanction of [userId] (D-01) and writes one `SANCTIONS_LIFTED` audit row carrying the reason (the
     * sanction table has no lift-reason column, A6). A lift with nothing open is a silent no-op: no audit row. A lift never
     * notifies the user (D-08).
     */
    @Transactional
    fun lift(principal: AdminPrincipal, userId: UUID, reason: String, meta: AdminRequestMeta): LiftResult {
        if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
        val lifted = sanctionService.lift(userId, principal.adminId)
        if (lifted == 0) return LiftResult(0)
        auditService.record(
            action = AdminAuditAction.SANCTIONS_LIFTED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_USER,
            targetId = userId.toString(),
            reason = reason.trim(),
            details = "liftedCount=$lifted"
        )
        return LiftResult(lifted)
    }

    /**
     * Soft-removes a user or cat photo (D-01, D-13) and writes one `PHOTO_REMOVED` audit row. The photo's owner (for a cat
     * photo, the cat's owner) is told after commit, even when sanctioned. A photo that is already removed is a silent no-op:
     * no audit row, no notice (A2). A photo that is not ACTIVE is a 409 and an unknown photo a 404; both throw before any
     * write, so nothing is audited or sent. The photo row lock lives in [PhotoRemovalService], so concurrent removals
     * collapse to one effect. No storage object is touched here (D-15).
     */
    @Transactional
    fun removePhoto(
        principal: AdminPrincipal,
        kind: PhotoKind,
        photoId: UUID,
        reasonCode: SanctionReasonCode,
        reason: String,
        meta: AdminRequestMeta
    ): RemovePhotoResult {
        val text = reason.trim()
        val outcome = photoRemovalService.remove(kind, photoId, principal.adminId, reasonCode, text)
        if (!outcome.applied) return RemovePhotoResult(photoId, applied = false)
        auditService.record(
            action = AdminAuditAction.PHOTO_REMOVED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = kind.auditTargetType,
            targetId = photoId.toString(),
            reason = text,
            details = "ownerUserId=${outcome.ownerUserId}; reasonCode=${reasonCode.name}"
        )
        eventPublisher.publishEvent(
            ModerationNoticeEvent(outcome.ownerUserId, NoticeKind.PHOTO_REMOVED, photoId, reasonCode.noticeLabel(), text, null)
        )
        // Storage is moved only after commit and never on the request thread; the sweeper finishes anything interrupted (D-15).
        eventPublisher.publishEvent(PhotoQuarantineRequestedEvent(kind, photoId))
        return RemovePhotoResult(photoId, applied = true)
    }

    /**
     * Validates the optional report link of warn, suspend and ban: no id is fine, an unknown report is a 404 and a report
     * about another user is a 400. Called before any write, so a bad link is a rejection that leaves nothing behind. The link
     * is record-only metadata; the reporter is never read.
     */
    private fun requireReportAbout(reportId: UUID?, userId: UUID) {
        if (reportId == null) return
        val reportedUserId = reportRepository.findReportedUserId(reportId) ?: throw ResourceNotFoundException("Report not found")
        if (reportedUserId != userId) throw IllegalArgumentException("Report does not concern this user")
    }

    /** The audit details suffix for a linked report; empty without a link so existing audit text stays byte-identical. */
    private fun reportLink(reportId: UUID?): String = if (reportId == null) "" else "; reportId=$reportId"

    private companion object {
        const val TARGET_USER = "USER"
    }
}
