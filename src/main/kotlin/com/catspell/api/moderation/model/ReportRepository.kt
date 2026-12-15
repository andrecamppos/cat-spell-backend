package com.catspell.api.moderation.model

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface ReportRepository : JpaRepository<Report, UUID> {
    fun countByReportedId(reportedId: UUID): Long

    /**
     * Atomic claim (D-05): one conditional UPDATE whose row count decides the winner. Under READ COMMITTED a concurrent
     * second claimer blocks on the row lock, re-checks `status = :from` against the committed row and updates 0 rows.
     * The enum values are bound as parameters, never written as literals.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE Report r SET r.status = :to, r.claimedByAdminId = :admin, r.claimedAt = :now " +
            "WHERE r.id = :id AND r.status = :from"
    )
    fun claim(
        @Param("id") id: UUID,
        @Param("admin") admin: UUID,
        @Param("now") now: Instant,
        @Param("from") from: ReportStatus,
        @Param("to") to: ReportStatus
    ): Int

    /**
     * Atomic release (D-06): only the admin who holds the claim can return an IN_REVIEW report to OPEN. The caller's id is
     * part of the predicate, so another admin, an OPEN report and a RESOLVED report all update 0 rows. The claim columns
     * are cleared together with the status (the `chk_reports_state` CHECK requires it).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE Report r SET r.status = :to, r.claimedByAdminId = NULL, r.claimedAt = NULL " +
            "WHERE r.id = :id AND r.status = :from AND r.claimedByAdminId = :admin"
    )
    fun release(
        @Param("id") id: UUID,
        @Param("admin") admin: UUID,
        @Param("from") from: ReportStatus,
        @Param("to") to: ReportStatus
    ): Int

    /**
     * Atomic takeover of a stale claim (D-06): succeeds only while the report is IN_REVIEW and its claim is at least the TTL
     * old (`claimed_at <= cutoff`, computed by the caller from the injected clock). Of two concurrent takeovers the loser
     * re-checks the committed row, sees the fresh `claimed_at` and updates 0 rows.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE Report r SET r.claimedByAdminId = :admin, r.claimedAt = :now " +
            "WHERE r.id = :id AND r.status = :inReview AND r.claimedAt <= :cutoff"
    )
    fun takeover(
        @Param("id") id: UUID,
        @Param("admin") admin: UUID,
        @Param("now") now: Instant,
        @Param("cutoff") cutoff: Instant,
        @Param("inReview") inReview: ReportStatus
    ): Int

    /**
     * Loads every report whose id is in [ids] under a pessimistic write lock, ordered by id ascending. Rows are locked in
     * ascending id order, so two overlapping bulk calls that list the same ids in opposite order wait for each other
     * instead of deadlocking (RESEARCH Pattern 2). Rows that do not exist are simply absent from the result. Needs a
     * caller-provided read-write transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Report r WHERE r.id IN :ids ORDER BY r.id")
    fun findAllByIdForUpdate(@Param("ids") ids: Collection<UUID>): List<Report>

    /** The status of one report, or null when the report does not exist. */
    @Query("SELECT r.status FROM Report r WHERE r.id = :id")
    fun findStatusById(@Param("id") id: UUID): ReportStatus?

    /** The reported user of one report, or null when the report does not exist. */
    @Query("SELECT r.reported.id FROM Report r WHERE r.id = :id")
    fun findReportedUserId(@Param("id") id: UUID): UUID?
}
