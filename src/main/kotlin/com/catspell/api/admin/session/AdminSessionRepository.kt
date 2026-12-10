package com.catspell.api.admin.session

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface AdminSessionRepository : JpaRepository<AdminSession, UUID> {

    /**
     * Returns the admin's email when the session is live: it belongs to [adminId], is not revoked, has not expired
     * (`expiresAt` strictly after [now]) and the admin is still enabled. Null otherwise.
     */
    @Query(
        "SELECT a.email FROM AdminSession s, Admin a " +
            "WHERE s.id = :sessionId AND s.adminId = :adminId AND a.id = s.adminId " +
            "AND a.enabled = true AND s.revokedAt IS NULL AND s.expiresAt > :now"
    )
    fun findLiveAdminEmail(
        @Param("adminId") adminId: UUID,
        @Param("sessionId") sessionId: UUID,
        @Param("now") now: Instant
    ): String?

    /** Revokes every not-yet-revoked session of [adminId]; returns how many were revoked. */
    @Modifying
    @Query(
        "UPDATE AdminSession s SET s.revokedAt = :now, s.revokedReason = :reason " +
            "WHERE s.adminId = :adminId AND s.revokedAt IS NULL"
    )
    fun revokeAllForAdmin(
        @Param("adminId") adminId: UUID,
        @Param("now") now: Instant,
        @Param("reason") reason: String
    ): Int

    /** Revokes one session if it is not already revoked; returns 1 when revoked, 0 otherwise. */
    @Modifying
    @Query(
        "UPDATE AdminSession s SET s.revokedAt = :now, s.revokedReason = :reason " +
            "WHERE s.id = :sessionId AND s.revokedAt IS NULL"
    )
    fun revokeSession(
        @Param("sessionId") sessionId: UUID,
        @Param("now") now: Instant,
        @Param("reason") reason: String
    ): Int
}
