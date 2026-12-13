package com.catspell.api.common.scheduling

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.service.PhotoQuarantineService
import com.catspell.api.profile.model.UserPhotoRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Finishes photo quarantines that the after-commit listener did not complete (crash, storage outage, race), see
 * [PhotoQuarantineService] (D-15). Each run takes one page of at most [BATCH_SIZE] PENDING rows per photo type that were
 * removed at least [GRACE] ago; the grace period keeps the sweeper from racing the listener of a fresh removal. Safe to
 * run on several instances and repeatedly: the service is idempotent and its final mark is conditional.
 *
 * Time comes from the injected [Clock] only. Logs carry the photo type and id only, never a key or an exception message.
 */
@Component
class PhotoQuarantineSweeper(
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val quarantineService: PhotoQuarantineService,
    private val clock: Clock
) {
    private val log = LoggerFactory.getLogger(PhotoQuarantineSweeper::class.java)

    @Scheduled(
        initialDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}",
        fixedDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}"
    )
    fun sweep() {
        try {
            val finished = sweepOnce()
            if (finished > 0) log.info("Photo quarantine sweeper finished {} photos", finished)
        } catch (e: Exception) {
            log.warn("Photo quarantine sweep failed")
        }
    }

    /** Runs one sweep and returns how many rows this run finished. */
    fun sweepOnce(): Int {
        val cutoff = clock.instant().minus(GRACE)
        val page = PageRequest.of(0, BATCH_SIZE)
        return finish(PhotoKind.USER, userPhotoRepository.findQuarantinePending(cutoff, page)) +
            finish(PhotoKind.CAT, catPhotoRepository.findQuarantinePending(cutoff, page))
    }

    private fun finish(kind: PhotoKind, ids: List<UUID>): Int {
        var finished = 0
        for (id in ids) {
            try {
                if (quarantineService.quarantine(kind, id)) finished++
            } catch (e: Exception) {
                log.warn("Photo quarantine retry failed: kind={} photoId={}", kind, id)
            }
        }
        return finished
    }

    companion object {
        val GRACE: Duration = Duration.ofSeconds(120)
        const val BATCH_SIZE = 50
    }
}
