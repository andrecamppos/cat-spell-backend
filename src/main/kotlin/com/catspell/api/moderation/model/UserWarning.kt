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
 * One admin warning given to a user (D-06). Rows are append-only history and never change access (D-07). The user, admin
 * and report references are plain UUID columns with no relationship mapping (precedent: [UserSanction]), so the Hibernate
 * test schema carries no foreign keys while the Flyway V29 schema does. [createdAt] has no default: the service supplies it
 * from the Clock.
 */
@Entity
@Table(name = "user_warnings")
class UserWarning(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Column(name = "admin_id", nullable = false)
    var adminId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 32)
    var reasonCode: SanctionReasonCode,

    @Column(name = "reason_text", nullable = false, length = 1000)
    var reasonText: String,

    @Column(name = "report_id")
    var reportId: UUID? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UserWarning) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
