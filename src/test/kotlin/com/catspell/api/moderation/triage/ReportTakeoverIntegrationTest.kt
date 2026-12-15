package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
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
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * RPT-02 / D-06 / D-16: `POST /api/admin/reports/{id}/takeover` under the default 240 minute TTL. The stale boundary is exact
 * under the injected clock: a claim one second younger than the TTL is refused, a claim exactly one TTL old is taken over.
 * The claim age is set by seeding `claimed_at` relative to the fixed clock anchor (moving the clock four hours would also
 * expire the admin access tokens). Refusals change nothing and write no audit row.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportTakeoverIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var adminA: AdminSeed
    private lateinit var adminB: AdminSeed
    private lateinit var adminC: AdminSeed

    private val ttl: Duration = Duration.ofMinutes(240)

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        adminA = support.authenticated("a@example.com")
        adminB = support.authenticated("b@example.com")
        adminC = support.authenticated("c@example.com")
    }

    private fun act(action: String, id: Any, body: Map<String, Any?>, token: String? = adminB.token): ResultActions {
        val request = post("/api/admin/reports/$id/$action")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    /** A report claimed by admin A at the clock anchor minus [age]. */
    private fun claimedByA(age: Duration): UUID =
        triage.seedInReview(triage.seedUser("reported"), adminA.admin.id!!, ADMIN_TEST_ANCHOR.minus(age))

    @Test
    fun `a claim exactly one TTL old is taken over and one second younger is refused`() {
        val reportId = claimedByA(ttl.minusSeconds(1))
        val before = triage.reportRow(reportId)

        act("takeover", reportId, mapOf("reason" to "too early"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REPORT_CLAIM_NOT_STALE"))

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())

        // The same report one second later is exactly one TTL old.
        support.clock.advance(Duration.ofSeconds(1))
        val response = act("takeover", reportId, mapOf("reason" to "abandoned claim")).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals("IN_REVIEW", body["status"].asText())
        assertEquals(adminB.admin.id.toString(), body["claimedByAdminId"].asText())
        val row = triage.reportRow(reportId)
        assertEquals("IN_REVIEW", row["status"])
        assertEquals(adminB.admin.id, row["claimed_by_admin_id"])
        assertEquals(support.clock.instant(), (row["claimed_at"] as Timestamp).toInstant())

        val audit = triage.auditRows("REPORT_TAKEN_OVER")
        assertEquals(1, audit.size)
        assertEquals(adminB.admin.id.toString(), audit.single()["actor_admin_id"].toString())
        assertEquals("abandoned claim", audit.single()["reason"])
        assertEquals("REPORT", audit.single()["target_type"])
        assertEquals(reportId.toString(), audit.single()["target_id"])
    }

    @Test
    fun `an immediate second takeover is refused as not stale and the first holder cannot release`() {
        val reportId = claimedByA(ttl)

        act("takeover", reportId, mapOf("reason" to "first takeover")).andExpect(status().isOk)
        val afterFirst = triage.reportRow(reportId)

        act("takeover", reportId, mapOf("reason" to "second takeover"), adminC.token)
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REPORT_CLAIM_NOT_STALE"))
        act("release", reportId, mapOf("reason" to "no longer mine"), adminA.token)
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REPORT_NOT_CLAIMED_BY_YOU"))

        assertEquals(afterFirst, triage.reportRow(reportId))
        assertEquals(1, triage.auditCount())
    }

    @Test
    fun `taking over an open or a resolved report is a 409 REPORT_NOT_IN_REVIEW`() {
        val reported = triage.seedUser("reported")
        val open = triage.seedOpen(reported)
        val resolved = triage.seedResolved(reported, adminA.admin.id!!, "NO_ACTION", ADMIN_TEST_ANCHOR.minus(ttl).minusSeconds(600))

        listOf(open, resolved).forEach { id ->
            val before = triage.reportRow(id)

            act("takeover", id, mapOf("reason" to "not claimed"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("REPORT_NOT_IN_REVIEW"))

            assertEquals(before, triage.reportRow(id), "a refused takeover must not touch report $id")
        }
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `the holder taking over its own stale claim refreshes claimed_at deliberately`() {
        val reportId = claimedByA(ttl.plusMinutes(30))

        act("takeover", reportId, mapOf("reason" to "still on it"), adminA.token).andExpect(status().isOk)

        val row = triage.reportRow(reportId)
        assertEquals(adminA.admin.id, row["claimed_by_admin_id"])
        assertEquals(ADMIN_TEST_ANCHOR, (row["claimed_at"] as Timestamp).toInstant())
        assertEquals(1, triage.auditRows("REPORT_TAKEN_OVER").size)
    }

    @Test
    fun `an unknown report id is a 404 and writes no audit row`() {
        act("takeover", UUID.randomUUID(), mapOf("reason" to "nobody home")).andExpect(status().isNotFound)

        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a missing null empty blank or oversized reason is a 400 with no change and no audit row`() {
        val reportId = claimedByA(ttl.plusMinutes(1))
        val before = triage.reportRow(reportId)
        val variants: List<Map<String, Any?>> = listOf(
            emptyMap(),
            mapOf("reason" to null),
            mapOf("reason" to ""),
            mapOf("reason" to "   \t "),
            mapOf("reason" to "r".repeat(1001))
        )

        variants.forEach { body ->
            act("takeover", reportId, body).andExpect(status().isBadRequest)

            assertEquals(before, triage.reportRow(reportId), "rejected body $body must not change the report")
            assertEquals(0, triage.auditCount(), "rejected body $body must not write an audit row")
        }
    }

    @Test
    fun `a path id that is not a UUID is a 400 and no token is a 401`() {
        val reportId = claimedByA(ttl.plusMinutes(1))
        val before = triage.reportRow(reportId)

        act("takeover", "not-a-uuid", mapOf("reason" to "bad id")).andExpect(status().isBadRequest)
        act("takeover", reportId, mapOf("reason" to "anonymous"), token = null).andExpect(status().isUnauthorized)

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())
    }
}
