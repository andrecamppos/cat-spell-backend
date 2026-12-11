package com.catspell.api.admin.session

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * Everything issued when a second step completes. [refreshToken] is the raw value, returned to the client exactly once;
 * only its SHA-256 hash is stored.
 */
data class AdminSessionTokens(
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
    val sessionExpiresAt: Instant,
    val sessionId: UUID
)

/** Body of a successful second step and, in plan 19-14, of a refresh. */
data class AdminSessionResponse(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val sessionExpiresAt: Instant
)

fun AdminSessionTokens.toResponse(): AdminSessionResponse = AdminSessionResponse(
    accessToken = accessToken,
    accessTokenExpiresAt = accessTokenExpiresAt,
    refreshToken = refreshToken,
    sessionExpiresAt = sessionExpiresAt
)

/**
 * Body of `POST /api/admin/auth/refresh` (D-14). Nullable so a missing field is a validation 400, not a
 * deserialization failure. The 256-character bound is far above a real token (43 characters) and keeps a hash input
 * small.
 */
data class AdminRefreshRequest(
    @field:NotBlank
    @field:Size(max = 256)
    val refreshToken: String? = null
)
