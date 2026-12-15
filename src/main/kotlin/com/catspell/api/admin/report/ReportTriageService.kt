package com.catspell.api.admin.report

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.ReportRepository
import com.catspell.api.moderation.model.ReportStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Result of a claim: the report, its new status and the claim that was stored (admin from the principal, time from the clock). */
data class ReportStateResult(
    val reportId: UUID,
    val status: ReportStatus,
    val claimedByAdminId: UUID?,
    val claimedAt: Instant?
)

/**
 * Audited report triage mutations (ADM-03, RPT-02, D-05, D-16). Each method opens ONE transaction, changes the report
 * with a single conditional UPDATE whose row count decides the winner (never read-then-write) and then writes exactly one
 * audit row through the MANDATORY-propagation [AdminAuditService.record]. Anything that rolls the mutation back therefore
 * also removes its audit row, and a mutation can never commit without one.
 *
 * The acting admin comes only from the authenticated [AdminPrincipal] and the time only from the injected [Clock]. A
 * business rejection (unknown report, report not open) throws before the audit write, so the loser of a race and every
 * refused call leaves no row. Audit `details` never name a reporter, and neither does any message thrown here (D-14).
 */
@Service
class ReportTriageService(
    private val reportRepository: ReportRepository,
    private val auditService: AdminAuditService,
    private val clock: Clock,
    private val claimPolicy: ReportClaimPolicy
) {

    /**
     * Moves one OPEN report to IN_REVIEW for [principal] (D-05) and writes one `REPORT_CLAIMED` audit row. Of two
     * concurrent claimers exactly one updates the row; the other gets a 409 `REPORT_NOT_OPEN` and writes nothing.
     */
    @Transactional
    fun claim(principal: AdminPrincipal, reportId: UUID, reason: String, meta: AdminRequestMeta): ReportStateResult {
        val now = clock.instant()
        val rows = reportRepository.claim(reportId, principal.adminId, now, ReportStatus.OPEN, ReportStatus.IN_REVIEW)
        if (rows == 0) rejectUnchanged(reportId)
        val reportedUserId = requireNotNull(reportRepository.findReportedUserId(reportId))
        auditService.record(
            action = AdminAuditAction.REPORT_CLAIMED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_REPORT,
            targetId = reportId.toString(),
            reason = reason.trim(),
            details = "reportedUserId=$reportedUserId"
        )
        return ReportStateResult(reportId, ReportStatus.IN_REVIEW, principal.adminId, now)
    }

    /**
     * Returns one report to OPEN for the admin who holds the claim (D-06) and writes one `REPORT_RELEASED` audit row. The
     * caller's id is part of the UPDATE predicate, so another admin's claim, an OPEN report and a RESOLVED report all
     * update 0 rows and are refused with 409 `REPORT_NOT_CLAIMED_BY_YOU` without naming anyone and without an audit row.
     */
    @Transactional
    fun release(principal: AdminPrincipal, reportId: UUID, reason: String, meta: AdminRequestMeta): ReportStateResult {
        val rows = reportRepository.release(reportId, principal.adminId, ReportStatus.IN_REVIEW, ReportStatus.OPEN)
        if (rows == 0) rejectUnchanged(reportId, CODE_NOT_CLAIMED_BY_YOU, "Report is not claimed by you")
        val reportedUserId = requireNotNull(reportRepository.findReportedUserId(reportId))
        auditService.record(
            action = AdminAuditAction.REPORT_RELEASED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_REPORT,
            targetId = reportId.toString(),
            reason = reason.trim(),
            details = "reportedUserId=$reportedUserId"
        )
        return ReportStateResult(reportId, ReportStatus.OPEN, null, null)
    }

    /**
     * Hands a stale claim to [principal] (D-06) and writes one `REPORT_TAKEN_OVER` audit row. The cutoff comes from the
     * injected clock through [ReportClaimPolicy], so a claim exactly one TTL old is taken over and one second younger is
     * refused with 409 `REPORT_CLAIM_NOT_STALE`. A report that is not IN_REVIEW is 409 `REPORT_NOT_IN_REVIEW`. The holder
     * may take over its own stale claim (a refreshed `claimed_at`). The audit details name only the reported user: the
     * previous claimer is not read here because a read before the UPDATE could be wrong under a race.
     */
    @Transactional
    fun takeOver(principal: AdminPrincipal, reportId: UUID, reason: String, meta: AdminRequestMeta): ReportStateResult {
        val now = clock.instant()
        val cutoff = claimPolicy.staleCutoff(now)
        val rows = reportRepository.takeover(reportId, principal.adminId, now, cutoff, ReportStatus.IN_REVIEW)
        if (rows == 0) {
            val status = reportRepository.findStatusById(reportId) ?: throw ResourceNotFoundException("Report not found")
            if (status != ReportStatus.IN_REVIEW) throw AdminConflictException(CODE_NOT_IN_REVIEW, "Report is not in review")
            throw AdminConflictException(CODE_CLAIM_NOT_STALE, "Report claim is not stale yet")
        }
        val reportedUserId = requireNotNull(reportRepository.findReportedUserId(reportId))
        auditService.record(
            action = AdminAuditAction.REPORT_TAKEN_OVER,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_REPORT,
            targetId = reportId.toString(),
            reason = reason.trim(),
            details = "reportedUserId=$reportedUserId"
        )
        return ReportStateResult(reportId, ReportStatus.IN_REVIEW, principal.adminId, now)
    }

    /** A conditional UPDATE changed nothing: the report is unknown (404) or not in the required state (409 [code]). */
    private fun rejectUnchanged(reportId: UUID, code: String = CODE_NOT_OPEN, message: String = "Report is not open"): Nothing {
        if (reportRepository.findReportedUserId(reportId) == null) throw ResourceNotFoundException("Report not found")
        throw AdminConflictException(code, message)
    }

    companion object {
        const val TARGET_REPORT = "REPORT"
        const val CODE_NOT_OPEN = "REPORT_NOT_OPEN"
        const val CODE_NOT_CLAIMED_BY_YOU = "REPORT_NOT_CLAIMED_BY_YOU"
        const val CODE_NOT_IN_REVIEW = "REPORT_NOT_IN_REVIEW"
        const val CODE_CLAIM_NOT_STALE = "REPORT_CLAIM_NOT_STALE"
    }
}
