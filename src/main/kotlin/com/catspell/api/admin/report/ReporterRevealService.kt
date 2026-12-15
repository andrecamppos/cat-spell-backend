package com.catspell.api.admin.report

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.ReportRepository
import com.catspell.api.profile.model.UserProfileRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * The audited reporter reveal (RPT-03, D-13, D-15). This is the ONLY reader of a report's reporter relation in the admin
 * package: every other admin type is reporter-free (D-14). Each call is one transaction that reads the reporter first and
 * writes exactly one audit row second, so a reveal can never be answered without its audit row and a refused call (unknown
 * report) writes nothing. Nothing is cached: a repeated call is repeated honestly and audited again.
 *
 * The audit row records who revealed, why and for which report, plus only a deleted flag. It never holds the reporter's id,
 * email or display name (D-14).
 */
@Service
class ReporterRevealService(
    private val reportRepository: ReportRepository,
    private val userRepository: UserRepository,
    private val userProfileRepository: UserProfileRepository,
    private val auditService: AdminAuditService
) {

    @Transactional
    fun reveal(principal: AdminPrincipal, reportId: UUID, reason: String, meta: AdminRequestMeta): RevealReporterResponse {
        val report = reportRepository.findById(reportId).orElseThrow { ResourceNotFoundException("Report not found") }
        // The reporter column is nullable since V30: a deleted account leaves a report with no reporter (D-15).
        val reporterUserId = report.reporter?.id
        val reporter = reporterUserId
            ?.let { userRepository.findById(it).orElse(null) }
            ?.let { user ->
                RevealedReporter(
                    userId = requireNotNull(user.id),
                    email = user.email,
                    displayName = userProfileRepository.findByUserId(requireNotNull(user.id))?.displayName
                )
            }
        auditService.record(
            action = AdminAuditAction.REPORTER_REVEALED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_REPORT,
            targetId = reportId.toString(),
            reason = reason.trim(),
            details = "reporterDeleted=${reporter == null}"
        )
        return RevealReporterResponse(reportId, reporter)
    }

    private companion object {
        const val TARGET_REPORT = "REPORT"
    }
}
