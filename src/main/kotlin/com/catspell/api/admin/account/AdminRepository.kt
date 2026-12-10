package com.catspell.api.admin.account

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * Full admin query contract for the phase, defined once so later plans never edit this file. The `@Modifying`
 * and row-locking methods must be called inside a read-write transaction (every caller is a transactional service).
 */
interface AdminRepository : JpaRepository<Admin, UUID> {

    fun findByEmail(email: String): Admin?

    fun existsByEmail(email: String): Boolean

    fun findAllByOrderByCreatedAtAsc(): List<Admin>

    fun countByEnabledTrue(): Long

    /** Row-locks the admin that owns [email] (login, failure accounting). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Admin a WHERE a.email = :email")
    fun findByEmailForUpdate(@Param("email") email: String): Admin?

    /** Row-locks the admin with [id] (password change, enable/disable, reset). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Admin a WHERE a.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): Admin?

    /**
     * Locks every enabled admin row in id order and returns the ids, so concurrent "disable the last active admin"
     * transactions serialize instead of both observing the other as still enabled (D-06).
     */
    @Query(nativeQuery = true, value = "SELECT id FROM admins WHERE enabled = true ORDER BY id FOR UPDATE")
    fun lockActiveAdminIds(): List<UUID>

    /**
     * Single-statement TOTP replay guard (D-03): records [step] only when it is strictly greater than the last
     * accepted step. Returns 1 when claimed, 0 for an equal or lower step (replay).
     */
    @Modifying
    @Query(
        "UPDATE Admin a SET a.totpLastUsedStep = :step " +
            "WHERE a.id = :id AND (a.totpLastUsedStep IS NULL OR a.totpLastUsedStep < :step)"
    )
    fun claimTotpStep(@Param("id") id: UUID, @Param("step") step: Long): Int

    /**
     * Applies an environment-driven TOTP reset at most once per [requestId] (D-02): clears the TOTP secret,
     * confirmation and replay step, and stores the request id. Returns 1 when applied, 0 when this request id
     * was already applied to the admin.
     */
    @Modifying
    @Query(
        "UPDATE Admin a SET a.totpSecretEnc = NULL, a.totpConfirmedAt = NULL, a.totpLastUsedStep = NULL, " +
            "a.recoveryRequestId = :requestId, a.updatedAt = :now " +
            "WHERE a.id = :id AND (a.recoveryRequestId IS NULL OR a.recoveryRequestId <> :requestId)"
    )
    fun applyEnvTotpRecovery(
        @Param("id") id: UUID,
        @Param("requestId") requestId: String,
        @Param("now") now: Instant
    ): Int

    /**
     * Race-free first-admin bootstrap (D-16): inserts only while the table is empty, and silently skips on an
     * email conflict. Every bind parameter in the SELECT list is cast so PostgreSQL can type it. Returns 1 when
     * inserted, 0 otherwise.
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            INSERT INTO admins (id, email, password_hash, role, enabled, must_change_password, failed_attempts,
                                created_at, updated_at)
            SELECT CAST(:id AS uuid), CAST(:email AS varchar), CAST(:passwordHash AS varchar), 'ADMIN', true, true, 0,
                   CAST(:now AS timestamptz), CAST(:now AS timestamptz)
            WHERE NOT EXISTS (SELECT 1 FROM admins)
            ON CONFLICT (email) DO NOTHING
        """
    )
    fun insertFirstAdminIfNone(
        @Param("id") id: UUID,
        @Param("email") email: String,
        @Param("passwordHash") passwordHash: String,
        @Param("now") now: Instant
    ): Int
}
