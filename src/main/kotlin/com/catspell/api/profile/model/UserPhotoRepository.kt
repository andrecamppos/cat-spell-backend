package com.catspell.api.profile.model

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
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

    @Query(
        "SELECT p.id AS id, p.user.id AS ownerId, p.s3Key AS s3Key FROM UserPhoto p " +
            "WHERE p.status = 'ACTIVE' AND p.mediumS3Key IS NULL AND p.id > :afterId ORDER BY p.id ASC"
    )
    fun findActiveMissingMedium(@Param("afterId") afterId: UUID, pageable: Pageable): List<PhotoRenditionTarget>

    @Modifying
    @Transactional
    @Query("UPDATE UserPhoto p SET p.mediumS3Key = :key WHERE p.id = :id AND p.mediumS3Key IS NULL")
    fun setMediumKeyIfMissing(@Param("id") id: UUID, @Param("key") key: String): Int
}
