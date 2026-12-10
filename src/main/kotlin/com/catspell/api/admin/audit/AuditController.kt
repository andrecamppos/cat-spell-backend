package com.catspell.api.admin.audit

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Operator-only audit list (ADM-13, D-11). The access boundary is the admin JWT filter chain: a caller without
 * a live admin session gets the generic 401 before any parameter is converted. Read-only: only GET is mapped.
 * Any live admin may read; there is no separate audit-reader role.
 */
@RestController
@RequestMapping("/api/admin/audit")
class AuditController(
    private val auditQueryService: AuditQueryService
) {

    @GetMapping
    fun list(
        @RequestParam(required = false) actor: UUID?,
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) targetType: String?,
        @RequestParam(required = false) targetId: String?,
        @RequestParam(required = false) outcome: String?,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) to: String?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) cursor: String?
    ): ResponseEntity<AuditPage> {
        val filter = AuditFilter(
            actor = actor,
            action = action,
            targetType = targetType,
            targetId = targetId,
            outcome = outcome,
            from = from?.let { parseInstant(it, "from") },
            to = to?.let { parseInstant(it, "to") }
        )
        return ResponseEntity.ok(auditQueryService.list(filter, limit, cursor))
    }

    /** ISO-8601 instant only. An empty or malformed value is a 400, never silently ignored. */
    private fun parseInstant(raw: String, name: String): Instant =
        try {
            Instant.parse(raw)
        } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("Invalid '$name': expected an ISO-8601 instant")
        }
}
