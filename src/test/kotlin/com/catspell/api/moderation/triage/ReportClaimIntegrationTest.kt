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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp

/**
 * RPT-02 / D-05 / D-16: `POST /api/admin/reports/{id}/claim`. Tracer: an authenticated admin claims one OPEN report; the row
 * becomes IN_REVIEW with the admin and the injected clock time, and exactly one REPORT_CLAIMED audit row commits with it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportClaimIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        acting = support.authenticated("ops@example.com")
    }

    private fun claim(id: Any, body: Map<String, Any?>, token: String? = acting.token): ResultActions {
        val request = post("/api/admin/reports/$id/claim")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    @Test
    fun `an admin claims an open report and one audit row commits with it`() {
        val reported = triage.seedUser("reported")
        val reportId = triage.seedOpen(reported)
        val reason = "Taking this one"

        val response = claim(reportId, mapOf("reason" to reason)).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals(reportId.toString(), body["reportId"].asText())
        assertEquals("IN_REVIEW", body["status"].asText())
        assertEquals(acting.admin.id.toString(), body["claimedByAdminId"].asText())
        assertEquals(ADMIN_TEST_ANCHOR, java.time.Instant.parse(body["claimedAt"].asText()))

        val row = triage.reportRow(reportId)
        assertEquals("IN_REVIEW", row["status"])
        assertEquals(acting.admin.id, row["claimed_by_admin_id"])
        assertEquals(ADMIN_TEST_ANCHOR, (row["claimed_at"] as Timestamp).toInstant())

        val audit = triage.auditRows("REPORT_CLAIMED")
        assertEquals(1, audit.size)
        assertEquals(acting.admin.id.toString(), audit.single()["actor_admin_id"].toString())
        assertEquals(reason, audit.single()["reason"])
        assertEquals("REPORT", audit.single()["target_type"])
        assertEquals(reportId.toString(), audit.single()["target_id"])
    }
}
