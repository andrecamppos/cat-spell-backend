package com.catspell.api.moderation.service

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.profile.model.QuarantineState
import com.catspell.api.profile.model.UserPhotoRepository
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CopyObjectRequest
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.S3Exception
import java.util.UUID

/**
 * Moves the storage objects of a REMOVED photo from the public bucket into a separate private quarantine bucket (ADM-04,
 * D-14, D-15). Order is the safety property: copy EVERY present key first, delete the public keys only after all copies
 * returned, and mark the row DONE last. `quarantine_state` stays PENDING until that last step, so a crash at any point
 * leaves a state the sweeper can finish, and a failed copy never costs a public object. Every step is idempotent.
 *
 * Keys keep their original names in quarantine so evidence stays traceable to its photo row. The quarantine bucket is
 * created at startup with a plain create request: this class never sets a bucket policy or an ACL, so the bucket stays
 * private by default. It is never created lazily at copy time: a missing bucket must make the copy fail so the public
 * objects stay (D-15).
 *
 * Logs carry the photo kind and id only: never a key (keys embed user ids), a bucket path, an exception message or the
 * removal reason (T-21-26).
 */
@Service
class PhotoQuarantineService(
    private val s3Client: S3Client,
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val transactionTemplate: TransactionTemplate,
    @Value("\${storage.s3.bucket}") private val sourceBucket: String,
    @Value("\${storage.s3.quarantine-bucket}") private val quarantineBucket: String
) {

    private val log = LoggerFactory.getLogger(PhotoQuarantineService::class.java)

    init {
        require(quarantineBucket.isNotBlank()) { "storage.s3.quarantine-bucket is required" }
        require(quarantineBucket != sourceBucket) { "storage.s3.quarantine-bucket must differ from storage.s3.bucket" }
    }

    /**
     * Creates the quarantine bucket when it does not exist. Only a plain create request is issued: no policy, no ACL, no
     * public-read setting, so the bucket is private. A storage failure is logged and swallowed: startup must not depend on
     * the storage being up (same as the public bucket); copies then fail and rows wait for the sweeper.
     */
    @PostConstruct
    fun ensureBucket() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(quarantineBucket).build())
        } catch (e: NoSuchBucketException) {
            createBucket()
        } catch (e: S3Exception) {
            if (e.statusCode() == NOT_FOUND) createBucket() else log.warn("Could not check the photo quarantine bucket")
        } catch (e: Exception) {
            log.warn("Could not check the photo quarantine bucket")
        }
    }

    private fun createBucket() {
        try {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(quarantineBucket).build())
            log.info("Created the photo quarantine bucket")
        } catch (e: Exception) {
            log.warn("Could not create the photo quarantine bucket")
        }
    }

    /**
     * Quarantines the photo of [kind] with id [photoId]. Returns true when this call finished the row (marked it DONE),
     * false when there was nothing to do: unknown row, row not PENDING (already finished or not removed), another caller
     * finished it first, or none of its objects exists in either bucket (the row stays PENDING). A storage failure
     * propagates with nothing deleted yet.
     */
    fun quarantine(kind: PhotoKind, photoId: UUID): Boolean {
        val keys = pendingKeys(kind, photoId) ?: return false

        // Phase 1: copy every present key. Nothing is deleted until all of them returned.
        val present = keys.filter { key ->
            if (copyToQuarantine(key)) {
                true
            } else if (existsIn(quarantineBucket, key)) {
                true
            } else {
                log.warn("Photo object missing from storage, skipped: kind={} photoId={}", kind, photoId)
                false
            }
        }
        // No key could be confirmed in either bucket (wrong source bucket after a config change, storage answering
        // not-found for everything): marking DONE would finalize a row whose evidence was never preserved. Leave it PENDING
        // so it stays visible and the sweeper retries once storage is right.
        if (keys.isNotEmpty() && present.isEmpty()) {
            log.warn("No photo object found in storage, left pending: kind={} photoId={}", kind, photoId)
            return false
        }
        // Phase 2: only now remove the public copies; deleting a missing key is not an error.
        present.forEach { key ->
            s3Client.deleteObject(DeleteObjectRequest.builder().bucket(sourceBucket).key(key).build())
        }
        // Phase 3: mark DONE last; the conditional update makes a concurrent second finisher a no-op.
        val changed = transactionTemplate.execute {
            when (kind) {
                PhotoKind.USER -> userPhotoRepository.markQuarantineDone(photoId)
                PhotoKind.CAT -> catPhotoRepository.markQuarantineDone(photoId)
            }
        }
        return changed > 0
    }

    /** The distinct non-null keys of a photo that is still PENDING, or null when there is nothing to do. */
    private fun pendingKeys(kind: PhotoKind, photoId: UUID): List<String>? = when (kind) {
        PhotoKind.USER -> userPhotoRepository.findById(photoId).orElse(null)?.takeIf { it.quarantineState == QuarantineState.PENDING }
            ?.let { listOfNotNull(it.s3Key, it.thumbnailS3Key, it.mediumS3Key).distinct() }
        PhotoKind.CAT -> catPhotoRepository.findById(photoId).orElse(null)?.takeIf { it.quarantineState == QuarantineState.PENDING }
            ?.let { listOfNotNull(it.s3Key, it.thumbnailS3Key, it.mediumS3Key).distinct() }
    }

    /**
     * Server-side copy of [key] from the public to the quarantine bucket. Returns false only when the SOURCE key does not
     * exist (a not-found answer for the key); every other failure, including a missing quarantine bucket, propagates.
     */
    private fun copyToQuarantine(key: String): Boolean =
        try {
            s3Client.copyObject(
                CopyObjectRequest.builder()
                    .sourceBucket(sourceBucket).sourceKey(key)
                    .destinationBucket(quarantineBucket).destinationKey(key)
                    .build()
            )
            true
        } catch (e: NoSuchKeyException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == NOT_FOUND && e.awsErrorDetails()?.errorCode() == NO_SUCH_KEY) false else throw e
        }

    private fun existsIn(bucket: String, key: String): Boolean =
        try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
            true
        } catch (e: NoSuchKeyException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == NOT_FOUND) false else throw e
        }

    private companion object {
        const val NOT_FOUND = 404
        const val NO_SUCH_KEY = "NoSuchKey"
    }
}
