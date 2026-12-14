package com.catspell.api.cat.service

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.*
import com.catspell.api.common.exception.CatLimitExceededException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.service.PhotoQuarantineService
import com.catspell.api.profile.model.PhotoStatus
import com.catspell.api.profile.model.QuarantineState
import com.catspell.api.profile.service.StorageService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class CatProfileService(
    private val catProfileRepository: CatProfileRepository,
    private val userRepository: UserRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val storageService: StorageService,
    private val photoQuarantineService: PhotoQuarantineService
) {

    private val log = LoggerFactory.getLogger(CatProfileService::class.java)

    companion object {
        const val MAX_CATS_PER_USER = 5
    }

    @Transactional
    fun createCatProfile(userId: UUID, request: CreateCatProfileRequest): CatProfileResponse {
        if (catProfileRepository.countByUserId(userId) >= MAX_CATS_PER_USER) {
            throw CatLimitExceededException()
        }

        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val catProfile = CatProfile(
            user = user,
            name = request.name,
            age = request.age,
            ageUnit = request.ageUnit,
            breed = request.breed,
            bio = request.bio
        )

        val saved = catProfileRepository.save(catProfile)
        return toResponse(saved)
    }

    fun listCatProfiles(userId: UUID): List<CatProfileResponse> {
        return catProfileRepository.findByUserId(userId).map { toResponse(it) }
    }

    fun getCatProfile(userId: UUID, catId: UUID): CatProfileResponse {
        val catProfile = catProfileRepository.findByIdAndUserId(catId, userId)
            ?: throw ResourceNotFoundException("Cat profile not found")
        return toResponse(catProfile)
    }

    @Transactional
    fun updateCatProfile(userId: UUID, catId: UUID, request: UpdateCatProfileRequest): CatProfileResponse {
        val catProfile = catProfileRepository.findByIdAndUserId(catId, userId)
            ?: throw ResourceNotFoundException("Cat profile not found")

        request.name?.let { catProfile.name = it }
        request.age?.let { catProfile.age = it }
        request.ageUnit?.let { catProfile.ageUnit = it }
        request.breed?.let { catProfile.breed = it }
        request.bio?.let { catProfile.bio = it }

        catProfile.updatedAt = Instant.now()
        val saved = catProfileRepository.save(catProfile)
        return toResponse(saved)
    }

    @Transactional
    fun deleteCatProfile(userId: UUID, catId: UUID) {
        val catProfile = catProfileRepository.findByIdAndUserId(catId, userId)
            ?: throw ResourceNotFoundException("Cat profile not found")

        val photos = catPhotoRepository.findByCatProfileId(catId)
        // Removed photos still waiting for quarantine would otherwise vanish with the cascade below, together with the
        // evidence. Try to quarantine them first; a storage failure is logged by photo id. If any of them is still PENDING
        // afterwards the deletion is aborted (nothing is deleted, retry later): deleting then would destroy the evidence
        // exactly when the quarantine could not preserve it (ADM-04, D-15).
        photos.filter { it.status == PhotoStatus.REMOVED && it.quarantineState == QuarantineState.PENDING }.forEach { photo ->
            try {
                photoQuarantineService.quarantine(PhotoKind.CAT, requireNotNull(photo.id))
            } catch (e: Exception) {
                log.warn("Photo quarantine before cat profile deletion failed: photoId={}", photo.id)
            }
        }
        // Re-read from the database: the bulk DONE update does not refresh the entities loaded above.
        if (catPhotoRepository.existsByCatProfileIdAndQuarantineState(catId, QuarantineState.PENDING)) {
            throw IllegalStateException("Cat has removed photos awaiting quarantine; retry later")
        }
        photos.forEach { photo ->
            storageService.deleteObject(photo.s3Key)
            photo.thumbnailS3Key?.let { storageService.deleteObject(it) }
            photo.mediumS3Key?.let { storageService.deleteObject(it) }
        }
        catPhotoRepository.deleteAll(photos)
        catPhotoRepository.flush()

        catProfileRepository.delete(catProfile)
    }

    private fun toResponse(catProfile: CatProfile): CatProfileResponse {
        return CatProfileResponse(
            id = catProfile.id!!,
            name = catProfile.name,
            age = catProfile.age,
            ageUnit = catProfile.ageUnit,
            breed = catProfile.breed,
            bio = catProfile.bio,
            createdAt = catProfile.createdAt,
            updatedAt = catProfile.updatedAt
        )
    }
}
