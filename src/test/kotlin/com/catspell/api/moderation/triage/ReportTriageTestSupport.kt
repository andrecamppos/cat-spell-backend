package com.catspell.api.moderation.triage

import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * JDBC seeding and race helper shared by every Phase 22 triage test. A plain class built from a [JdbcTemplate], not a bean.
 * Every NOT NULL column is supplied on purpose: the default test profile builds the schema with Hibernate create-drop, so
 * no database default (for example `status`) exists there. Test infrastructure only, never production code.
 */
class ReportTriageTestSupport(private val jdbcTemplate: JdbcTemplate) {

    /** Inserts one `users` row with a unique email and returns its id. */
    fun seedUser(prefix: String = "user", email: String? = null): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now().truncatedTo(ChronoUnit.SECONDS))
        jdbcTemplate.update(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, email ?: "$prefix-$id@example.com", "hash", now, now
        )
        return id
    }

    /**
     * Inserts one `reports` row with every column and returns its id. [reporterId] defaults to a fresh user; use [seedOrphanReport]
     * for a report whose reporter was deleted (D-15).
     */
    fun seedReport(
        reportedId: UUID,
        reporterId: UUID? = seedUser("reporter"),
        category: String = "SPAM",
        details: String = "details",
        status: String = "OPEN",
        createdAt: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS),
        claimedByAdminId: UUID? = null,
        claimedAt: Instant? = null,
        resolvedByAdminId: UUID? = null,
        resolvedAt: Instant? = null,
        outcome: String? = null,
        outcomeRefId: UUID? = null,
        resolutionReason: String? = null,
        photoType: String? = null,
        photoId: UUID? = null
    ): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            """
            INSERT INTO reports (id, reporter_id, reported_id, category, details, created_at, status, claimed_by_admin_id,
                                 claimed_at, resolved_by_admin_id, resolved_at, outcome, outcome_ref_id, resolution_reason,
                                 photo_type, photo_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id, reporterId, reportedId, category, details, Timestamp.from(createdAt), status, claimedByAdminId,
            claimedAt?.let { Timestamp.from(it) }, resolvedByAdminId, resolvedAt?.let { Timestamp.from(it) }, outcome,
            outcomeRefId, resolutionReason, photoType, photoId
        )
        return id
    }

    /** A report with no reporter, as left behind when the reporter account was deleted (D-15). */
    fun seedOrphanReport(reportedId: UUID, status: String = "OPEN"): UUID = seedReport(reportedId, reporterId = null, status = status)

    fun seedOpen(reportedId: UUID, createdAt: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)): UUID =
        seedReport(reportedId, createdAt = createdAt)

    fun seedInReview(reportedId: UUID, claimedByAdminId: UUID, claimedAt: Instant): UUID =
        seedReport(reportedId, status = "IN_REVIEW", claimedByAdminId = claimedByAdminId, claimedAt = claimedAt)

    fun seedResolved(reportedId: UUID, adminId: UUID, outcome: String = "NO_ACTION", resolvedAt: Instant = Instant.now()): UUID =
        seedReport(
            reportedId,
            status = "RESOLVED",
            claimedByAdminId = adminId,
            claimedAt = resolvedAt.minusSeconds(60),
            resolvedByAdminId = adminId,
            resolvedAt = resolvedAt,
            outcome = outcome,
            resolutionReason = "seeded"
        )

    /** The full `reports` row as a map, with every column. */
    fun reportRow(id: UUID): Map<String, Any?> = jdbcTemplate.queryForMap("SELECT * FROM reports WHERE id = ?", id)

    fun auditRows(action: String): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id", action)

    fun auditCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Int::class.java)!!

    /**
     * Runs [tasks] on that many threads released together by a start latch and returns their results in task order. Keep
     * it to 2 or 3 tasks: the Hikari pool of a test context holds 4 connections. Call service methods directly, not
     * inside a test-managed transaction, so each thread commits on its own.
     */
    fun <T> race(vararg tasks: () -> T): List<T> {
        val pool = Executors.newFixedThreadPool(tasks.size)
        try {
            val ready = CountDownLatch(tasks.size)
            val start = CountDownLatch(1)
            val futures = tasks.map { task ->
                pool.submit(Callable {
                    ready.countDown()
                    start.await()
                    task()
                })
            }
            assertTrue(ready.await(30, TimeUnit.SECONDS))
            start.countDown()
            return futures.map { it.get(120, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}
