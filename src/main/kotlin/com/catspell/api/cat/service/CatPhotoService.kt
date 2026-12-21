package com.catspell.api.cat.service

import com.catspell.api.cat.model.*
import com.catspell.api.common.exception.CatPhotoLimitExceededException
import com.catspell.api.common.exception.InvalidPhotoTypeException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.profile.model.PhotoReviewStatus
import com.catspell.api.profile.model.PhotoStatus
import com.catspell.api.profile.service.PhotoRenditions
import com.catspell.api.profile.service.StorageService
import net.coobird.thumbnailator.Thumbnails
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class CatPhotoService(
    private val catPhotoRepository: CatPhotoRepository,
    private val catProfileRepository: CatProfileRepository,
    private val storageService: StorageService,
    @Value("\${app.photos.pending-expiry-minutes:30}") private val pendingExpiryMinutes: Long
) {
    companion object {
        private const val MAX_PHOTOS = 10
        private const val MAX_FILE_SIZE_BYTES = 10_485_760L
        private val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/png")
        private val log = LoggerFactory.getLogger(CatPhotoService::class.java)
    }

    private fun pendingCutoff(): Instant = Instant.now().minus(Duration.ofMinutes(pendingExpiryMinutes))

    private fun expire(stale: List<CatPhoto>) {
        stale.forEach { p ->
            runCatching { storageService.deleteObject(p.s3Key) }
                .onFailure { log.warn("Could not delete expired pending object {}: {}", p.s3Key, it.message) }
        }
        catPhotoRepository.deleteAll(stale)
    }

    /** Deletes PENDING rows (and any uploaded object) older than the expiry window, for all cats. */
    @Transactional
    fun expireStalePending(): Int {
        val stale = catPhotoRepository.findByStatusAndCreatedAtBefore("PENDING", pendingCutoff())
        expire(stale)
        return stale.size
    }

    @Transactional
    fun requestUploadUrl(userId: UUID, catId: UUID, request: CatUploadUrlRequest): CatUploadUrlResponse {
        val catProfile = verifyCatOwnership(userId, catId)

        if (request.contentType !in ALLOWED_CONTENT_TYPES) {
            throw InvalidPhotoTypeException()
        }

        expire(catPhotoRepository.findByCatProfileIdAndStatusAndCreatedAtBefore(catId, "PENDING", pendingCutoff()))

        val activeCount = catPhotoRepository.countByCatProfileIdAndStatus(catId, "ACTIVE") +
            catPhotoRepository.countByCatProfileIdAndStatus(catId, "PENDING")
        if (activeCount >= MAX_PHOTOS) {
            throw CatPhotoLimitExceededException()
        }

        val extension = if (request.contentType == "image/jpeg") "jpg" else "png"
        val s3Key = "cats/$catId/${UUID.randomUUID()}.$extension"

        val displayOrder = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(catId).size

        val photo = CatPhoto(
            catProfile = catProfile,
            s3Key = s3Key,
            displayOrder = displayOrder,
            contentType = request.contentType,
            status = "PENDING"
        )
        val saved = catPhotoRepository.save(photo)

        val uploadUrl = storageService.generatePresignedUploadUrl(s3Key, request.contentType, MAX_FILE_SIZE_BYTES)

        return CatUploadUrlResponse(
            photoId = saved.id!!,
            uploadUrl = uploadUrl,
            s3Key = s3Key
        )
    }

    @Transactional
    fun confirmUpload(userId: UUID, catId: UUID, photoId: UUID): CatConfirmUploadResponse {
        verifyCatOwnership(userId, catId)

        val photo = catPhotoRepository.findByIdAndCatProfileId(photoId, catId)
            ?: throw ResourceNotFoundException("Cat photo not found")

        if (photo.status != "PENDING") {
            throw IllegalStateException("Photo is not in PENDING status")
        }

        if (!storageService.objectExists(photo.s3Key)) {
            throw IllegalStateException("Photo has not been uploaded to S3")
        }

        val originalBytes = storageService.getObject(photo.s3Key)
        val thumbnailBytes = generateThumbnail(originalBytes)
        val thumbnailKey = "thumbnails/cats/$catId/$photoId.jpg"
        storageService.putObject(thumbnailKey, thumbnailBytes, "image/jpeg")

        val mediumKey = PhotoRenditions.catMediumKey(catId, photoId)
        storageService.putObject(mediumKey, PhotoRenditions.medium(originalBytes), "image/jpeg")

        photo.thumbnailS3Key = thumbnailKey
        photo.mediumS3Key = mediumKey
        photo.status = "ACTIVE"
        photo.reviewStatus = PhotoReviewStatus.PENDING_REVIEW
        photo.fileSizeBytes = originalBytes.size.toLong()
        val saved = catPhotoRepository.save(photo)

        return CatConfirmUploadResponse(
            photoId = saved.id!!,
            s3Key = saved.s3Key,
            thumbnailS3Key = saved.thumbnailS3Key!!,
            displayOrder = saved.displayOrder,
            status = saved.status,
            url = storageService.publicUrl(saved.s3Key),
            thumbnailUrl = storageService.publicUrl(saved.thumbnailS3Key)
        )
    }

    @Transactional
    fun deletePhoto(userId: UUID, catId: UUID, photoId: UUID) {
        verifyCatOwnership(userId, catId)

        // Row lock: a moderator removal in flight commits first, so the REMOVED check below cannot miss it.
        val photo = catPhotoRepository.findByIdAndCatProfileIdForUpdate(photoId, catId)
            ?: throw ResourceNotFoundException("Cat photo not found")

        // A photo removed by moderation is evidence: to its owner it is indistinguishable from an absent one, and no
        // storage object or row is touched (D-13).
        if (photo.status == PhotoStatus.REMOVED) {
            throw ResourceNotFoundException("Cat photo not found")
        }

        storageService.deleteObject(photo.s3Key)
        photo.thumbnailS3Key?.let { storageService.deleteObject(it) }
        photo.mediumS3Key?.let { storageService.deleteObject(it) }
        catPhotoRepository.delete(photo)

        // REMOVED rows keep their stored display_order (D-16); only the rows the owner can still see are renumbered.
        val remaining = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(catId)
            .filter { it.status != PhotoStatus.REMOVED }
        remaining.forEachIndexed { index, p -> p.displayOrder = index }
        catPhotoRepository.saveAll(remaining)
    }

    @Transactional
    fun reorderPhotos(userId: UUID, catId: UUID, request: CatReorderRequest) {
        verifyCatOwnership(userId, catId)

        val photos = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(catId)
            .filter { it.status == "ACTIVE" }

        val activeIds = photos.map { it.id }.toSet()
        val requestIds = request.photoIds.toSet()
        if (activeIds != requestIds || activeIds.size != request.photoIds.size) {
            throw IllegalArgumentException("Photo IDs must match all active photos exactly")
        }

        val photoMap = photos.associateBy { it.id }
        request.photoIds.forEachIndexed { index, id ->
            photoMap[id]!!.displayOrder = index
        }
        catPhotoRepository.saveAll(photos)
    }

    fun listPhotos(userId: UUID, catId: UUID): List<CatPhotoResponse> {
        verifyCatOwnership(userId, catId)
        return catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(catId)
            .filter { it.status == "ACTIVE" }
            .map { toResponse(it) }
    }

    private fun verifyCatOwnership(userId: UUID, catId: UUID): CatProfile {
        return catProfileRepository.findByIdAndUserId(catId, userId)
            ?: throw ResourceNotFoundException("Cat profile not found")
    }

    private fun generateThumbnail(data: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        Thumbnails.of(ByteArrayInputStream(data))
            .size(200, 200)
            .outputFormat("jpeg")
            .toOutputStream(output)
        return output.toByteArray()
    }

    private fun toResponse(catPhoto: CatPhoto): CatPhotoResponse {
        return CatPhotoResponse(
            id = catPhoto.id!!,
            s3Key = catPhoto.s3Key,
            thumbnailS3Key = catPhoto.thumbnailS3Key,
            displayOrder = catPhoto.displayOrder,
            contentType = catPhoto.contentType,
            status = catPhoto.status,
            createdAt = catPhoto.createdAt,
            url = storageService.publicUrl(catPhoto.s3Key),
            thumbnailUrl = storageService.publicUrl(catPhoto.thumbnailS3Key)
        )
    }
}
