package com.catspell.api.match.service

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.cat.model.CatProfileRepository
import com.catspell.api.chat.model.MessageRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.discovery.model.SwipeRepository
import com.catspell.api.match.model.*
import com.catspell.api.moderation.service.InteractionPolicy
import com.catspell.api.profile.model.UserPhotoRepository
import com.catspell.api.profile.model.UserProfileRepository
import com.catspell.api.push.event.MatchCreatedEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class MatchService(
    private val matchRepository: MatchRepository,
    private val userRepository: UserRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userPhotoRepository: UserPhotoRepository,
    private val catProfileRepository: CatProfileRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val swipeRepository: SwipeRepository,
    private val messageRepository: MessageRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val interactionPolicy: InteractionPolicy
) {

    @Transactional
    fun createMatch(userId1: UUID, userId2: UUID): Match? {
        val u1 = if (userId1 < userId2) userId1 else userId2
        val u2 = if (userId1 < userId2) userId2 else userId1

        val existing = matchRepository.findByUserPair(u1, u2)
        if (existing != null) {
            // Reactivate an ended (blocked/unmatched) match on a fresh mutual re-like rather
            // than inserting a duplicate row that violates the pair unique index (D-08). Do NOT
            // re-timestamp matchedAt — it is @Column(updatable = false), so a write is a silent no-op.
            // Sweep the conversation's undelivered messages before the match is visible again, so
            // leftovers from before the block or unmatch cannot resurface as previews when the
            // recipient never reconnected while the conversation was hidden (G-18-1, D-04).
            if (existing.endedAt != null) {
                existing.endedAt = null
                existing.endedReason = null
                matchRepository.save(existing)
                messageRepository.markAllDeliveredForMatch(existing.id!!)
                eventPublisher.publishEvent(MatchCreatedEvent(existing.id!!, u1, u2))
            }
            return existing
        }

        val user1 = userRepository.getReferenceById(u1)
        val user2 = userRepository.getReferenceById(u2)

        return try {
            val match = matchRepository.save(Match(user1 = user1, user2 = user2))
            // Publish only on a genuinely new match (not the existing-match return or the
            // duplicate-key fallback) to avoid duplicate notifications (T-9-08).
            eventPublisher.publishEvent(MatchCreatedEvent(match.id!!, u1, u2))
            match
        } catch (e: DataIntegrityViolationException) {
            matchRepository.findByUserPair(u1, u2)
        }
    }

    /**
     * Shared soft-state teardown for both block and unmatch (D-11): flip the active match to
     * ended (ended_at/ended_reason) and clear both-direction swipe history so the pair can
     * re-swipe cleanly (D-08). Soft state only — never a hard delete (D-07). No-op-safe: block
     * calls this whether or not an active match exists.
     */
    @Transactional
    fun endMatch(userA: UUID, userB: UUID, reason: String) {
        val u1 = if (userA < userB) userA else userB
        val u2 = if (userA < userB) userB else userA

        val match = matchRepository.findByUserPair(u1, u2)
        if (match != null && match.endedAt == null) {
            match.endedAt = Instant.now()
            match.endedReason = reason
            matchRepository.save(match)
        }
        swipeRepository.deleteSwipesBetween(userA, userB)
    }

    /**
     * Participant-scoped unmatch: only an ACTIVE match the caller is part of can be torn down
     * (404 otherwise). Writes NO blocks row, so the pair can reappear in each other's feed
     * afterward (MOD-05, D-06, D-09). A dormant match with a restricted peer (or a blocked one) answers the same
     * 404 and stays untouched, so nothing about the sanction is disclosed (Phase 20 D-05).
     */
    @Transactional
    fun unmatch(userId: UUID, targetUserId: UUID) {
        if (interactionPolicy.isHidden(userId, targetUserId)) {
            throw ResourceNotFoundException("Match not found")
        }
        val match = matchRepository.findByUserPair(userId, targetUserId)
        if (match == null || match.endedAt != null) {
            throw ResourceNotFoundException("Match not found")
        }
        endMatch(userId, targetUserId, "UNMATCH")
    }

    fun findExistingMatch(userId1: UUID, userId2: UUID): Match? {
        val u1 = if (userId1 < userId2) userId1 else userId2
        val u2 = if (userId1 < userId2) userId2 else userId1
        return matchRepository.findByUserPair(u1, u2)
    }

    @Transactional(readOnly = true)
    fun getMatches(userId: UUID): MatchListResponse {
        val allMatches = matchRepository.findByUser1IdOrUser2Id(userId)

        // A suspension keeps the match ACTIVE and dormant: omit matches whose other participant is restricted with one
        // set-based policy call, keeping the matchedAt DESC order, so the same rows reappear when it ends (D-05).
        val restricted = interactionPolicy.restrictedAmong(allMatches.map { otherParticipant(it, userId) }.toSet())
        val matches = allMatches.filter { otherParticipant(it, userId) !in restricted }

        val responses = matches.map { match ->
            val otherId = otherParticipant(match, userId)

            val otherProfile = userProfileRepository.findByUserId(otherId)
            val otherPhotoThumbnail = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(otherId)
                .firstOrNull { it.status == "ACTIVE" }
                ?.thumbnailS3Key

            val otherCats = catProfileRepository.findByUserId(otherId).map { cp ->
                val catPhoto = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(cp.id!!)
                    .firstOrNull { it.status == "ACTIVE" }
                MatchCatSummary(
                    name = cp.name,
                    photoThumbnail = catPhoto?.thumbnailS3Key
                )
            }

            MatchResponse(
                matchId = match.id!!,
                matchedAt = match.matchedAt,
                otherUser = MatchUserSummary(
                    userId = otherId,
                    displayName = otherProfile?.displayName ?: "Unknown",
                    photoThumbnail = otherPhotoThumbnail
                ),
                otherUserCats = otherCats
            )
        }

        return MatchListResponse(matches = responses)
    }

    private fun otherParticipant(match: Match, userId: UUID): UUID =
        if (match.user1.id == userId) match.user2.id!! else match.user1.id!!
}
