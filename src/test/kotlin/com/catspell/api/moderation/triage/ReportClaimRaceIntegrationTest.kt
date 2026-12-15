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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.util.UUID

/**
 * RPT-02 / D-05 / T-22-01: two admins claim the same report at the same instant. The service is called directly on two
 * threads (not inside a test transaction), so each call commits on its own. Exactly one call wins; the other is refused with
 * 409 REPORT_NOT_OPEN and writes no audit row. Five rounds, each with a fresh report, to give a real interleaving a chance.
 */
@SpringBootTest
@Import(AdminTestConfig::class)
class ReportClaimRaceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var triageService: ReportTriageService
    @Autowired lateinit var support: AdminTestSupport

    private lateinit var triage: ReportTriageTestSupport

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
    }

    private fun principalOf(adminId: UUID, email: String) = AdminPrincipal(adminId, email, UUID.randomUUID())

    @Test
    fun `two admins claiming one report at once produce exactly one winner and one audit row`() {
        val first = support.createAdmin(email = "first@example.com")
        val second = support.createAdmin(email = "second@example.com")
        val principals = listOf(principalOf(first.id!!, first.email), principalOf(second.id!!, second.email))

        repeat(5) { round ->
            val reportId = triage.seedOpen(triage.seedUser("race-reported-$round"))

            val results = triage.race(
                { runCatching { triageService.claim(principals[0], reportId, "round $round, first", AdminRequestMeta.SYSTEM) } },
                { runCatching { triageService.claim(principals[1], reportId, "round $round, second", AdminRequestMeta.SYSTEM) } }
            )

            val winners = results.withIndex().filter { it.value.isSuccess }
            val losers = results.filter { it.isFailure }
            assertEquals(1, winners.size, "round $round: exactly one claim must win but results were $results")
            assertEquals(1, losers.size, "round $round: exactly one claim must lose")

            // Any exception other than the expected conflict fails the test.
            val failure = losers.single().exceptionOrNull()
            assertTrue(failure is AdminConflictException, "round $round: the loser must be a conflict but was $failure")
            assertEquals("REPORT_NOT_OPEN", (failure as AdminConflictException).code)

            val winner = winners.single()
            val result: ReportStateResult = winner.value.getOrThrow()
            assertEquals(principals[winner.index].adminId, result.claimedByAdminId)

            val row = triage.reportRow(reportId)
            assertEquals("IN_REVIEW", row["status"])
            assertEquals(principals[winner.index].adminId, row["claimed_by_admin_id"], "round $round: the stored claimer is the winner")

            val audit = jdbcTemplate.queryForList(
                "SELECT * FROM admin_audit_log WHERE action = 'REPORT_CLAIMED' AND target_id = ?", reportId.toString()
            )
            assertEquals(1, audit.size, "round $round: the loser must write no audit row")
            assertEquals(principals[winner.index].adminId.toString(), audit.single()["actor_admin_id"].toString())
            assertNotNull(audit.single()["reason"])
        }
    }
}
