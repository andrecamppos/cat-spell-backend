package com.catspell.api.moderation.service

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.profile.model.PhotoReviewStatus
import com.catspell.api.profile.model.PhotoStatus
import com.catspell.api.profile.model.UserPhotoRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Result of an approval: the photo, the user who owns it and whether this call changed anything (false: already approved). */
data class PhotoApprovalOutcome(val photoId: UUID, val ownerUserId: UUID, val applied: Boolean)

/**
 * Moderator approval of a photo in the review queue (ADM-02, PHOTO-02, D-08): an ACTIVE photo whose review status is
 * PENDING_REVIEW becomes APPROVED and keeps who and when on its row. The photo status never changes, so the photo stays visible.
 *
 * The caller owns the audit row. The row lock taken when the photo is loaded serializes concurrent approvals of one photo
 * (the loser sees APPROVED and reports `applied = false`) and an approval against a removal (the same lock the removal takes).
 * Approval is not a sanction: no owner notice, no quarantine, no storage access, and no report is read or changed (D-10), which
 * is why this class has no report dependency.
 */
@Service
class PhotoReviewService(
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val clock: Clock
) {

    /** Who approves and when; one value shared by every photo type. */
    private class Approval(val adminId: UUID, val at: Instant)

    /**
     * Approves the photo [photoId] of type [kind]. A cat photo's owner is the owner of the cat; an id that belongs to the other
     * photo type is simply absent from the chosen table and is a not-found ([ResourceNotFoundException]). A removed photo and
     * any other photo that is not ACTIVE are [AdminConflictException]s. An already approved photo is left as the first approval
     * set it and reports `applied = false`.
     */
    @Transactional
    fun approve(kind: PhotoKind, photoId: UUID, adminId: UUID): PhotoApprovalOutcome {
        val approval = Approval(adminId, clock.instant())
        return when (kind) {
            PhotoKind.USER -> {
                val photo = userPhotoRepository.findByIdForUpdate(photoId) ?: throw ResourceNotFoundException("Photo not found")
                transition(photoId, requireNotNull(photo.user.id), photo.status, photo.reviewStatus) {
                    photo.reviewStatus = PhotoReviewStatus.APPROVED
                    photo.reviewedAt = approval.at
                    photo.reviewedByAdminId = approval.adminId
                    userPhotoRepository.save(photo)
                }
            }
            PhotoKind.CAT -> {
                val photo = catPhotoRepository.findByIdForUpdate(photoId) ?: throw ResourceNotFoundException("Photo not found")
                transition(photoId, requireNotNull(photo.catProfile.user.id), photo.status, photo.reviewStatus) {
                    photo.reviewStatus = PhotoReviewStatus.APPROVED
                    photo.reviewedAt = approval.at
                    photo.reviewedByAdminId = approval.adminId
                    catPhotoRepository.save(photo)
                }
            }
        }
    }

    /** The one place the rules live: REMOVED and non-ACTIVE are conflicts, an APPROVED row is a no-op, otherwise run [mark]. */
    private fun transition(photoId: UUID, ownerUserId: UUID, status: String, reviewStatus: String, mark: () -> Unit): PhotoApprovalOutcome {
        if (status == PhotoStatus.REMOVED) throw AdminConflictException("PHOTO_REMOVED", "Photo is removed")
        if (status != PhotoStatus.ACTIVE) throw AdminConflictException("PHOTO_NOT_ACTIVE", "Photo is not active")
        if (reviewStatus == PhotoReviewStatus.APPROVED) return PhotoApprovalOutcome(photoId, ownerUserId, applied = false)
        mark()
        return PhotoApprovalOutcome(photoId, ownerUserId, applied = true)
    }
}
