package com.catspell.api.admin.session

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Mapping of `admin_refresh_tokens` (V26). Only the SHA-256 hash of a refresh token is stored. Declaration only in
 * plan 19-09: tokens are issued by plan 19-10 and rotated by plan 19-14. `sessionId` is a plain UUID column, matching
 * `AdminSession.adminId`.
 */
@Entity
@Table(name = "admin_refresh_tokens")
class AdminRefreshToken(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @Column(name = "session_id", nullable = false, updatable = false)
    var sessionId: UUID,

    @Column(name = "token_hash", nullable = false, unique = true, length = 64, updatable = false)
    var tokenHash: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,

    @Column(name = "used_at")
    var usedAt: Instant? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdminRefreshToken) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
