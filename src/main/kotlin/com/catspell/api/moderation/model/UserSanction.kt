package com.catspell.api.moderation.model

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One sanction (suspension or ban) applied to a user (D-07). Rows are append-only history: a sanction ends by
 * [endsAt] passing or by being lifted ([liftedAt]), never by deletion. The user, admin and report references are plain
 * UUID columns with no relationship mapping (precedent: AdminAuditLog.actorAdminId), so the Hibernate test schema
 * carries no foreign keys while the Flyway V27 schema does. [startsAt] has no default: the service supplies it from the Clock.
 */
@Entity
@Table(name = "user_sanctions")
class UserSanction(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 12)
    var type: SanctionType,

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 32)
    var reasonCode: SanctionReasonCode,

    @Column(name = "reason_text", length = 1000)
    var reasonText: String? = null,

    @Column(name = "starts_at", nullable = false)
    var startsAt: Instant,

    @Column(name = "ends_at")
    var endsAt: Instant? = null,

    @Column(name = "lifted_at")
    var liftedAt: Instant? = null,

    @Column(name = "lifted_by_admin_id")
    var liftedByAdminId: UUID? = null,

    @Column(name = "created_by_admin_id", nullable = false)
    var createdByAdminId: UUID,

    @Column(name = "report_id")
    var reportId: UUID? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UserSanction) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
