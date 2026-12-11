package com.catspell.api.moderation.model

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One banned mailbox (D-06), keyed by the SHA-256 hex of the normalized email address. The raw address is never stored.
 * The source columns are plain UUIDs with no relationship mapping or foreign key, so a row survives deleting the user or
 * the sanction it came from.
 */
@Entity
@Table(name = "banned_emails")
class BannedEmail(
    @Id
    @Column(name = "email_hash", nullable = false, length = 64)
    var emailHash: String,

    @Column(name = "source_user_id")
    var sourceUserId: UUID? = null,

    @Column(name = "source_sanction_id")
    var sourceSanctionId: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BannedEmail) return false
        return emailHash == other.emailHash
    }

    override fun hashCode(): Int = emailHash.hashCode()
}
