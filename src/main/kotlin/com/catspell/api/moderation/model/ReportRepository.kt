package com.catspell.api.moderation.model

import org.springframework.data.jpa.repository.JpaRepository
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

    /** The reported user of one report, or null when the report does not exist. */
    @Query("SELECT r.reported.id FROM Report r WHERE r.id = :id")
    fun findReportedUserId(@Param("id") id: UUID): UUID?
}
