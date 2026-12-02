package com.catspell.api.common.scheduling

import com.catspell.api.cat.service.CatPhotoService
import com.catspell.api.profile.service.PhotoService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Configuration
@EnableScheduling
class SchedulingConfig

/** Periodically expires abandoned PENDING photo rows so they stop counting toward photo limits. */
@Component
class PendingPhotoCleanupJob(
    private val photoService: PhotoService,
    private val catPhotoService: CatPhotoService
) {
    private val log = LoggerFactory.getLogger(PendingPhotoCleanupJob::class.java)

    @Scheduled(
        initialDelayString = "\${app.photos.cleanup-interval-ms:900000}",
        fixedDelayString = "\${app.photos.cleanup-interval-ms:900000}"
    )
    fun expireStalePending() {
        try {
            val users = photoService.expireStalePending()
            val cats = catPhotoService.expireStalePending()
            if (users + cats > 0) log.info("Expired {} stale user and {} stale cat PENDING photos", users, cats)
        } catch (e: Exception) {
            log.warn("Pending photo cleanup failed: {}", e.message)
        }
    }
}
