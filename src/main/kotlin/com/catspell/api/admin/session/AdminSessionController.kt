package com.catspell.api.admin.session

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminAuthException
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Session lifecycle endpoints (ADM-09, D-14): refresh with rotation and logout. `/refresh` is public on the admin
 * chain because the refresh token in the body is the credential; `/logout` requires a live access token. The generic 401 is thrown here, after the service transaction
 * committed its evidence.
 */
@RestController
@RequestMapping("/api/admin/auth")
class AdminSessionController(
    private val sessionService: AdminSessionService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @SecurityRequirements
    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody body: AdminRefreshRequest,
        request: HttpServletRequest
    ): ResponseEntity<AdminSessionResponse> {
        val meta = metaResolver.from(request)
        return when (val result = sessionService.refresh(requireNotNull(body.refreshToken), meta)) {
            is RefreshResult.Success -> ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(result.tokens.toResponse())
            RefreshResult.Failed -> throw AdminAuthException()
        }
    }

    @PostMapping("/logout")
    fun logout(
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<Void> {
        sessionService.logout(principal, metaResolver.from(request))
        return ResponseEntity.noContent().build()
    }
}
