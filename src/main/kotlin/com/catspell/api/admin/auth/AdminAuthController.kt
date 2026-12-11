package com.catspell.api.admin.auth

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.session.AdminSessionResponse
import com.catspell.api.admin.session.toResponse
import com.catspell.api.common.exception.AdminAuthException
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Admin authentication endpoints: password step and TOTP step; the password-change, refresh and logout steps arrive in
 * plans 19-11 and 19-14. The generic 401 is thrown here, after the service transaction committed.
 */
@RestController
@RequestMapping("/api/admin/auth")
class AdminAuthController(
    private val authService: AdminAuthService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @SecurityRequirements
    @PostMapping("/login")
    fun login(
        @Valid @RequestBody body: AdminLoginRequest,
        request: HttpServletRequest
    ): ResponseEntity<AdminLoginResponse> {
        val meta = metaResolver.from(request)
        return when (val result = authService.login(requireNotNull(body.email), requireNotNull(body.password), meta)) {
            is LoginResult.Challenge -> ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(
                    AdminLoginResponse(
                        status = result.challenge.status,
                        challengeToken = result.challenge.challengeToken,
                        otpauthUri = result.challenge.otpauthUri,
                        totpSecret = result.challenge.totpSecret
                    )
                )
            LoginResult.Failed -> throw AdminAuthException()
        }
    }

    @SecurityRequirements
    @PostMapping("/totp")
    fun totp(
        @Valid @RequestBody body: AdminTotpRequest,
        request: HttpServletRequest
    ): ResponseEntity<AdminSessionResponse> {
        val meta = metaResolver.from(request)
        return when (val result = authService.verifyTotp(requireNotNull(body.challengeToken), requireNotNull(body.code), meta)) {
            is TotpResult.Success -> ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(result.tokens.toResponse())
            TotpResult.Failed -> throw AdminAuthException()
        }
    }
}
