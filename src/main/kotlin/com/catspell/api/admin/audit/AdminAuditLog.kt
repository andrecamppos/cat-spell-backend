package com.catspell.api.admin.audit

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import java.time.Instant
import java.util.UUID

/**
 * One append-only audit row (D-09). Hibernate-immutable and every column `updatable = false`; the database
 * additionally rejects UPDATE/DELETE/TRUNCATE through triggers (D-10). `actorAdminId` is a plain UUID column,
 * not a relationship. `action` and `outcome` hold the enum `.name`. `ip` is VARCHAR and `details` is TEXT on
 * purpose (no inet/jsonb mapping).
 */
@Entity
@Immutable
@Table(name = "admin_audit_log")
class AdminAuditLog(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false)
    var id: Long? = null,

    @Column(name = "occurred_at", nullable = false, updatable = false)
    var occurredAt: Instant,

    @Column(name = "actor_admin_id", updatable = false)
    var actorAdminId: UUID? = null,

    @Column(name = "attempted_email", length = 255, updatable = false)
    var attemptedEmail: String? = null,

    @Column(name = "action", nullable = false, length = 64, updatable = false)
    var action: String,

    @Column(name = "target_type", length = 32, updatable = false)
    var targetType: String? = null,

    @Column(name = "target_id", length = 64, updatable = false)
    var targetId: String? = null,

    @Column(name = "reason", columnDefinition = "TEXT", updatable = false)
    var reason: String? = null,

    @Column(name = "outcome", nullable = false, length = 16, updatable = false)
    var outcome: String,

    @Column(name = "ip", length = 45, updatable = false)
    var ip: String? = null,

    @Column(name = "user_agent", length = 512, updatable = false)
    var userAgent: String? = null,

    @Column(name = "details", columnDefinition = "TEXT", updatable = false)
    var details: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdminAuditLog) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
