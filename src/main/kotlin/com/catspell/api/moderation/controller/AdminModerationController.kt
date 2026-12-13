package com.catspell.api.moderation.controller

import com.catspell.api.admin.action.AdminModerationActions
import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.moderation.model.SuspendUserRequest
import com.catspell.api.moderation.model.SuspendUserResponse
import com.catspell.api.moderation.model.WarnUserRequest
import com.catspell.api.moderation.model.WarnUserResponse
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
 * Operator moderation actions (D-01). The access boundary is the admin JWT filter chain: a caller without a live admin
 * session is rejected with the generic 401 before the body is read or validated. The acting admin is the authenticated
 * [AdminPrincipal], never anything in the request. The reason is mandatory (D-05) and every call leaves exactly one audit
 * row in the same transaction as the mutation.
 */
@RestController
@RequestMapping("/api/admin")
class AdminModerationController(
    private val adminModerationActions: AdminModerationActions,
    private val metaResolver: AdminRequestMetaResolver
) {

    @PostMapping("/users/{id}/warn")
    fun warn(
        @PathVariable id: UUID,
        @Valid @RequestBody body: WarnUserRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<WarnUserResponse> {
        val result = adminModerationActions.warn(
            principal = principal,
            userId = id,
            reasonCode = body.reasonCode!!,
            reason = body.reason!!.trim(),
            meta = metaResolver.from(request)
        )
        return ResponseEntity.ok(WarnUserResponse(result.warningId))
    }

    @PostMapping("/users/{id}/suspend")
    fun suspend(
        @PathVariable id: UUID,
        @Valid @RequestBody body: SuspendUserRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<SuspendUserResponse> {
        val result = adminModerationActions.suspend(
            principal = principal,
            userId = id,
            reasonCode = body.reasonCode!!,
            reason = body.reason!!.trim(),
            durationDays = body.durationDays!!,
            meta = metaResolver.from(request)
        )
        return ResponseEntity.ok(SuspendUserResponse(result.sanctionId, result.endsAt))
    }
}
