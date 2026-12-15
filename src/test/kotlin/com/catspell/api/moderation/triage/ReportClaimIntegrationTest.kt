package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * RPT-02 / D-05 / D-14 / D-16: `POST /api/admin/reports/{id}/claim`. Tracer: an authenticated admin claims one OPEN report; the
 * row becomes IN_REVIEW with the admin and the injected clock time, and exactly one REPORT_CLAIMED audit row commits with it.
 * Hardening: every rejection is a clean 400, 401, 404 or 409 that changes nothing and writes no audit row, and no output of a
 * claim names the reporter.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportClaimIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        acting = support.authenticated("ops@example.com")
    }

    // ---- helpers ----

    private fun claim(id: Any, body: Map<String, Any?>, token: String? = acting.token): ResultActions {
        val request = post("/api/admin/reports/$id/claim")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun bodyOf(result: ResultActions): String = result.andReturn().response.contentAsString

    // ---- tracer ----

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
        assertEquals(ADMIN_TEST_ANCHOR, Instant.parse(body["claimedAt"].asText()))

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

    // ---- rejections write nothing ----

    @Test
    fun `an unknown report id is a 404 and writes no audit row`() {
        claim(UUID.randomUUID(), mapOf("reason" to "nobody home")).andExpect(status().isNotFound)

        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a report already in review or resolved is a 409 REPORT_NOT_OPEN and stays byte identical`() {
        val reported = triage.seedUser("reported")
        val otherAdmin = support.createAdmin(email = "other@example.com").id!!
        val inReview = triage.seedInReview(reported, otherAdmin, ADMIN_TEST_ANCHOR.minusSeconds(60))
        val resolved = triage.seedResolved(reported, otherAdmin, "NO_ACTION", ADMIN_TEST_ANCHOR.minusSeconds(600))

        listOf(inReview, resolved).forEach { id ->
            val before = triage.reportRow(id)

            claim(id, mapOf("reason" to "too late"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("REPORT_NOT_OPEN"))

            assertEquals(before, triage.reportRow(id), "a refused claim must not touch report $id")
        }
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a missing null empty blank or oversized reason is a 400 with no state change and no audit row`() {
        val reportId = triage.seedOpen(triage.seedUser("reported"))
        val before = triage.reportRow(reportId)
        val variants: List<Map<String, Any?>> = listOf(
            emptyMap(),
            mapOf("reason" to null),
            mapOf("reason" to ""),
            mapOf("reason" to "   \t "),
            mapOf("reason" to "r".repeat(1001))
        )

        variants.forEach { body ->
            claim(reportId, body).andExpect(status().isBadRequest)

            assertEquals(before, triage.reportRow(reportId), "rejected body $body must not change the report")
            assertEquals(0, triage.auditCount(), "rejected body $body must not write an audit row")
        }
    }

    @Test
    fun `no token and an app user token are both a 401`() {
        val reportId = triage.seedOpen(triage.seedUser("reported"))
        val appUser = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate).registerVerifiedUser("app-user@example.com")
        val before = triage.reportRow(reportId)

        claim(reportId, mapOf("reason" to "anonymous"), token = null).andExpect(status().isUnauthorized)
        claim(reportId, mapOf("reason" to "app user"), token = appUser.token).andExpect(status().isUnauthorized)

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a path id that is not a UUID is a 400`() {
        claim("not-a-uuid", mapOf("reason" to "bad id")).andExpect(status().isBadRequest)

        assertEquals(0, triage.auditCount())
    }

    // ---- D-14: the reporter never leaves through a claim ----

    @Test
    fun `no claim body error body or audit column contains the reporter id or email`() {
        val canaryEmail = "canary-reporter-7f3a91@example.com"
        val reporterId = triage.seedUser(email = canaryEmail)
        val reported = triage.seedUser("reported")
        val reportId = triage.seedReport(reported, reporterId = reporterId)

        val success = bodyOf(claim(reportId, mapOf("reason" to "secrecy check")).andExpect(status().isOk))
        val conflict = bodyOf(claim(reportId, mapOf("reason" to "second try")).andExpect(status().isConflict))
        val missing = bodyOf(claim(UUID.randomUUID(), mapOf("reason" to "unknown")).andExpect(status().isNotFound))
        val invalid = bodyOf(claim(reportId, mapOf("reason" to " ")).andExpect(status().isBadRequest))

        val audit = jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java)
        assertEquals(1, audit.size)
        (listOf(success, conflict, missing, invalid) + audit.filterNotNull()).forEach { output ->
            assertFalse(output.contains(reporterId.toString()), "output must not contain the reporter id: $output")
            assertFalse(output.contains(canaryEmail), "output must not contain the reporter email: $output")
            assertFalse(output.contains("canary-reporter"), "output must not contain any part of the reporter email: $output")
        }
    }

    // ---- photo reports are claimed like any other report ----

    @Test
    fun `claiming a photo report behaves like claiming a user report`() {
        val reported = triage.seedUser("photo-owner")
        val reportId = triage.seedReport(reported, photoType = "USER", photoId = UUID.randomUUID())

        claim(reportId, mapOf("reason" to "photo review"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("IN_REVIEW"))

        val row = triage.reportRow(reportId)
        assertEquals("IN_REVIEW", row["status"])
        assertEquals("USER", row["photo_type"])
        assertEquals(1, triage.auditRows("REPORT_CLAIMED").size)
    }
}
