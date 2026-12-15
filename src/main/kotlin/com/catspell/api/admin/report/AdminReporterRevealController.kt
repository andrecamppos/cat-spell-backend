package com.catspell.api.admin.report

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The per-report reporter reveal (RPT-03, D-13). One route, one report: there is no bulk, per-group or per-user variant. The
 * access boundary is the admin JWT filter chain; the reason is mandatory and every call writes one audit row. The response
 * is `Cache-Control: no-store` so a browser or proxy never keeps a revealed identity. This is a separate controller so the
 * queue and triage controllers stay free of any reporter datum (D-14).
 */
@RestController
@RequestMapping("/api/admin/reports")
class AdminReporterRevealController(
    private val revealService: ReporterRevealService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @PostMapping("/{id}/reveal-reporter")
    fun reveal(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ReportActionRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<RevealReporterResponse> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(revealService.reveal(principal, id, body.reason!!.trim(), metaResolver.from(request)))
}
