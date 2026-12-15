package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.report.ReportStateResult
import com.catspell.api.admin.report.ReportTriageService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Duration
import java.util.UUID

/**
 * RPT-02 / D-05 / D-06 / T-22-07: concurrent claim lifecycle changes on one stale claim. The service is called directly on
 * two threads (not inside a test transaction), so each call commits on its own. Each scenario runs five rounds on a fresh
 * report. Whatever interleaving occurs there is exactly one winner, exactly one audit row and a report row that matches the
 * winner; the loser is a 409 and writes nothing. Any exception other than the expected conflict fails the test.
 */
@SpringBootTest
@Import(AdminTestConfig::class)
class ReportClaimLifecycleRaceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var triageService: ReportTriageService
    @Autowired lateinit var support: AdminTestSupport

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var a: AdminPrincipal
    private lateinit var b: AdminPrincipal
    private lateinit var c: AdminPrincipal

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        a = principalOf("race-a@example.com")
        b = principalOf("race-b@example.com")
        c = principalOf("race-c@example.com")
    }

    private fun principalOf(email: String): AdminPrincipal {
        val admin = support.createAdmin(email = email)
        return AdminPrincipal(admin.id!!, admin.email, UUID.randomUUID())
    }

    /** A fresh report claimed by A 241 minutes before the controlled clock, stale under the default 240 minute TTL. */
    private fun staleReportClaimedByA(round: Int): UUID {
        val claimedAt = support.clock.instant().minus(Duration.ofMinutes(241))
        return triage.seedInReview(triage.seedUser("lifecycle-reported-$round"), a.adminId, claimedAt)
    }

    private fun lifecycleAuditActions(reportId: UUID): List<String> = jdbcTemplate.queryForList(
        "SELECT action FROM admin_audit_log WHERE target_id = ? AND action IN ('REPORT_RELEASED', 'REPORT_TAKEN_OVER')",
        String::class.java, reportId.toString()
    ).filterNotNull()

    private fun conflictCode(failure: Throwable?, round: Int): String {
        assertTrue(failure is AdminConflictException, "round $round: the loser must be a conflict but was $failure")
        return (failure as AdminConflictException).code
    }

    @Test
    fun `two admins taking over one stale claim at once produce exactly one winner and one audit row`() {
        val contenders = listOf(b, c)

        repeat(5) { round ->
            val reportId = staleReportClaimedByA(round)

            val results = triage.race(
                { runCatching { triageService.takeOver(contenders[0], reportId, "round $round, B", AdminRequestMeta.SYSTEM) } },
                { runCatching { triageService.takeOver(contenders[1], reportId, "round $round, C", AdminRequestMeta.SYSTEM) } }
            )

            val winners = results.withIndex().filter { it.value.isSuccess }
            val losers = results.filter { it.isFailure }
            assertEquals(1, winners.size, "round $round: exactly one takeover must win but results were $results")
            assertEquals(1, losers.size, "round $round: exactly one takeover must lose")
            assertEquals("REPORT_CLAIM_NOT_STALE", conflictCode(losers.single().exceptionOrNull(), round))

            val winner = winners.single()
            val result: ReportStateResult = winner.value.getOrThrow()
            assertEquals(contenders[winner.index].adminId, result.claimedByAdminId)

            val row = triage.reportRow(reportId)
            assertEquals("IN_REVIEW", row["status"])
            assertEquals(contenders[winner.index].adminId, row["claimed_by_admin_id"], "round $round: the stored claimer is the winner")
            assertEquals(listOf("REPORT_TAKEN_OVER"), lifecycleAuditActions(reportId), "round $round: one audit row, none for the loser")
        }
    }

    @Test
    fun `a release racing a takeover leaves exactly one winner and a consistent row`() {
        repeat(5) { round ->
            val reportId = staleReportClaimedByA(round)

            val results = triage.race(
                { runCatching { triageService.release(a, reportId, "round $round, release", AdminRequestMeta.SYSTEM) } },
                { runCatching { triageService.takeOver(b, reportId, "round $round, takeover", AdminRequestMeta.SYSTEM) } }
            )

            val releaseResult = results[0]
            val takeoverResult = results[1]
            assertEquals(1, results.count { it.isSuccess }, "round $round: exactly one call must win but results were $results")

            val row = triage.reportRow(reportId)
            val audit = lifecycleAuditActions(reportId)
            if (releaseResult.isSuccess) {
                assertEquals("REPORT_NOT_IN_REVIEW", conflictCode(takeoverResult.exceptionOrNull(), round))
                assertEquals("OPEN", row["status"], "round $round: release won")
                assertNull(row["claimed_by_admin_id"])
                assertNull(row["claimed_at"])
                assertEquals(listOf("REPORT_RELEASED"), audit)
            } else {
                assertEquals("REPORT_NOT_CLAIMED_BY_YOU", conflictCode(releaseResult.exceptionOrNull(), round))
                assertEquals("IN_REVIEW", row["status"], "round $round: takeover won")
                assertEquals(b.adminId, row["claimed_by_admin_id"])
                assertEquals(listOf("REPORT_TAKEN_OVER"), audit)
            }
        }
    }
}
