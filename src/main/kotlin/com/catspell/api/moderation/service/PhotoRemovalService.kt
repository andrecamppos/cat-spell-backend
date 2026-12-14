package com.catspell.api.moderation.service

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.profile.model.PhotoStatus
import com.catspell.api.profile.model.QuarantineState
import com.catspell.api.profile.model.UserPhotoRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Result of a removal: the photo, the user who owns it (the one to notify) and whether this call removed it. */
data class PhotoRemovalOutcome(val photoId: UUID, val ownerUserId: UUID, val applied: Boolean)

/**
 * Moderator soft removal of a photo (ADM-04, D-13): an ACTIVE photo becomes REMOVED and keeps who, when and why on its row,
 * and is queued for quarantine (`quarantine_state = PENDING`). Nothing is deleted and no other photo row is touched, so the
 * remaining photos keep their stored display positions (D-16).
 *
 * The caller owns the audit row and the notice. The row lock taken by `findByIdForUpdate` serializes concurrent removals of
 * one photo: the loser sees REMOVED and reports `applied = false`. Moving the stored objects happens after commit elsewhere
 * (D-15); this class has no storage dependency on purpose.
 */
@Service
class PhotoRemovalService(
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val clock: Clock
) {

    /** Who removes, why, and when; one value shared by every photo type. */
    private class Removal(
        val adminId: UUID,
        val reasonCode: SanctionReasonCode,
        val reason: String,
        val at: Instant
    )

    /**
     * Removes the photo [photoId] of type [kind]. A cat photo's owner is the owner of the cat; an id that belongs to the other
     * photo type is simply absent from the chosen table and is a not-found. Unknown id: [ResourceNotFoundException]. Already REMOVED: no change and
     * `applied = false` (A2). Any other non-ACTIVE status (a PENDING upload): [AdminConflictException] `PHOTO_NOT_ACTIVE` (A4).
     */
    @Transactional
    fun remove(kind: PhotoKind, photoId: UUID, adminId: UUID, reasonCode: SanctionReasonCode, reason: String): PhotoRemovalOutcome {
        val removal = Removal(adminId, reasonCode, reason, clock.instant())
        return when (kind) {
            PhotoKind.USER -> {
                val photo = userPhotoRepository.findByIdForUpdate(photoId) ?: throw ResourceNotFoundException("Photo not found")
                transition(photoId, requireNotNull(photo.user.id), photo.status) {
                    photo.status = PhotoStatus.REMOVED
                    photo.removedAt = removal.at
                    photo.removedByAdminId = removal.adminId
                    photo.removalReasonCode = removal.reasonCode
                    photo.removalReason = removal.reason
                    photo.quarantineState = QuarantineState.PENDING
                    userPhotoRepository.save(photo)
                }
            }
            PhotoKind.CAT -> {
                val photo = catPhotoRepository.findByIdForUpdate(photoId) ?: throw ResourceNotFoundException("Photo not found")
                transition(photoId, requireNotNull(photo.catProfile.user.id), photo.status) {
                    photo.status = PhotoStatus.REMOVED
                    photo.removedAt = removal.at
                    photo.removedByAdminId = removal.adminId
                    photo.removalReasonCode = removal.reasonCode
                    photo.removalReason = removal.reason
                    photo.quarantineState = QuarantineState.PENDING
                    catPhotoRepository.save(photo)
                }
            }
        }
    }

    /** The one place the rules live: REMOVED is a no-op, anything but ACTIVE is a conflict, ACTIVE runs [mark]. */
    private fun transition(photoId: UUID, ownerUserId: UUID, status: String, mark: () -> Unit): PhotoRemovalOutcome {
        if (status == PhotoStatus.REMOVED) return PhotoRemovalOutcome(photoId, ownerUserId, applied = false)
        if (status != PhotoStatus.ACTIVE) throw AdminConflictException("PHOTO_NOT_ACTIVE", "Photo is not active")
        mark()
        return PhotoRemovalOutcome(photoId, ownerUserId, applied = true)
    }
}
