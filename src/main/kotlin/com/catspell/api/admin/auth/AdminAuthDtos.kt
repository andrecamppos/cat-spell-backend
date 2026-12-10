package com.catspell.api.admin.auth

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/** What the caller must do next after a correct password (D-13). A password alone never yields a session. */
enum class AdminLoginStatus {
    PASSWORD_CHANGE_REQUIRED,
    TOTP_ENROLLMENT_REQUIRED,
    TOTP_REQUIRED
}

/** Fields are nullable so a missing field becomes a validation 400 rather than a deserialization failure. */
data class AdminLoginRequest(
    @field:NotBlank
    @field:Size(max = 255)
    val email: String? = null,

    @field:NotBlank
    @field:Size(max = 1024)
    val password: String? = null
)

/** Second step: the challenge from login plus the authenticator code. Nullable so a missing field is a validation 400. */
data class AdminTotpRequest(
    @field:NotBlank
    @field:Size(max = 4096)
    val challengeToken: String? = null,

    @field:NotBlank
    @field:Pattern(regexp = "[0-9]{6}", message = "code must be 6 digits")
    val code: String? = null
)

/** [otpauthUri] and [totpSecret] are present only for [AdminLoginStatus.TOTP_ENROLLMENT_REQUIRED], shown once. */
data class AdminLoginResponse(
    val status: AdminLoginStatus,
    val challengeToken: String,
    val otpauthUri: String? = null,
    val totpSecret: String? = null
)

/** Internal challenge produced by [AdminChallengeIssuer]; reused by the forced password change. */
data class AdminChallenge(
    val status: AdminLoginStatus,
    val challengeToken: String,
    val otpauthUri: String? = null,
    val totpSecret: String? = null
)
