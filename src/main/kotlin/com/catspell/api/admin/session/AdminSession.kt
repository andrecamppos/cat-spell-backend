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
 * One admin login session. `adminId` is a plain UUID column (not a relationship), matching the other
 * entities in this codebase. A session is live while `revokedAt` is null and `expiresAt` is in the future.
 */
@Entity
@Table(name = "admin_sessions")
class AdminSession(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @Column(name = "admin_id", nullable = false, updatable = false)
    var adminId: UUID,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant,

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant,

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null,

    @Column(name = "revoked_reason", length = 32)
    var revokedReason: String? = null,

    @Column(name = "ip", length = 45)
    var ip: String? = null,

    @Column(name = "user_agent", length = 512)
    var userAgent: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdminSession) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
