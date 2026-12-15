package com.catspell.api.admin.report

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Operator report queue (ADM-03, D-07, D-08). The access boundary is the admin JWT filter chain: a caller without a live
 * admin session is rejected with the generic 401 before any parameter is read. Read-only, and reads are not audited (D-16
 * covers mutations). No response names a reporter (D-14); a group carries only the distinct-reporter count.
 */
@RestController
@RequestMapping("/api/admin/reports")
class AdminReportQueueController(
    private val queryService: ReportQueueQueryService
) {

    @GetMapping("/groups")
    fun listGroups(
        @RequestParam(required = false) status: String?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) cursor: String?
    ): ResponseEntity<ReportGroupPage> = ResponseEntity.ok(queryService.listGroups(status, limit, cursor))

    @GetMapping("/groups/{reportedUserId}")
    fun listUserReports(
        @PathVariable reportedUserId: UUID,
        @RequestParam(required = false) status: String?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) cursor: String?
    ): ResponseEntity<ReportDetailPage> = ResponseEntity.ok(queryService.listUserReports(reportedUserId, status, limit, cursor))
}
