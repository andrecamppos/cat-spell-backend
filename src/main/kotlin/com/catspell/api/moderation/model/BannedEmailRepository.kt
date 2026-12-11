package com.catspell.api.moderation.model

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface BannedEmailRepository : JpaRepository<BannedEmail, String> {

    /** Idempotent and race-safe: a second insert of the same hash is a no-op returning 0. */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            INSERT INTO banned_emails (email_hash, source_user_id, source_sanction_id, created_at)
            VALUES (:hash, :userId, :sanctionId, :now)
            ON CONFLICT (email_hash) DO NOTHING
        """
    )
    fun insertIfAbsent(
        @Param("hash") hash: String,
        @Param("userId") userId: UUID,
        @Param("sanctionId") sanctionId: UUID,
        @Param("now") now: Instant
    ): Int

    @Modifying
    @Query("DELETE FROM BannedEmail b WHERE b.sourceSanctionId = :sanctionId")
    fun deleteBySourceSanctionId(@Param("sanctionId") sanctionId: UUID): Int
}
