package com.catspell.api.admin.auth

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * Password change (D-07). A non-blank [challengeToken] selects the forced mode (the temporary-password exchange); with
 * no challenge the caller must present a valid access token (self-service). All fields are nullable so a missing field
 * becomes a validation 400 rather than a deserialization failure. The response of the forced mode is the existing
 * [AdminLoginResponse]; the self-service mode answers 204.
 */
data class AdminChangePasswordRequest(
    @field:Size(max = 4096)
    val challengeToken: String? = null,

    @field:NotBlank
    @field:Size(max = 1024)
    val currentPassword: String? = null,

    @field:NotBlank
    @field:Size(max = 1024)
    val newPassword: String? = null
)
