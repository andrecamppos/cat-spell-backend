package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.report.ReportTriageService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.moderation.model.ReportOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID

/**
 * RPT-02 / D-03 / D-04 / D-05 / D-14 / D-16: `POST /api/admin/reports/bulk-resolve`. One outcome and one reason close 1 to 100
 * claimed reports all or nothing, with one audit row per report. Any unknown, not-in-review or foreign-claimed id is a 409
 * REPORT_NOT_RESOLVABLE for the whole call. Overlapping bulks in opposite id order never deadlock, and a resolve racing a
 * takeover leaves exactly one winner.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportBulkResolveIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var triageService: ReportTriageService

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var first: AdminSeed
    private lateinit var second: AdminSeed
    private lateinit var reporterId: UUID

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        first = support.authenticated("first@example.com")
        second = support.authenticated("second@example.com")
        reporterId = triage.seedUser("canary", email = CANARY_EMAIL)
    }

    private fun bulk(body: Map<String, Any?>, token: String? = first.token): ResultActions {
        val request = post("/api/admin/reports/bulk-resolve")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun claimedByFirst(reportedId: UUID = triage.seedUser("reported")): UUID =
        triage.seedReport(
            reportedId,
            reporterId = reporterId,
            status = "IN_REVIEW",
            claimedByAdminId = first.admin.id!!,
            claimedAt = ADMIN_TEST_ANCHOR
        )

    private fun rows(ids: List<UUID>): List<Map<String, Any?>> = ids.map { triage.reportRow(it) }

    private fun body(ids: List<Any?>, outcome: String = "NO_ACTION", reason: String = "bulk close"): Map<String, Any?> =
        mapOf("reportIds" to ids, "outcome" to outcome, "reason" to reason)

    // ---- success ----

    @Test
    fun `bulk resolve closes three reports about two users with one audit row each`() {
        val userA = triage.seedUser("reported-a")
        val userB = triage.seedUser("reported-b")
        val ids = listOf(claimedByFirst(userA), claimedByFirst(userA), claimedByFirst(userB))

        val response = bulk(body(ids.reversed(), reason = "  Reviewed together  ")).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(response.response.contentAsString)

        assertEquals(3, json["resolvedCount"].asInt())
        assertEquals("NO_ACTION", json["outcome"].asText())
        assertEquals(ids.sorted().map { it.toString() }, (0 until json["reportIds"].size()).map { json["reportIds"][it].asString() })
        rows(ids).forEach { row ->
            assertEquals("RESOLVED", row["status"])
            assertEquals("NO_ACTION", row["outcome"])
            assertEquals("Reviewed together", row["resolution_reason"])
            assertEquals(first.admin.id, row["resolved_by_admin_id"])
        }
        val audit = triage.auditRows("REPORT_RESOLVED")
        assertEquals(3, audit.size)
        assertEquals(ids.map { it.toString() }.toSet(), audit.map { it["target_id"].toString() }.toSet())
        audit.forEach {
            assertEquals("Reviewed together", it["reason"])
            assertEquals(first.admin.id.toString(), it["actor_admin_id"].toString())
            assertTrue(it["details"].toString().contains("bulk=true"))
        }
    }

    @Test
    fun `bulk DISMISSED writes REPORT_DISMISSED rows`() {
        val ids = listOf(claimedByFirst(), claimedByFirst())

        bulk(body(ids, outcome = "DISMISSED")).andExpect(status().isOk).andExpect(jsonPath("$.outcome").value("DISMISSED"))

        assertEquals(2, triage.auditRows("REPORT_DISMISSED").size)
        assertEquals(0, triage.auditRows("REPORT_RESOLVED").size)
    }

    // ---- all-or-nothing ----

    @Test
    fun `any open unknown or foreign-claimed id fails the whole call and resolves nothing`() {
        val good = listOf(claimedByFirst(), claimedByFirst())
        val open = triage.seedOpen(triage.seedUser("open-reported"))
        val foreign = triage.seedInReview(triage.seedUser("foreign-reported"), second.admin.id!!, ADMIN_TEST_ANCHOR)
        val resolved = triage.seedResolved(triage.seedUser("done-reported"), first.admin.id!!)
        val before = rows(good + open + foreign + resolved)

        listOf(open, UUID.randomUUID(), foreign, resolved).forEach { bad ->
            bulk(body(good + bad))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("REPORT_NOT_RESOLVABLE"))

            assertEquals(before, rows(good + open + foreign + resolved), "a refused bulk must change nothing ($bad)")
            assertEquals(0, triage.auditRows("REPORT_RESOLVED").size)
            assertEquals(0, triage.auditRows("REPORT_DISMISSED").size)
        }
    }

    // ---- input bounds ----

    @Test
    fun `exactly 100 ids succeed and 101 ids are a 400`() {
        val reported = triage.seedUser("big-reported")
        val ids = (1..100).map { claimedByFirst(reported) }

        bulk(body(ids + UUID.randomUUID())).andExpect(status().isBadRequest)
        assertEquals(0, triage.auditCount(), "101 ids must not lock or write anything")
        assertEquals(100, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports WHERE status = 'IN_REVIEW'", Int::class.java))

        bulk(body(ids)).andExpect(status().isOk).andExpect(jsonPath("$.resolvedCount").value(100))
        assertEquals(100, triage.auditRows("REPORT_RESOLVED").size)
    }

    @Test
    fun `an empty list duplicates a null element and a missing outcome or reason are a 400 with no change`() {
        val ids = listOf(claimedByFirst(), claimedByFirst())
        val before = rows(ids)
        val variants: List<Pair<String, Map<String, Any?>>> = listOf(
            "empty list" to body(emptyList()),
            "missing list" to mapOf("outcome" to "NO_ACTION", "reason" to "r"),
            "duplicate id" to body(listOf(ids[0], ids[1], ids[0])),
            "null element" to body(listOf(ids[0], null)),
            "missing outcome" to mapOf("reportIds" to ids, "reason" to "r"),
            "unknown outcome" to body(ids, outcome = "EXPLODED"),
            "missing reason" to mapOf("reportIds" to ids, "outcome" to "NO_ACTION"),
            "blank reason" to body(ids, reason = "   "),
            "1001 character reason" to body(ids, reason = "r".repeat(1001)),
            "non-UUID id" to body(listOf("not-a-uuid")),
            "reference with NO_ACTION" to (body(ids) + ("outcomeRefId" to UUID.randomUUID()))
        )

        variants.forEach { (label, request) ->
            bulk(request).andExpect(status().isBadRequest)

            assertEquals(before, rows(ids), "$label must not change any report")
            assertEquals(0, triage.auditCount(), "$label must not write an audit row")
        }
    }

    @Test
    fun `no token is a 401`() {
        bulk(body(listOf(claimedByFirst())), token = null).andExpect(status().isUnauthorized)

        assertEquals(0, triage.auditCount())
    }

    // ---- D-14 ----

    @Test
    fun `no bulk body error body or audit column contains the reporter id or email`() {
        val ids = listOf(claimedByFirst(), claimedByFirst())
        val ok = bulk(body(ids)).andExpect(status().isOk).andReturn()
        val conflict = bulk(body(ids)).andExpect(status().isConflict).andReturn()

        val audit = jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java).joinToString("\n")
        listOf(ok.response.contentAsString, conflict.response.contentAsString, audit).forEach { text ->
            assertFalse(text.contains(reporterId.toString()), "the reporter id must not appear")
            assertFalse(text.contains(CANARY_EMAIL), "the reporter email must not appear")
        }
    }

    // ---- races (service level, two threads) ----

    private fun principalOf(email: String): AdminPrincipal {
        val admin = support.createAdmin(email = email)
        return AdminPrincipal(admin.id!!, admin.email, UUID.randomUUID())
    }

    private fun conflictCode(failure: Throwable?, round: Int): String {
        assertTrue(failure is AdminConflictException, "round $round: the loser must be a conflict but was $failure")
        return (failure as AdminConflictException).code
    }

    private fun resolveActions(ids: List<UUID>): List<String> = jdbcTemplate.queryForList(
        "SELECT target_id FROM admin_audit_log WHERE action IN ('REPORT_RESOLVED', 'REPORT_DISMISSED') ORDER BY id",
        String::class.java
    ).filterNotNull().filter { it in ids.map(UUID::toString) }

    @Test
    fun `overlapping bulks with ids in opposite order never deadlock and exactly one wins`() {
        val admin = principalOf("bulk-racer@example.com")

        repeat(5) { round ->
            val reported = triage.seedUser("race-reported-$round")
            val ids = (1..4).map {
                triage.seedInReview(reported, admin.adminId, support.clock.instant())
            }.sorted()

            val results = triage.race(
                { runCatching { triageService.bulkResolve(admin, ids, ReportOutcome.NO_ACTION, null, "asc $round", AdminRequestMeta.SYSTEM) } },
                { runCatching { triageService.bulkResolve(admin, ids.reversed(), ReportOutcome.NO_ACTION, null, "desc $round", AdminRequestMeta.SYSTEM) } }
            )

            assertEquals(1, results.count { it.isSuccess }, "round $round: exactly one bulk must win but results were $results")
            val loser = results.single { it.isFailure }
            assertEquals("REPORT_NOT_RESOLVABLE", conflictCode(loser.exceptionOrNull(), round))
            rows(ids).forEach { assertEquals("RESOLVED", it["status"], "round $round: every report is resolved by the winner") }
            val audited = resolveActions(ids)
            assertEquals(ids.size, audited.size, "round $round: one audit row per report")
            assertEquals(ids.map { it.toString() }.toSet(), audited.toSet())
        }
    }

    @Test
    fun `a resolve racing a takeover of a stale claim leaves exactly one winner and a consistent row`() {
        val a = principalOf("resolver-a@example.com")
        val b = principalOf("taker-b@example.com")

        repeat(5) { round ->
            val claimedAt = support.clock.instant().minus(Duration.ofMinutes(241))
            val reportId = triage.seedInReview(triage.seedUser("stale-reported-$round"), a.adminId, claimedAt)

            val results = triage.race(
                { runCatching { triageService.resolve(a, reportId, ReportOutcome.NO_ACTION, null, "resolve $round", AdminRequestMeta.SYSTEM) } },
                { runCatching { triageService.takeOver(b, reportId, "takeover $round", AdminRequestMeta.SYSTEM) } }
            )

            val resolveResult = results[0]
            val takeoverResult = results[1]
            assertEquals(1, results.count { it.isSuccess }, "round $round: exactly one call must win but results were $results")

            val row = triage.reportRow(reportId)
            val audit = jdbcTemplate.queryForList(
                "SELECT action FROM admin_audit_log WHERE target_id = ? AND action IN ('REPORT_RESOLVED', 'REPORT_TAKEN_OVER')",
                String::class.java, reportId.toString()
            )
            if (resolveResult.isSuccess) {
                assertEquals("REPORT_NOT_IN_REVIEW", conflictCode(takeoverResult.exceptionOrNull(), round))
                assertEquals("RESOLVED", row["status"], "round $round: resolve won")
                assertEquals(a.adminId, row["resolved_by_admin_id"])
                assertEquals(listOf("REPORT_RESOLVED"), audit)
            } else {
                assertEquals("REPORT_NOT_RESOLVABLE", conflictCode(resolveResult.exceptionOrNull(), round))
                assertEquals("IN_REVIEW", row["status"], "round $round: takeover won")
                assertEquals(b.adminId, row["claimed_by_admin_id"])
                assertEquals(listOf("REPORT_TAKEN_OVER"), audit)
            }
        }
    }

    private companion object {
        const val CANARY_EMAIL = "canary-bulk-reporter-77c1@example.com"
    }
}
