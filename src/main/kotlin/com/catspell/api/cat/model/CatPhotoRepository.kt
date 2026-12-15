package com.catspell.api.cat.model

import com.catspell.api.profile.model.PhotoRenditionTarget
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

interface CatPhotoRepository : JpaRepository<CatPhoto, UUID> {
    fun findByCatProfileIdOrderByDisplayOrderAsc(catProfileId: UUID): List<CatPhoto>
    fun countByCatProfileIdAndStatus(catProfileId: UUID, status: String): Int
    fun findByIdAndCatProfileId(id: UUID, catProfileId: UUID): CatPhoto?

    /** The cat's owner when the photo is ACTIVE, otherwise null: a missing, PENDING or REMOVED photo is not reportable (D-11). */
    @Query("SELECT p.catProfile.user.id FROM CatPhoto p WHERE p.id = :id AND p.status = 'ACTIVE'")
    fun findActiveOwnerId(@Param("id") id: UUID): UUID?

    /**
     * Owner-side load under the same row lock as [findByIdForUpdate], so an owner delete serializes against an in-flight
     * moderator removal and never destroys the evidence of a photo removed in between (D-13).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM CatPhoto p WHERE p.id = :id AND p.catProfile.id = :catProfileId")
    fun findByIdAndCatProfileIdForUpdate(@Param("id") id: UUID, @Param("catProfileId") catProfileId: UUID): CatPhoto?
    fun findByCatProfileId(catProfileId: UUID): List<CatPhoto>
    fun existsByCatProfileIdAndQuarantineState(catProfileId: UUID, quarantineState: String): Boolean
    fun findByStatusAndCreatedAtBefore(status: String, cutoff: Instant): List<CatPhoto>
    fun findByCatProfileIdAndStatusAndCreatedAtBefore(catProfileId: UUID, status: String, cutoff: Instant): List<CatPhoto>

    /** Loads the photo under a row lock so concurrent moderator removals of one photo serialize (ADM-04). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM CatPhoto p WHERE p.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): CatPhoto?

    @Query(
        "SELECT p.id AS id, p.catProfile.id AS ownerId, p.s3Key AS s3Key FROM CatPhoto p " +
            "WHERE p.status = 'ACTIVE' AND p.mediumS3Key IS NULL AND p.id > :afterId ORDER BY p.id ASC"
    )
    fun findActiveMissingMedium(@Param("afterId") afterId: UUID, pageable: Pageable): List<PhotoRenditionTarget>

    @Modifying
    @Transactional
    @Query("UPDATE CatPhoto p SET p.mediumS3Key = :key WHERE p.id = :id AND p.mediumS3Key IS NULL")
    fun setMediumKeyIfMissing(@Param("id") id: UUID, @Param("key") key: String): Int

    /** Marks the quarantine of a removed photo DONE. Conditional on PENDING so a second concurrent finisher is a no-op (D-15). */
    @Modifying
    @Transactional
    @Query("UPDATE CatPhoto p SET p.quarantineState = 'DONE' WHERE p.id = :id AND p.quarantineState = 'PENDING'")
    fun markQuarantineDone(@Param("id") id: UUID): Int

    /**
     * Ids of removed photos whose quarantine is still PENDING and that were removed at or before [cutoff], oldest removal
     * first and then by id so the order is stable when several rows share one removal instant (D-15). Matches the V29
     * partial index on `quarantine_state = 'PENDING'`.
     */
    @Query(
        "SELECT p.id FROM CatPhoto p WHERE p.quarantineState = 'PENDING' AND p.removedAt <= :cutoff " +
            "ORDER BY p.removedAt ASC, p.id ASC"
    )
    fun findQuarantinePending(@Param("cutoff") cutoff: Instant, pageable: Pageable): List<UUID>
}
