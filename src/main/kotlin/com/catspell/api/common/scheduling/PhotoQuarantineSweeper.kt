package com.catspell.api.common.scheduling

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.service.PhotoQuarantineService
import com.catspell.api.profile.model.UserPhotoRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Finishes photo quarantines that the after-commit listener did not complete (crash, storage outage, race), see
 * [PhotoQuarantineService] (D-15). Each run finishes at most [BATCH_SIZE] PENDING rows per photo type that were removed
 * at least [GRACE] ago, paging past rows that fail so they cannot starve newer ones; the grace period keeps the sweeper
 * from racing the listener of a fresh removal. Safe to run on several instances and repeatedly: the service is idempotent
 * and its final mark is conditional.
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
        return sweepType(PhotoKind.USER) { userPhotoRepository.findQuarantinePending(cutoff, it) } +
            sweepType(PhotoKind.CAT) { catPhotoRepository.findQuarantinePending(cutoff, it) }
    }

    /**
     * Finishes up to [BATCH_SIZE] rows of one photo type. A row that did not finish (storage failure, or nothing to confirm
     * in storage) stays PENDING at the head of the ordered result, so the next page starts after those rows: a permanently
     * failing row costs one retry per run and can never starve the rows behind it.
     */
    private fun sweepType(kind: PhotoKind, fetch: (Pageable) -> List<UUID>): Int {
        var finished = 0
        var notFinished = 0
        while (finished < BATCH_SIZE) {
            val ids = fetch(PageRequest.of(0, notFinished + BATCH_SIZE)).drop(notFinished)
            if (ids.isEmpty()) break
            for (id in ids) {
                if (finished >= BATCH_SIZE) break
                if (finish(kind, id)) finished++ else notFinished++
            }
            if (ids.size < BATCH_SIZE) break
        }
        return finished
    }

    private fun finish(kind: PhotoKind, id: UUID): Boolean =
        try {
            quarantineService.quarantine(kind, id)
        } catch (e: Exception) {
            log.warn("Photo quarantine retry failed: kind={} photoId={}", kind, id)
            false
        }

    companion object {
        val GRACE: Duration = Duration.ofSeconds(120)
        const val BATCH_SIZE = 50
    }
}
