package com.catspell.api.moderation.service

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.common.exception.SelfReportException
import com.catspell.api.common.ratelimit.RateLimitBuckets
import com.catspell.api.moderation.event.ReportCreatedEvent
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.model.Report
import com.catspell.api.moderation.model.ReportCategory
import com.catspell.api.moderation.model.ReportRepository
import com.catspell.api.profile.model.UserPhotoRepository
import io.github.bucket4j.Bucket
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Duration
import java.util.UUID

@Service
class ReportService(
    private val reportRepository: ReportRepository,
    private val userRepository: UserRepository,
    private val blockService: BlockService,
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val interactionPolicy: InteractionPolicy,
    private val eventPublisher: ApplicationEventPublisher,
    @Value("\${app.report.per-reporter-capacity:5}") private val perReporterCapacity: Long,
    @Value("\${app.report.per-reporter-refill-hours:1}") private val perReporterRefillHours: Long,
    @Value("\${rate-limit.max-tracked-keys:100000}") private val maxTrackedKeys: Long
) {

    // One bucket per reporter in a bounded, access-expiring store (WR-10), so reporter-key churn cannot grow memory.
    private val reporterBuckets = RateLimitBuckets(perReporterCapacity, Duration.ofHours(perReporterRefillHours), maxTrackedKeys)

    private fun reporterBucket(reporterId: UUID): Bucket = reporterBuckets.bucketFor(reporterId.toString())

    /**
     * Persist a report of [reportedId] by [reporterId]. Guard order (RESEARCH A5): self-report (400) →
     * target-exists (404) → per-reporter rate limit (429) — so an obviously-invalid self/nonexistent
     * request never consumes a rate-limit token. Every report persists (no dedupe, D-04). When
     * [alsoBlock] is true the block is composed atomically in the same transaction (D-09). The operator
     * notification is out-of-band: only a [ReportCreatedEvent] is published (delivered AFTER_COMMIT by
     * the notification listener) — no email is ever sent inside this transaction (D-02, MOD-07).
     */
    @Transactional
    fun report(reporterId: UUID, reportedId: UUID, category: ReportCategory, details: String, alsoBlock: Boolean): UUID {
        if (reporterId == reportedId) throw SelfReportException()
        if (!userRepository.existsById(reportedId)) throw ResourceNotFoundException("User not found")
        if (!reporterBucket(reporterId).tryConsume(1)) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports. Try again later.")
        }

        return persistAndNotify(reporterId, reportedId, category, details, alsoBlock, photoType = null, photoId = null)
    }

    /**
     * Persist a report of one photo by [reporterId] (D-09 to D-12). The reported user is the photo's owner, derived here
     * and never taken from the client. Guard order, all before the rate-limit token is consumed except the last: ACTIVE
     * photo lookup (404, so a missing, PENDING, REMOVED or other-type id look identical, T-22-10) -> owner equals reporter
     * (400 [SelfReportException]) -> hidden pair (the same 404) -> per-reporter rate limit (429). It shares the
     * per-reporter bucket with [report], so user and photo reports draw from one allowance (D-10).
     *
     * D-12 is applied literally through [InteractionPolicy.isHidden], the single hidden-pair predicate. That predicate
     * also hides a restricted (suspended or banned) owner, so a sanctioned owner's photo cannot be reported while the
     * sanction is open. If the product wants those reportable, swap that one call for a plain block check.
     */
    @Transactional
    fun reportPhoto(
        reporterId: UUID,
        kind: PhotoKind,
        photoId: UUID,
        category: ReportCategory,
        details: String,
        alsoBlock: Boolean
    ): UUID {
        val ownerId = when (kind) {
            PhotoKind.USER -> userPhotoRepository.findActiveOwnerId(photoId)
            PhotoKind.CAT -> catPhotoRepository.findActiveOwnerId(photoId)
        } ?: throw ResourceNotFoundException(PHOTO_NOT_FOUND)
        if (ownerId == reporterId) throw SelfReportException()
        if (interactionPolicy.isHidden(reporterId, ownerId)) throw ResourceNotFoundException(PHOTO_NOT_FOUND)
        if (!reporterBucket(reporterId).tryConsume(1)) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports. Try again later.")
        }
        return persistAndNotify(reporterId, ownerId, category, details, alsoBlock, photoType = kind.name, photoId = photoId)
    }

    private fun persistAndNotify(
        reporterId: UUID,
        reportedId: UUID,
        category: ReportCategory,
        details: String,
        alsoBlock: Boolean,
        photoType: String?,
        photoId: UUID?
    ): UUID {
        val saved = reportRepository.save(
            Report(
                reporter = userRepository.getReferenceById(reporterId),
                reported = userRepository.getReferenceById(reportedId),
                category = category,
                details = details,
                photoType = photoType,
                photoId = photoId
            )
        )

        if (alsoBlock) blockService.block(reporterId, reportedId)

        eventPublisher.publishEvent(
            ReportCreatedEvent(saved.id!!, reporterId, reportedId, category.name, details, saved.createdAt, photoType, photoId)
        )

        return saved.id!!
    }

    private companion object {
        const val PHOTO_NOT_FOUND = "Photo not found"
    }
}
