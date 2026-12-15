package com.catspell.api.admin.report

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.moderation.model.ReportStatus
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Operator report triage (ADM-03, RPT-02). The access boundary is the admin JWT filter chain: a caller without a live
 * admin session is rejected with the generic 401 before the body is read or validated. The acting admin is the
 * authenticated [AdminPrincipal], never anything in the request. The reason is mandatory (D-16) and every call leaves
 * exactly one audit row in the same transaction as the mutation. No response here names a reporter (D-14).
 */
@RestController
@RequestMapping("/api/admin/reports")
class AdminReportController(
    private val reportTriageService: ReportTriageService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @PostMapping("/{id}/claim")
    fun claim(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ReportActionRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ReportStateResponse> =
        respond(reportTriageService.claim(principal, id, body.reason!!.trim(), metaResolver.from(request)))

    @PostMapping("/{id}/release")
    fun release(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ReportActionRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ReportStateResponse> =
        respond(reportTriageService.release(principal, id, body.reason!!.trim(), metaResolver.from(request)))

    @PostMapping("/{id}/takeover")
    fun takeover(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ReportActionRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ReportStateResponse> =
        respond(reportTriageService.takeOver(principal, id, body.reason!!.trim(), metaResolver.from(request)))

    @PostMapping("/{id}/resolve")
    fun resolve(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ResolveReportRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ResolveReportResponse> =
        respond(
            reportTriageService.resolve(
                principal, id, body.outcome!!, body.outcomeRefId, body.reason!!.trim(), metaResolver.from(request)
            )
        )

    @PostMapping("/{id}/dismiss")
    fun dismiss(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ReportActionRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ResolveReportResponse> =
        respond(reportTriageService.dismiss(principal, id, body.reason!!.trim(), metaResolver.from(request)))

    @PostMapping("/bulk-resolve")
    fun bulkResolve(
        @Valid @RequestBody body: BulkResolveReportsRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<BulkResolveReportsResponse> {
        val outcome = body.outcome!!
        val ids = reportTriageService.bulkResolve(
            principal, body.reportIds!!, outcome, body.outcomeRefId, body.reason!!.trim(), metaResolver.from(request)
        )
        return ResponseEntity.ok(BulkResolveReportsResponse(ids.size, ids, outcome.name))
    }

    private fun respond(result: ReportResolveResult): ResponseEntity<ResolveReportResponse> =
        ResponseEntity.ok(
            ResolveReportResponse(result.reportId, ReportStatus.RESOLVED.name, result.outcome.name, result.outcomeRefId, result.resolvedAt)
        )

    private fun respond(result: ReportStateResult): ResponseEntity<ReportStateResponse> =
        ResponseEntity.ok(ReportStateResponse(result.reportId, result.status.name, result.claimedByAdminId, result.claimedAt))
}
