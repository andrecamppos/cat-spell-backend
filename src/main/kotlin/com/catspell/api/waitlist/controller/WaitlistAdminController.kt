package com.catspell.api.waitlist.controller

import com.catspell.api.admin.action.AdminOperatorActions
import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.waitlist.model.ConvertWaitlistRequest
import com.catspell.api.waitlist.model.ConvertWaitlistResponse
import com.catspell.api.waitlist.model.WaitlistEntryResponse
import com.catspell.api.waitlist.service.WaitlistService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Operator-only waitlist view and conversion (WAIT-04, ADM-11). The access boundary is the admin JWT filter chain: a
 * caller without a live admin session gets the generic 401 before any parameter is converted or validated and before
 * any entry is read. Listing is read-only and not audited; conversion is audited atomically (D-09).
 */
@RestController
@RequestMapping("/api/admin/waitlist")
class WaitlistAdminController(
    private val waitlistService: WaitlistService,
    private val adminOperatorActions: AdminOperatorActions,
    private val metaResolver: AdminRequestMetaResolver
) {

    @GetMapping
    fun list(
        @RequestParam(defaultValue = "confirmed") status: String,
        @RequestParam(defaultValue = "100") limit: Int
    ): ResponseEntity<List<WaitlistEntryResponse>> =
        ResponseEntity.ok(waitlistService.listByStatus(status, limit))

    /**
     * Convert one CONFIRMED entry into an emailed, organic invite (D-09/D-10) and return the raw code once. The admin
     * chain authenticates before any lookup, so unauthenticated callers get the same 401 for existing and random ids
     * and cannot probe which entries exist. The mandatory reason (D-08) and the acting admin are recorded in one audit
     * row in the same transaction as the conversion, so a failed delivery or a lost race leaves no audit row.
     */
    @PostMapping("/{id}/invite")
    fun convert(
        @PathVariable id: UUID,
        @Valid @RequestBody body: ConvertWaitlistRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ConvertWaitlistResponse> {
        val code = adminOperatorActions.convertWaitlistEntry(
            principal = principal,
            entryId = id,
            reason = body.reason!!.trim(),
            meta = metaResolver.from(request)
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(ConvertWaitlistResponse(id, code))
    }
}
