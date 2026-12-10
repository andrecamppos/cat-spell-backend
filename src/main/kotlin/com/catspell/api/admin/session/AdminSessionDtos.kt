package com.catspell.api.admin.session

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
