package com.catspell.api.profile.model

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface UserPhotoRepository : JpaRepository<UserPhoto, UUID> {
    fun findByUserIdOrderByDisplayOrderAsc(userId: UUID): List<UserPhoto>
    fun countByUserIdAndStatus(userId: UUID, status: String): Int
    fun findByIdAndUserId(id: UUID, userId: UUID): UserPhoto?

    /** The owner of the photo when it is ACTIVE, otherwise null: a missing, PENDING or REMOVED photo is not reportable (D-11). */
    @Query("SELECT p.user.id FROM UserPhoto p WHERE p.id = :id AND p.status = 'ACTIVE'")
    fun findActiveOwnerId(@Param("id") id: UUID): UUID?

    /**
     * Owner-side load under the same row lock as [findByIdForUpdate], so an owner delete serializes against an in-flight
     * moderator removal and never destroys the evidence of a photo removed in between (D-13).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM UserPhoto p WHERE p.id = :id AND p.user.id = :userId")
    fun findByIdAndUserIdForUpdate(@Param("id") id: UUID, @Param("userId") userId: UUID): UserPhoto?
    fun findByStatusAndCreatedAtBefore(status: String, cutoff: Instant): List<UserPhoto>
    fun findByUserIdAndStatusAndCreatedAtBefore(userId: UUID, status: String, cutoff: Instant): List<UserPhoto>

    /** Loads the photo under a row lock so concurrent moderator removals of one photo serialize (ADM-04). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM UserPhoto p WHERE p.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): UserPhoto?

    @Query(
        "SELECT p.id AS id, p.user.id AS ownerId, p.s3Key AS s3Key FROM UserPhoto p " +
            "WHERE p.status = 'ACTIVE' AND p.mediumS3Key IS NULL AND p.id > :afterId ORDER BY p.id ASC"
    )
    fun findActiveMissingMedium(@Param("afterId") afterId: UUID, pageable: Pageable): List<PhotoRenditionTarget>

    @Modifying
    @Transactional
    @Query("UPDATE UserPhoto p SET p.mediumS3Key = :key WHERE p.id = :id AND p.mediumS3Key IS NULL")
    fun setMediumKeyIfMissing(@Param("id") id: UUID, @Param("key") key: String): Int

    /** Marks the quarantine of a removed photo DONE. Conditional on PENDING so a second concurrent finisher is a no-op (D-15). */
    @Modifying
    @Transactional
    @Query("UPDATE UserPhoto p SET p.quarantineState = 'DONE' WHERE p.id = :id AND p.quarantineState = 'PENDING'")
    fun markQuarantineDone(@Param("id") id: UUID): Int

    /**
     * Ids of removed photos whose quarantine is still PENDING and that were removed at or before [cutoff], oldest removal
     * first and then by id so the order is stable when several rows share one removal instant (D-15). Matches the V29
     * partial index on `quarantine_state = 'PENDING'`.
     */
    @Query(
        "SELECT p.id FROM UserPhoto p WHERE p.quarantineState = 'PENDING' AND p.removedAt <= :cutoff " +
            "ORDER BY p.removedAt ASC, p.id ASC"
    )
    fun findQuarantinePending(@Param("cutoff") cutoff: Instant, pageable: Pageable): List<UUID>
}
