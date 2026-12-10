package com.catspell.api.invite.controller

import com.catspell.api.admin.action.AdminOperatorActions
import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.invite.model.IssueInviteRequest
import com.catspell.api.invite.model.IssueInviteResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Operator-only invite issuance (INV-02, ADM-11). The access boundary is the admin JWT filter chain: a caller without
 * a live admin session is rejected with the generic 401 before the body is read or validated. The acting admin is
 * the authenticated [AdminPrincipal], never anything in the request. The `reason` is mandatory (D-08) and the call
 * leaves exactly one audit row in the same transaction as the issuance (D-09).
 */
@RestController
@RequestMapping("/api/admin/invites")
class InviteAdminController(
    private val adminOperatorActions: AdminOperatorActions,
    private val metaResolver: AdminRequestMetaResolver
) {

    @PostMapping
    fun issue(
        @Valid @RequestBody body: IssueInviteRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<IssueInviteResponse> {
        val code = adminOperatorActions.issueInvite(
            principal = principal,
            referrerUserId = body.referrerUserId,
            reason = body.reason!!.trim(),
            meta = metaResolver.from(request)
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(IssueInviteResponse(code))
    }
}
