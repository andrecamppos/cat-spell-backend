package com.catspell.api.admin.security

import java.util.UUID

/** The authenticated operator for one request: resolved from a live session, never from token claims alone. */
data class AdminPrincipal(val adminId: UUID, val email: String, val sessionId: UUID)
