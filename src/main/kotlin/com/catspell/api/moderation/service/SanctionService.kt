package com.catspell.api.moderation.service

import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.moderation.event.SanctionChangedEvent
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.model.UserSanctionRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Applies and lifts sanctions (D-07: append-only rows, lazy expiry, lifting stamps lifted_at instead of deleting). Every
 * change publishes a [SanctionChangedEvent] inside its transaction; SanctionEnforcementListener evicts the gate entry
 * after commit so the next gate read on this instance sees the new state (D-02). Device tokens are never touched (D-10).
 */
@Service
class SanctionService(
    private val userSanctionRepository: UserSanctionRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val clock: Clock
) {

    /**
     * Suspends [userId] until [endsAt] (strictly in the future). Revokes every refresh token of the user in the same
     * transaction (D-09). Matches, swipes, conversations and messages are untouched (D-05).
     */
    @Transactional
    fun suspend(
        userId: UUID,
        adminId: UUID,
        endsAt: Instant,
        reasonCode: SanctionReasonCode,
        reasonText: String? = null,
        reportId: UUID? = null
    ): UserSanction {
        val now = clock.instant()
        require(endsAt.isAfter(now)) { "endsAt must be in the future" }
        require(reasonText == null || reasonText.length <= MAX_REASON_TEXT) {
            "reasonText must be at most $MAX_REASON_TEXT characters"
        }
        val sanction = userSanctionRepository.save(
            UserSanction(
                userId = userId,
                type = SanctionType.SUSPENSION,
                reasonCode = reasonCode,
                reasonText = reasonText,
                startsAt = now,
                endsAt = endsAt,
                createdByAdminId = adminId,
                reportId = reportId
            )
        )
        refreshTokenRepository.revokeAllForUser(userId)
        eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = true))
        return sanction
    }

    companion object {
        private const val MAX_REASON_TEXT = 1000
    }
}
