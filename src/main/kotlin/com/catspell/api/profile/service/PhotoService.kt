package com.catspell.api.profile.service

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.InvalidPhotoTypeException
import com.catspell.api.common.exception.PhotoLimitExceededException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.profile.model.*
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
class PhotoService(
    private val userPhotoRepository: UserPhotoRepository,
    private val storageService: StorageService,
    private val userRepository: UserRepository,
    @Value("\${app.photos.pending-expiry-minutes:30}") private val pendingExpiryMinutes: Long
) {
    companion object {
        private const val MAX_PHOTOS = 6
        private const val MAX_FILE_SIZE_BYTES = 10_485_760L
        private val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/png")
        private val log = LoggerFactory.getLogger(PhotoService::class.java)
    }

    private fun pendingCutoff(): Instant = Instant.now().minus(Duration.ofMinutes(pendingExpiryMinutes))

    private fun expire(stale: List<UserPhoto>) {
        stale.forEach { p ->
            runCatching { storageService.deleteObject(p.s3Key) }
                .onFailure { log.warn("Could not delete expired pending object {}: {}", p.s3Key, it.message) }
        }
        userPhotoRepository.deleteAll(stale)
    }

    /** Deletes PENDING rows (and any uploaded object) older than the expiry window, for all users. */
    @Transactional
    fun expireStalePending(): Int {
        val stale = userPhotoRepository.findByStatusAndCreatedAtBefore("PENDING", pendingCutoff())
        expire(stale)
        return stale.size
    }

    @Transactional
    fun requestUploadUrl(userId: UUID, request: UploadUrlRequest): UploadUrlResponse {
        if (request.contentType !in ALLOWED_CONTENT_TYPES) {
            throw InvalidPhotoTypeException()
        }

        expire(userPhotoRepository.findByUserIdAndStatusAndCreatedAtBefore(userId, "PENDING", pendingCutoff()))

        val activeCount = userPhotoRepository.countByUserIdAndStatus(userId, "ACTIVE") +
            userPhotoRepository.countByUserIdAndStatus(userId, "PENDING")
        if (activeCount >= MAX_PHOTOS) {
            throw PhotoLimitExceededException()
        }

        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User not found") }

        val extension = if (request.contentType == "image/jpeg") "jpg" else "png"
        val s3Key = "photos/$userId/${UUID.randomUUID()}.$extension"

        val displayOrder = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(userId).size

        val photo = UserPhoto(
            user = user,
            s3Key = s3Key,
            displayOrder = displayOrder,
            contentType = request.contentType,
            status = "PENDING"
        )
        val saved = userPhotoRepository.save(photo)

        val uploadUrl = storageService.generatePresignedUploadUrl(s3Key, request.contentType, MAX_FILE_SIZE_BYTES)

        return UploadUrlResponse(
            photoId = saved.id!!,
            uploadUrl = uploadUrl,
            s3Key = s3Key
        )
    }

    @Transactional
    fun confirmUpload(userId: UUID, photoId: UUID): ConfirmUploadResponse {
        val photo = userPhotoRepository.findByIdAndUserId(photoId, userId)
            ?: throw ResourceNotFoundException("Photo not found")

        if (photo.status != "PENDING") {
            throw IllegalStateException("Photo is not in PENDING status")
        }

        if (!storageService.objectExists(photo.s3Key)) {
            throw IllegalStateException("Photo has not been uploaded to S3")
        }

        val originalBytes = storageService.getObject(photo.s3Key)
        val thumbnailBytes = generateThumbnail(originalBytes)
        val thumbnailKey = "thumbnails/$userId/$photoId.jpg"
        storageService.putObject(thumbnailKey, thumbnailBytes, "image/jpeg")

        val mediumKey = PhotoRenditions.userMediumKey(userId, photoId)
        storageService.putObject(mediumKey, PhotoRenditions.medium(originalBytes), "image/jpeg")

        photo.thumbnailS3Key = thumbnailKey
        photo.mediumS3Key = mediumKey
        photo.status = "ACTIVE"
        photo.reviewStatus = PhotoReviewStatus.PENDING_REVIEW
        photo.fileSizeBytes = originalBytes.size.toLong()
        val saved = userPhotoRepository.save(photo)

        return ConfirmUploadResponse(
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
    fun deletePhoto(userId: UUID, photoId: UUID) {
        // Row lock: a moderator removal in flight commits first, so the REMOVED check below cannot miss it.
        val photo = userPhotoRepository.findByIdAndUserIdForUpdate(photoId, userId)
            ?: throw ResourceNotFoundException("Photo not found")

        // A photo removed by moderation is evidence: to its owner it is indistinguishable from an absent one, and no
        // storage object or row is touched (D-13).
        if (photo.status == PhotoStatus.REMOVED) {
            throw ResourceNotFoundException("Photo not found")
        }

        storageService.deleteObject(photo.s3Key)
        photo.thumbnailS3Key?.let { storageService.deleteObject(it) }
        photo.mediumS3Key?.let { storageService.deleteObject(it) }
        userPhotoRepository.delete(photo)

        // REMOVED rows keep their stored display_order (D-16); only the rows the owner can still see are renumbered.
        val remaining = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(userId)
            .filter { it.status != PhotoStatus.REMOVED }
        remaining.forEachIndexed { index, p -> p.displayOrder = index }
        userPhotoRepository.saveAll(remaining)
    }

    @Transactional
    fun reorderPhotos(userId: UUID, request: ReorderRequest) {
        val photos = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(userId)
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
        userPhotoRepository.saveAll(photos)
    }

    fun listPhotos(userId: UUID): List<PhotoResponse> {
        return userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(userId)
            .filter { it.status == "ACTIVE" }
            .map { toResponse(it) }
    }

    private fun generateThumbnail(data: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        Thumbnails.of(ByteArrayInputStream(data))
            .size(200, 200)
            .outputFormat("jpeg")
            .toOutputStream(output)
        return output.toByteArray()
    }

    private fun toResponse(photo: UserPhoto): PhotoResponse {
        return PhotoResponse(
            id = photo.id!!,
            s3Key = photo.s3Key,
            thumbnailS3Key = photo.thumbnailS3Key,
            displayOrder = photo.displayOrder,
            contentType = photo.contentType,
            status = photo.status,
            createdAt = photo.createdAt,
            url = storageService.publicUrl(photo.s3Key),
            thumbnailUrl = storageService.publicUrl(photo.thumbnailS3Key)
        )
    }
}
