package com.catspell.api.discovery.service

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.cat.model.CatProfileRepository
import com.catspell.api.common.exception.DuplicateSwipeException
import com.catspell.api.common.exception.ProfileIncompleteException
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.common.exception.SelfSwipeException
import com.catspell.api.discovery.model.*
import com.catspell.api.match.service.MatchService
import com.catspell.api.moderation.service.InteractionPolicy
import com.catspell.api.profile.model.ProfileCompleteness
import com.catspell.api.profile.model.UserPhotoRepository
import com.catspell.api.profile.model.UserProfileRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.Base64
import java.util.UUID

@Service
class DiscoveryService(
    private val swipeRepository: SwipeRepository,
    private val catProfileRepository: CatProfileRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userRepository: UserRepository,
    private val matchService: MatchService,
    private val interactionPolicy: InteractionPolicy,
    private val entityManager: EntityManager,
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository,
    private val clock: Clock,
    private val storageService: com.catspell.api.profile.service.StorageService
) {

    @Transactional(readOnly = true)
    fun getFeed(userId: UUID, cursor: String?, pageSize: Int): FeedResponse {
        val profile = userProfileRepository.findByUserId(userId)
            ?: throw ResourceNotFoundException("Profile not found")

        val missingFields = ProfileCompleteness.missingFields(profile)
        if (missingFields.isNotEmpty()) {
            throw ProfileIncompleteException(missingFields = missingFields)
        }

        val location = profile.location!!

        val seed: Double
        val offset: Int

        if (cursor != null) {
            val decoded = String(Base64.getDecoder().decode(cursor))
            val parts = decoded.split(",")
            seed = parts[0].toDouble()
            offset = parts[1].toInt()
        } else {
            seed = Math.random()
            offset = 0
        }

        val effectivePageSize = pageSize.coerceIn(1, 50)
        val maxDistanceMeters = profile.maxDistanceKm.toDouble() * 1000

        entityManager.createNativeQuery("SELECT setseed(:seed)")
            .setParameter("seed", seed)
            .singleResult

        val results = swipeRepository.findDiscoveryFeed(
            requesterId = userId,
            lat = location.y,
            lng = location.x,
            maxDistanceMeters = maxDistanceMeters,
            pageSize = effectivePageSize + 1,
            offset = offset,
            now = clock.instant()
        )

        val hasMore = results.size > effectivePageSize
        val items = results.take(effectivePageSize)

        val cards = items.map { proj ->
            FeedItemResponse(
                type = proj.getType(),
                catId = proj.getCatId(),
                catName = proj.getCatName(),
                catAge = proj.getCatAge(),
                catAgeUnit = proj.getCatAgeUnit(),
                breed = proj.getCatBreed(),
                catBio = proj.getCatBio(),
                userId = proj.getUserId(),
                displayName = proj.getDisplayName(),
                catPhotoThumbnail = proj.getCatPhotoThumbnail(),
                userPhotoThumbnail = proj.getUserPhotoThumbnail(),
                catPhotoMedium = proj.getCatPhotoMedium(),
                userPhotoMedium = proj.getUserPhotoMedium(),
                distanceKm = proj.getDistanceKm()
            )
        }

        val nextCursor = if (hasMore) {
            CursorResponse(
                seed = seed,
                offset = offset + effectivePageSize,
                hasMore = true
            )
        } else null

        return FeedResponse(cards = cards, cursor = nextCursor)
    }

    @Transactional(readOnly = true)
    fun getOwnerProfile(requesterId: UUID, catId: UUID): OwnerProfileResponse {
        val cat = catProfileRepository.findById(catId)
            .orElseThrow { ResourceNotFoundException("Cat not found") }

        val ownerId = cat.user.id!!
        // Block or sanction (either side) → pretend-not-exist 404, indistinguishable from a genuinely absent
        // resource; discloses nothing about the block or the sanction (D-01/D-02/D-03, D-05, D-08).
        if (interactionPolicy.isHidden(requesterId, ownerId)) {
            throw ResourceNotFoundException("Cat not found")
        }
        val profile = userProfileRepository.findByUserId(ownerId)
            ?: throw ResourceNotFoundException("Owner profile not found")

        // DOB now lives on users (single source of truth, D-05). Grandfathered accounts may have a
        // null DOB; compute age only when present rather than throwing on a viewable profile.
        val owner = userRepository.findById(ownerId)
            .orElseThrow { ResourceNotFoundException("Owner profile not found") }
        val age = owner.dateOfBirth?.let { java.time.Period.between(it, java.time.LocalDate.now()).years } ?: 0

        val photos = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(ownerId)
            .filter { it.status == "ACTIVE" }
            .map { OwnerPhotoResponse(s3Key = it.s3Key, thumbnailS3Key = it.thumbnailS3Key, url = storageService.publicUrl(it.s3Key), thumbnailUrl = storageService.publicUrl(it.thumbnailS3Key)) }

        val cats = catProfileRepository.findByUserId(ownerId).map { cp ->
            val firstPhoto = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(cp.id!!)
                .firstOrNull { it.status == "ACTIVE" }
            OwnerCatSummary(
                id = cp.id!!,
                name = cp.name,
                age = cp.age,
                breed = cp.breed,
                photoThumbnail = firstPhoto?.thumbnailS3Key
            )
        }

        return OwnerProfileResponse(
            userId = ownerId,
            displayName = profile.displayName!!,
            bio = profile.bio,
            age = age,
            gender = profile.gender!!,
            photos = photos,
            cats = cats
        )
    }

    @Transactional(readOnly = true)
    fun getUserProfile(requesterId: UUID, userId: UUID): OwnerProfileResponse {
        val profile = userProfileRepository.findByUserId(userId)
            ?: throw ResourceNotFoundException("User profile not found")

        // Block or sanction → pretend-not-exist 404 (D-01/D-02/D-03, D-05, D-08).
        if (interactionPolicy.isHidden(requesterId, userId)) {
            throw ResourceNotFoundException("User profile not found")
        }

        // DOB sourced from users (D-05); guard the nullable grandfathered case without throwing.
        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException("User profile not found") }
        val age = user.dateOfBirth?.let { java.time.Period.between(it, java.time.LocalDate.now()).years } ?: 0

        val photos = userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(userId)
            .filter { it.status == "ACTIVE" }
            .map { OwnerPhotoResponse(s3Key = it.s3Key, thumbnailS3Key = it.thumbnailS3Key, url = storageService.publicUrl(it.s3Key), thumbnailUrl = storageService.publicUrl(it.thumbnailS3Key)) }

        val cats = catProfileRepository.findByUserId(userId).map { cp ->
            val firstPhoto = catPhotoRepository.findByCatProfileIdOrderByDisplayOrderAsc(cp.id!!)
                .firstOrNull { it.status == "ACTIVE" }
            OwnerCatSummary(
                id = cp.id!!,
                name = cp.name,
                age = cp.age,
                breed = cp.breed,
                photoThumbnail = firstPhoto?.thumbnailS3Key
            )
        }

        return OwnerProfileResponse(
            userId = userId,
            displayName = profile.displayName!!,
            bio = profile.bio,
            age = age,
            gender = profile.gender!!,
            photos = photos,
            cats = cats
        )
    }

    @Transactional
    fun swipe(userId: UUID, request: SwipeRequest): SwipeResponse {
        require((request.catId != null) xor (request.targetUserId != null)) {
            "Exactly one of catId or targetUserId must be provided"
        }

        val profile = userProfileRepository.findByUserId(userId)
            ?: throw ResourceNotFoundException("Profile not found")
        val missingFields = ProfileCompleteness.missingFields(profile)
        if (missingFields.isNotEmpty()) {
            throw ProfileIncompleteException(missingFields = missingFields)
        }

        val swiper = userRepository.getReferenceById(userId)

        if (request.catId != null) {
            val cat = catProfileRepository.findById(request.catId)
                .orElseThrow { ResourceNotFoundException("Cat not found") }

            val catOwnerId = cat.user.id!!

            if (catOwnerId == userId) {
                throw SelfSwipeException()
            }

            // Hidden-pair guard at the top of the branch (block or sanction): a hidden pair can neither form nor reactivate
            // a match, so the reverse-like → createMatch path below is never reached (MOD-02, D-03).
            // Pretend-not-exist 404 reusing the missing-cat message (D-01/D-02).
            if (interactionPolicy.isHidden(userId, catOwnerId)) {
                throw ResourceNotFoundException("Cat not found")
            }

            if (swipeRepository.existsBySwiperIdAndCatProfileId(userId, request.catId)) {
                throw DuplicateSwipeException()
            }

            val targetUser = userRepository.getReferenceById(catOwnerId)

            val swipe = Swipe(
                swiper = swiper,
                catProfile = cat,
                targetUser = targetUser,
                action = request.action
            )
            val savedSwipe = swipeRepository.save(swipe)

            if (request.action == "LIKE") {
                val reverseLikes = swipeRepository.findBySwiperIdAndTargetUserIdAndAction(
                    swiperId = catOwnerId,
                    targetUserId = userId,
                    action = "LIKE"
                )
                if (reverseLikes.isNotEmpty()) {
                    val match = matchService.createMatch(userId, catOwnerId)
                    if (match != null) {
                        return SwipeResponse(
                            swipeId = savedSwipe.id!!,
                            matched = true,
                            matchId = match.id
                        )
                    }
                }
            }

            return SwipeResponse(swipeId = savedSwipe.id!!, matched = false)

        } else {
            val targetUserId = request.targetUserId!!

            if (targetUserId == userId) {
                throw SelfSwipeException()
            }

            // Hidden-pair guard at the top of the branch, before the duplicate check (MOD-02, D-03, D-08) — pretend-not-exist 404 (D-01/D-02).
            if (interactionPolicy.isHidden(userId, targetUserId)) {
                throw ResourceNotFoundException("User not found")
            }

            if (swipeRepository.existsBySwiperIdAndTargetUserIdAndCatProfileIsNull(userId, targetUserId)) {
                throw DuplicateSwipeException()
            }

            val targetUser = userRepository.findById(targetUserId)
                .orElseThrow { ResourceNotFoundException("User not found") }

            val swipe = Swipe(
                swiper = swiper,
                catProfile = null,
                targetUser = targetUser,
                action = request.action
            )
            val savedSwipe = swipeRepository.save(swipe)

            if (request.action == "LIKE") {
                val reverseLikes = swipeRepository.findBySwiperIdAndTargetUserIdAndAction(
                    swiperId = targetUserId,
                    targetUserId = userId,
                    action = "LIKE"
                )
                if (reverseLikes.isNotEmpty()) {
                    val match = matchService.createMatch(userId, targetUserId)
                    if (match != null) {
                        return SwipeResponse(
                            swipeId = savedSwipe.id!!,
                            matched = true,
                            matchId = match.id
                        )
                    }
                }
            }

            return SwipeResponse(swipeId = savedSwipe.id!!, matched = false)
        }
    }
}
