package com.catspell.api.admin.auth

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
 * `POST /api/admin/auth/change-password` (D-07). The path is permitted on the admin chain because the forced mode
 * authenticates from the challenge in the body; a valid access token still populates the principal for the
 * self-service mode. The principal is nullable so an anonymous request reaches the service and is answered with the
 * generic 401, never a 500. The 401 is thrown here, after the service transaction committed its evidence.
 */
@RestController
@RequestMapping("/api/admin/auth")
class AdminPasswordController(
    private val passwordFlowService: AdminPasswordFlowService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @SecurityRequirements
    @PostMapping("/change-password")
    fun changePassword(
        @Valid @RequestBody body: AdminChangePasswordRequest,
        @AuthenticationPrincipal principal: AdminPrincipal?,
        request: HttpServletRequest
    ): ResponseEntity<AdminLoginResponse> {
        val meta = metaResolver.from(request)
        val result = passwordFlowService.change(
            body.challengeToken,
            principal,
            requireNotNull(body.currentPassword),
            requireNotNull(body.newPassword),
            meta
        )
        return when (result) {
            is PasswordChangeResult.NextChallenge -> ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(
                    AdminLoginResponse(
                        status = result.challenge.status,
                        challengeToken = result.challenge.challengeToken,
                        otpauthUri = result.challenge.otpauthUri,
                        totpSecret = result.challenge.totpSecret
                    )
                )
            PasswordChangeResult.Done -> ResponseEntity.noContent().build()
            PasswordChangeResult.Failed -> throw AdminAuthException()
        }
    }
}
