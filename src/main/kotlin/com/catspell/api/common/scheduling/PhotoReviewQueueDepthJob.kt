package com.catspell.api.common.scheduling

import com.catspell.api.admin.photo.PhotoReviewQueueQueryService
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicLong

/**
 * Cached depth of the photo review queue as the `photo.review.queue.depth` gauge (ADM-02; D-11, D-12, D-13).
 *
 * Four series, tagged `type` (`user` or `cat`) and `reported` (`true` when the photo has at least one OPEN or IN_REVIEW
 * photo report); together they sum to the queue size. No other tag exists: no photo, user or reporter identifier.
 *
 * The counts are computed only here, by one grouped query per refresh ([PhotoReviewQueueQueryService.depthCounts]), and
 * written into four held atomics. A gauge read (a scrape, or a read of the metrics endpoint) only reads an atomic and never
 * touches the database. The atomics are fields of this bean because the registry holds a gauge's observed object weakly:
 * they stay reachable for exactly as long as the bean lives. Until the first refresh after startup every series reads 0.
 *
 * Every instance runs its own job and reports the same shared-database numbers, so operators read one instance or take the
 * maximum, never the sum. The gauge is registered through [MeterRegistry] only: no metrics registry or exporter dependency
 * was added (D-13).
 */
@Component
class PhotoReviewQueueDepthJob(
    private val queryService: PhotoReviewQueueQueryService,
    meterRegistry: MeterRegistry
) {
    private val log = LoggerFactory.getLogger(PhotoReviewQueueDepthJob::class.java)

    private val userReported = AtomicLong(0)
    private val userUnreported = AtomicLong(0)
    private val catReported = AtomicLong(0)
    private val catUnreported = AtomicLong(0)

    init {
        register(meterRegistry, USER, reported = true, userReported)
        register(meterRegistry, USER, reported = false, userUnreported)
        register(meterRegistry, CAT, reported = true, catReported)
        register(meterRegistry, CAT, reported = false, catUnreported)
    }

    private fun register(registry: MeterRegistry, type: String, reported: Boolean, value: AtomicLong) {
        Gauge.builder(METRIC_NAME, value) { it.get().toDouble() }
            .tag("type", type)
            .tag("reported", reported.toString())
            .register(registry)
    }

    /**
     * Scheduled refresh. A failure keeps the previous values, never escapes to the scheduler and logs one fixed message
     * without the exception text.
     */
    @Scheduled(
        initialDelayString = "\${app.photos.review-queue-refresh-initial-delay-ms:5000}",
        fixedDelayString = "\${app.photos.review-queue-refresh-interval-ms:30000}"
    )
    fun refresh() {
        try {
            refreshOnce()
        } catch (e: Exception) {
            log.warn("Photo review queue depth refresh failed")
        }
    }

    /** Runs the grouped query once and publishes all four values. Throws when the query fails, leaving the old values. */
    fun refreshOnce() {
        val depth = queryService.depthCounts()
        userReported.set(depth.userReported)
        userUnreported.set(depth.userUnreported)
        catReported.set(depth.catReported)
        catUnreported.set(depth.catUnreported)
    }

    companion object {
        const val METRIC_NAME = "photo.review.queue.depth"
        private const val USER = "user"
        private const val CAT = "cat"
    }
}
