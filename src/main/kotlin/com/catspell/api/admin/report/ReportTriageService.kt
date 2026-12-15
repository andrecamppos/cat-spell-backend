package com.catspell.api.admin.report

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.ReportOutcome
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

/** Result of a resolve or dismiss: the report, the stored outcome and reference, and the injected-clock resolution time. */
data class ReportResolveResult(
    val reportId: UUID,
    val outcome: ReportOutcome,
    val outcomeRefId: UUID?,
    val resolvedAt: Instant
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
 *
 * Resolve is record-only: it stores an outcome and never invokes the warning, sanction or photo services (D-01).
 */
@Service
class ReportTriageService(
    private val reportRepository: ReportRepository,
    private val auditService: AdminAuditService,
    private val clock: Clock,
    private val claimPolicy: ReportClaimPolicy,
    private val refValidator: ReportOutcomeRefValidator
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

    /**
     * Closes one report with a recorded [outcome] (D-01, D-04). The report must be IN_REVIEW and claimed by [principal]; it
     * ends RESOLVED with the outcome, the optional reference, the trimmed reason, the caller as resolver and the injected
     * clock time, and its claim columns stay as claim history. Writes one `REPORT_RESOLVED` audit row (`REPORT_DISMISSED`
     * for the DISMISSED outcome). An unknown report is 404; one that is OPEN, RESOLVED or claimed by another admin is a 409
     * `REPORT_NOT_RESOLVABLE`. Nothing is written on a refusal.
     */
    @Transactional
    fun resolve(
        principal: AdminPrincipal,
        reportId: UUID,
        outcome: ReportOutcome,
        outcomeRefId: UUID?,
        reason: String,
        meta: AdminRequestMeta
    ): ReportResolveResult {
        val resolvedAt = resolveAll(principal, listOf(reportId), outcome, outcomeRefId, reason, meta, bulk = false)
        return ReportResolveResult(reportId, outcome, outcomeRefId, resolvedAt)
    }

    /**
     * Dismisses one report (D-02): resolve with the DISMISSED outcome and no reference. Dismiss is an outcome, never a
     * fourth status, so the report ends RESOLVED and the audit row is `REPORT_DISMISSED`. The same claim rules and the same
     * 404 and 409 answers as [resolve] apply.
     */
    @Transactional
    fun dismiss(principal: AdminPrincipal, reportId: UUID, reason: String, meta: AdminRequestMeta): ReportResolveResult =
        resolve(principal, reportId, ReportOutcome.DISMISSED, null, reason, meta)

    /**
     * Closes up to [MAX_BULK_RESOLVE] reports with one [outcome] and one reason, all or nothing (D-03). A null element, a
     * duplicate id or a list outside 1 to 100 ids is a 400 before any lock is taken. Every row is then locked in ascending
     * id order and validated before the first write, so one unknown, not-in-review or foreign-claimed id fails the whole
     * call with a 409 `REPORT_NOT_RESOLVABLE` and resolves nothing. One audit row per report. Returns the sorted ids.
     */
    @Transactional
    fun bulkResolve(
        principal: AdminPrincipal,
        reportIds: List<UUID?>,
        outcome: ReportOutcome,
        outcomeRefId: UUID?,
        reason: String,
        meta: AdminRequestMeta
    ): List<UUID> {
        if (reportIds.any { it == null }) throw IllegalArgumentException("reportIds must not contain null")
        val ids = reportIds.filterNotNull()
        if (ids.size != ids.toSet().size) throw IllegalArgumentException("reportIds must be distinct")
        if (ids.isEmpty() || ids.size > MAX_BULK_RESOLVE) throw IllegalArgumentException("reportIds must contain 1 to $MAX_BULK_RESOLVE ids")
        resolveAll(principal, ids, outcome, outcomeRefId, reason, meta, bulk = true)
        return ids.sorted()
    }

    /**
     * The single locked path shared by single and bulk resolve (D-03, D-04). Every check happens before the first mutation:
     * the reference rule, then the rows are locked in ascending id order (never in caller order, so overlapping calls cannot
     * deadlock), then every row must be IN_REVIEW and claimed by the caller, then the reference must match every row. A
     * failure anywhere therefore changes nothing. Unknown ids and unresolvable ids are the same 409 in bulk; a single
     * unknown id is a 404. The message lists at most [MAX_LISTED_IDS] of the caller's own ids and nothing else.
     */
    private fun resolveAll(
        principal: AdminPrincipal,
        ids: List<UUID>,
        outcome: ReportOutcome,
        outcomeRefId: UUID?,
        reason: String,
        meta: AdminRequestMeta,
        bulk: Boolean
    ): Instant {
        refValidator.requireRefAllowed(outcome, outcomeRefId)
        val sorted = ids.distinct().sorted()
        val rows = reportRepository.findAllByIdForUpdate(sorted).associateBy { requireNotNull(it.id) }
        if (!bulk && rows.isEmpty()) throw ResourceNotFoundException("Report not found")
        val unresolvable = sorted.filter { id ->
            val row = rows[id]
            row == null || row.status != ReportStatus.IN_REVIEW || row.claimedByAdminId != principal.adminId
        }
        if (unresolvable.isNotEmpty()) {
            val message = if (bulk) {
                "Reports are not resolvable: " + unresolvable.take(MAX_LISTED_IDS).joinToString(", ")
            } else {
                "Report is not resolvable"
            }
            throw AdminConflictException(CODE_NOT_RESOLVABLE, message)
        }
        if (outcomeRefId != null) rows.values.forEach { refValidator.requireMatches(it, outcome, outcomeRefId) }

        val now = clock.instant()
        val text = reason.trim()
        val action = if (outcome == ReportOutcome.DISMISSED) AdminAuditAction.REPORT_DISMISSED else AdminAuditAction.REPORT_RESOLVED
        sorted.forEach { id ->
            val row = rows.getValue(id)
            row.status = ReportStatus.RESOLVED
            row.outcome = outcome
            row.outcomeRefId = outcomeRefId
            row.resolutionReason = text
            row.resolvedByAdminId = principal.adminId
            row.resolvedAt = now
            auditService.record(
                action = action,
                outcome = AdminAuditOutcome.SUCCESS,
                actorAdminId = principal.adminId,
                meta = meta,
                targetType = TARGET_REPORT,
                targetId = id.toString(),
                reason = text,
                details = "reportedUserId=${row.reported.id}; outcome=${outcome.name}; outcomeRefId=${outcomeRefId ?: "none"}; bulk=$bulk"
            )
        }
        return now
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
        const val CODE_NOT_RESOLVABLE = "REPORT_NOT_RESOLVABLE"
        const val MAX_BULK_RESOLVE = 100
        private const val MAX_LISTED_IDS = 20
    }
}
