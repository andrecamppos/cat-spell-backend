package com.catspell.api.moderation.model

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/** Composite identity of [BannedEmail]: one row per (mailbox hash, owning sanction). */
class BannedEmailId(
    var emailHash: String = "",
    var sourceSanctionId: UUID = UUID(0L, 0L)
) : Serializable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BannedEmailId) return false
        return emailHash == other.emailHash && sourceSanctionId == other.sourceSanctionId
    }

    override fun hashCode(): Int = 31 * emailHash.hashCode() + sourceSanctionId.hashCode()
}

/**
 * One banned mailbox owned by one sanction (D-06): one row per (mailbox, owning sanction), keyed by the SHA-256 hex of the
 * normalized email address plus the sanction id. The raw address is never stored. The source columns are plain UUIDs with no
 * relationship mapping or foreign key, so a row survives deleting the user or the sanction it came from.
 */
@Entity
@Table(name = "banned_emails")
@IdClass(BannedEmailId::class)
class BannedEmail(
    @Id
    @Column(name = "email_hash", nullable = false, length = 64)
    var emailHash: String,

    @Id
    @Column(name = "source_sanction_id", nullable = false)
    var sourceSanctionId: UUID,

    @Column(name = "source_user_id")
    var sourceUserId: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BannedEmail) return false
        return emailHash == other.emailHash && sourceSanctionId == other.sourceSanctionId
    }

    override fun hashCode(): Int = 31 * emailHash.hashCode() + sourceSanctionId.hashCode()
}
