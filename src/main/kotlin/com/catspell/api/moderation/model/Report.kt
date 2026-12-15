package com.catspell.api.moderation.model

import com.catspell.api.auth.model.User
import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

/**
 * A user report and its triage state. [reporter] is nullable (D-15): a deleted reporter account leaves the report in
 * place. Admin references are plain UUID columns with no relationship mapping, as in `UserWarning`.
 */
@Entity
@Table(name = "reports")
class Report(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reporter_id")
    var reporter: User?,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reported_id", nullable = false)
    var reported: User,

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 32)
    var category: ReportCategory,

    @Column(name = "details", nullable = false, length = 1000)
    var details: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12)
    var status: ReportStatus = ReportStatus.OPEN,

    @Column(name = "claimed_by_admin_id")
    var claimedByAdminId: UUID? = null,

    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    @Column(name = "resolved_by_admin_id")
    var resolvedByAdminId: UUID? = null,

    @Column(name = "resolved_at")
    var resolvedAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 20)
    var outcome: ReportOutcome? = null,

    @Column(name = "outcome_ref_id")
    var outcomeRefId: UUID? = null,

    @Column(name = "resolution_reason", length = 1000)
    var resolutionReason: String? = null,

    /** `USER` or `CAT` ([PhotoKind.name]) for a photo report, otherwise null. */
    @Column(name = "photo_type", length = 4)
    var photoType: String? = null,

    @Column(name = "photo_id")
    var photoId: UUID? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Report) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
