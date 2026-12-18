package com.catspell.api.moderation.service

import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.match.service.MatchService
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
    private val userRepository: UserRepository,
    private val matchRepository: MatchRepository,
    private val matchService: MatchService,
    private val bannedEmailService: BannedEmailService,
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

    /**
     * Bans [userId] (D-04, D-06, D-09). The call is serialized per user by a row lock on the users row, taken before
     * the open-BAN lookup, so a repeated or concurrent call (double submit, retry after a timeout) waits for the winner
     * and then returns the existing open BAN with nothing written or published. Otherwise the BAN row is appended,
     * every refresh token is revoked, every ACTIVE match is ended through the shared teardown (which also clears the
     * pair's swipes), and the account email is denylisted with the new sanction id as source. Only matches are
     * soft-ended; messages and device tokens stay (D-10). uq_user_sanctions_open_ban (V28) is the database backstop for
     * any writer that bypasses this method; every writer of BAN rows must go through it. Every reader-then-writer of
     * one user's sanctions or ban-owned denylist rows takes the same users-row lock first, namely [lift] (WR-01) and
     * the email-change deny in AuthService.confirmEmailChange (CR-01). The V28__harden_sanction_integrity.sql header
     * repeats the older sentence but is a shipped migration and is not edited.
     */
    @Transactional
    fun ban(
        userId: UUID,
        adminId: UUID,
        reasonCode: SanctionReasonCode,
        reasonText: String? = null,
        reportId: UUID? = null
    ): UserSanction {
        val now = clock.instant()
        require(reasonText == null || reasonText.length <= MAX_REASON_TEXT) {
            "reasonText must be at most $MAX_REASON_TEXT characters"
        }
        if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
        userSanctionRepository.findOpenByUserIds(listOf(userId), now)
            .firstOrNull { it.type == SanctionType.BAN }
            ?.let { return it }

        val email = userRepository.findById(userId).orElseThrow { ResourceNotFoundException("User not found") }.email
        val sanction = userSanctionRepository.save(
            UserSanction(
                userId = userId,
                type = SanctionType.BAN,
                reasonCode = reasonCode,
                reasonText = reasonText,
                startsAt = now,
                endsAt = null,
                createdByAdminId = adminId,
                reportId = reportId
            )
        )
        refreshTokenRepository.revokeAllForUser(userId)
        matchRepository.findByUser1IdOrUser2Id(userId).forEach { match ->
            val otherUserId = if (match.user1.id == userId) match.user2.id!! else match.user1.id!!
            matchService.endMatch(userId, otherUserId, "BAN")
        }
        bannedEmailService.deny(email, userId, sanction.id!!)
        eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = true))
        return sanction
    }

    /**
     * Lifts every currently open sanction of [userId] by stamping lifted_at and lifted_by_admin_id (rows are kept, D-07)
     * and releases the denylist row of each lifted BAN (A3). Restores access only: matches, swipes, messages and device
     * tokens are not touched (D-04). Returns the number of rows lifted; a second call returns 0 and publishes nothing.
     * The call is serialized per user by the same users-row lock as [ban], taken before the open-sanction lookup, so a
     * racing [ban] or a second lift waits and then sees committed state and neither a ban nor a lift is lost (WR-01). A
     * caller that already holds the lock in the same transaction (the admin wrapper) re-locks the row as a no-op. An
     * unknown user is a [ResourceNotFoundException], matching [ban].
     */
    @Transactional
    fun lift(userId: UUID, adminId: UUID): Int {
        if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
        val now = clock.instant()
        val open = userSanctionRepository.findOpenByUserIds(listOf(userId), now)
        if (open.isEmpty()) return 0
        open.forEach { row ->
            row.liftedAt = now
            row.liftedByAdminId = adminId
            userSanctionRepository.save(row)
            if (row.type == SanctionType.BAN) bannedEmailService.releaseForSanction(row.id!!)
        }
        eventPublisher.publishEvent(SanctionChangedEvent(userId, closeSessions = false))
        return open.size
    }

    companion object {
        private const val MAX_REASON_TEXT = 1000
    }
}
