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
}
