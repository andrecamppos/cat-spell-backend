package com.catspell.api.profile.service

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.profile.model.PhotoRenditionTarget
import com.catspell.api.profile.model.UserPhotoRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.util.UUID

data class BackfillCounts(val processed: Int, val failed: Int)

data class BackfillResult(val userPhotos: BackfillCounts, val catPhotos: BackfillCounts)

/**
 * Idempotent, resumable keyset pass that generates the medium rendition for ACTIVE photos that do
 * not have one yet. Reuses [PhotoRenditions] so backfilled keys equal upload-time keys. Each photo
 * is handled outside any transaction and failures are isolated per photo.
 */
@Service
class PhotoRenditionBackfillService(
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val storageService: StorageService
) {
    private val log = LoggerFactory.getLogger(PhotoRenditionBackfillService::class.java)

    companion object {
        private const val BATCH_SIZE = 50
        private val NIL_UUID = UUID(0L, 0L)
    }

    fun backfillAll(): BackfillResult {
        log.info("Medium rendition backfill started")
        val users = backfillTable(
            table = "user_photos",
            fetch = { after -> userPhotoRepository.findActiveMissingMedium(after, PageRequest.ofSize(BATCH_SIZE)) },
            keyFor = PhotoRenditions::userMediumKey,
            setKey = userPhotoRepository::setMediumKeyIfMissing,
            exists = userPhotoRepository::existsById
        )
        val cats = backfillTable(
            table = "cat_photos",
            fetch = { after -> catPhotoRepository.findActiveMissingMedium(after, PageRequest.ofSize(BATCH_SIZE)) },
            keyFor = PhotoRenditions::catMediumKey,
            setKey = catPhotoRepository::setMediumKeyIfMissing,
            exists = catPhotoRepository::existsById
        )
        log.info(
            "Medium rendition backfill finished: user_photos processed={} failed={}, cat_photos processed={} failed={}",
            users.processed, users.failed, cats.processed, cats.failed
        )
        return BackfillResult(users, cats)
    }

    private fun backfillTable(
        table: String,
        fetch: (UUID) -> List<PhotoRenditionTarget>,
        keyFor: (UUID, UUID) -> String,
        setKey: (UUID, String) -> Int,
        exists: (UUID) -> Boolean
    ): BackfillCounts {
        var processed = 0
        var failed = 0
        var afterId = NIL_UUID
        while (true) {
            val batch = fetch(afterId)
            if (batch.isEmpty()) break
            for (target in batch) {
                val photoId = target.getId()
                try {
                    val original = storageService.getObject(target.getS3Key())
                    val medium = PhotoRenditions.medium(original)
                    val key = keyFor(target.getOwnerId(), photoId)
                    storageService.putObject(key, medium, "image/jpeg")
                    if (setKey(photoId, key) > 0) {
                        processed++
                    } else if (!exists(photoId)) {
                        // Photo was deleted mid-run: do not leave an orphaned public object behind.
                        storageService.deleteObject(key)
                    }
                } catch (e: Exception) {
                    failed++
                    log.warn("Medium backfill failed for {} photo {}: {}", table, photoId, e.javaClass.simpleName)
                }
            }
            // Advance regardless of per-photo outcome so a permanently failing row cannot loop forever.
            afterId = batch.last().getId()
            log.info("Medium backfill {}: processed={} failed={} (last id {})", table, processed, failed, afterId)
        }
        return BackfillCounts(processed, failed)
    }
}
