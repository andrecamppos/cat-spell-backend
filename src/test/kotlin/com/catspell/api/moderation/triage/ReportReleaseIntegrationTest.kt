package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import java.util.UUID

/**
 * RPT-02 / D-06 / D-16: `POST /api/admin/reports/{id}/release`. The admin who holds the claim returns the report to OPEN and
 * exactly one REPORT_RELEASED audit row commits with it. Anyone else, and any report that is not IN_REVIEW, is a 409
 * REPORT_NOT_CLAIMED_BY_YOU that changes nothing and writes no audit row.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportReleaseIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var first: AdminSeed
    private lateinit var second: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        first = support.authenticated("first@example.com")
        second = support.authenticated("second@example.com")
    }

    private fun act(action: String, id: Any, body: Map<String, Any?>, token: String? = first.token): ResultActions {
        val request = post("/api/admin/reports/$id/$action")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun claimedByFirst(): UUID =
        triage.seedInReview(triage.seedUser("reported"), first.admin.id!!, ADMIN_TEST_ANCHOR)

    // ---- tracer ----

    @Test
    fun `the claimer releases a report to OPEN and one audit row commits with it`() {
        val reportId = claimedByFirst()
        val reason = "Cannot handle this one"

        val response = act("release", reportId, mapOf("reason" to reason)).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals(reportId.toString(), body["reportId"].asText())
        assertEquals("OPEN", body["status"].asText())
        assertEquals(true, body["claimedByAdminId"].isNull)
        assertEquals(true, body["claimedAt"].isNull)

        val row = triage.reportRow(reportId)
        assertEquals("OPEN", row["status"])
        assertNull(row["claimed_by_admin_id"])
        assertNull(row["claimed_at"])

        val audit = triage.auditRows("REPORT_RELEASED")
        assertEquals(1, audit.size)
        assertEquals(first.admin.id.toString(), audit.single()["actor_admin_id"].toString())
        assertEquals(reason, audit.single()["reason"])
        assertEquals("REPORT", audit.single()["target_type"])
        assertEquals(reportId.toString(), audit.single()["target_id"])
    }

    @Test
    fun `after a release the other admin can claim the same report`() {
        val reportId = claimedByFirst()

        act("release", reportId, mapOf("reason" to "back to the queue")).andExpect(status().isOk)
        act("claim", reportId, mapOf("reason" to "mine now"), second.token)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("IN_REVIEW"))
            .andExpect(jsonPath("$.claimedByAdminId").value(second.admin.id.toString()))

        assertEquals(second.admin.id, triage.reportRow(reportId)["claimed_by_admin_id"])
    }

    // ---- refusals write nothing ----

    @Test
    fun `another admin releasing the claim is a 409 REPORT_NOT_CLAIMED_BY_YOU with no change and no audit row`() {
        val reportId = claimedByFirst()
        val before = triage.reportRow(reportId)

        act("release", reportId, mapOf("reason" to "stealing"), second.token)
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REPORT_NOT_CLAIMED_BY_YOU"))

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `releasing an open or a resolved report is a 409 REPORT_NOT_CLAIMED_BY_YOU`() {
        val reported = triage.seedUser("reported")
        val open = triage.seedOpen(reported)
        val resolved = triage.seedResolved(reported, first.admin.id!!, "NO_ACTION", ADMIN_TEST_ANCHOR.minusSeconds(600))

        listOf(open, resolved).forEach { id ->
            val before = triage.reportRow(id)

            act("release", id, mapOf("reason" to "nothing to release"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("REPORT_NOT_CLAIMED_BY_YOU"))

            assertEquals(before, triage.reportRow(id), "a refused release must not touch report $id")
        }
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `an unknown report id is a 404 and writes no audit row`() {
        act("release", UUID.randomUUID(), mapOf("reason" to "nobody home")).andExpect(status().isNotFound)

        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a missing null empty blank or oversized reason is a 400 with no change and no audit row`() {
        val reportId = claimedByFirst()
        val before = triage.reportRow(reportId)
        val variants: List<Map<String, Any?>> = listOf(
            emptyMap(),
            mapOf("reason" to null),
            mapOf("reason" to ""),
            mapOf("reason" to "   \t "),
            mapOf("reason" to "r".repeat(1001))
        )

        variants.forEach { body ->
            act("release", reportId, body).andExpect(status().isBadRequest)

            assertEquals(before, triage.reportRow(reportId), "rejected body $body must not change the report")
            assertEquals(0, triage.auditCount(), "rejected body $body must not write an audit row")
        }
    }

    @Test
    fun `a path id that is not a UUID is a 400 and no token is a 401`() {
        val reportId = claimedByFirst()
        val before = triage.reportRow(reportId)

        act("release", "not-a-uuid", mapOf("reason" to "bad id")).andExpect(status().isBadRequest)
        act("release", reportId, mapOf("reason" to "anonymous"), token = null).andExpect(status().isUnauthorized)

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())
    }
}
