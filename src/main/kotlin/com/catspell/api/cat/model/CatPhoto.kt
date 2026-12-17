package com.catspell.api.cat.model

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.profile.model.PhotoReviewStatus
import jakarta.persistence.*
import org.hibernate.annotations.ColumnDefault
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "cat_photos")
class CatPhoto(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cat_profile_id", nullable = false)
    var catProfile: CatProfile,

    @Column(name = "s3_key", nullable = false, length = 500)
    var s3Key: String,

    @Column(name = "thumbnail_s3_key", length = 500)
    var thumbnailS3Key: String? = null,

    @Column(name = "medium_s3_key", length = 500)
    var mediumS3Key: String? = null,

    @Column(name = "display_order", nullable = false)
    var displayOrder: Int,

    @Column(name = "content_type", nullable = false, length = 50)
    var contentType: String,

    @Column(name = "file_size_bytes", nullable = false)
    var fileSizeBytes: Long = 0,

    @Column(nullable = false, length = 20)
    var status: String = "PENDING",

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),

    @Column(name = "removed_at")
    var removedAt: Instant? = null,

    @Column(name = "removed_by_admin_id")
    var removedByAdminId: UUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "removal_reason_code", length = 32)
    var removalReasonCode: SanctionReasonCode? = null,

    @Column(name = "removal_reason", length = 1000)
    var removalReason: String? = null,

    @Column(name = "quarantine_state", length = 10)
    var quarantineState: String? = null,

    // The create-drop test schema has no database defaults, so the default is declared here too (V31 backfills via DEFAULT).
    @ColumnDefault("'APPROVED'")
    @Column(name = "review_status", nullable = false, length = 16)
    var reviewStatus: String = PhotoReviewStatus.APPROVED,

    @Column(name = "reviewed_at")
    var reviewedAt: Instant? = null,

    @Column(name = "reviewed_by_admin_id")
    var reviewedByAdminId: UUID? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CatPhoto) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
