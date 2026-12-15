package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * RPT-03 / D-13 / D-14 / D-15 / D-16: `POST /api/admin/reports/{id}/reveal-reporter`. Any signed-in admin reveals one report's
 * reporter with a mandatory reason; the call is uncached, writes exactly one REPORTER_REVEALED audit row that carries no
 * identity, answers a null reporter (not 404) for a deleted account, and has no bulk, per-group or per-user variant.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportReporterRevealIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var users: SanctionTestSupport
    private lateinit var first: AdminSeed
    private lateinit var second: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        first = support.authenticated("first@example.com")
        second = support.authenticated("second@example.com")
    }

    private fun reveal(id: Any, body: Map<String, Any?>, token: String? = first.token): ResultActions {
        val request = post("/api/admin/reports/$id/reveal-reporter")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun revealedRows(): List<Map<String, Any?>> = triage.auditRows("REPORTER_REVEALED")

    private fun auditText(): String =
        jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java).joinToString("\n")

    private class Reported(val reporterId: UUID, val email: String, val displayName: String, val reportId: UUID)

    /** A report filed by a real reporter with a profile; [status] decides the report state. */
    private fun reportFiledByProfiledReporter(tag: String, status: String = "OPEN"): Reported {
        val email = "reporter-$tag@example.com"
        val displayName = "Reveal Reporter $tag"
        val reporter = users.registerVerifiedUser(email)
        users.createProfile(reporter.token, displayName, "FEMALE")
        val reportedId = triage.seedUser("reported")
        val reportId = when (status) {
            "IN_REVIEW" -> triage.seedReport(
                reportedId, reporter.id, status = "IN_REVIEW", claimedByAdminId = second.admin.id!!, claimedAt = ADMIN_TEST_ANCHOR
            )
            "RESOLVED" -> triage.seedReport(
                reportedId, reporter.id, status = "RESOLVED", claimedByAdminId = second.admin.id!!,
                claimedAt = ADMIN_TEST_ANCHOR.minusSeconds(60), resolvedByAdminId = second.admin.id!!,
                resolvedAt = ADMIN_TEST_ANCHOR, outcome = "NO_ACTION", resolutionReason = "seeded"
            )
            else -> triage.seedReport(reportedId, reporter.id)
        }
        return Reported(reporter.id, email, displayName, reportId)
    }

    // ---- tracer ----

    @Test
    fun `reveal returns the reporter, is uncached and writes one audit row that carries no identity`() {
        val report = reportFiledByProfiledReporter("a")
        val reason = "Need to contact the reporter about the evidence"

        val response = reveal(report.reportId, mapOf("reason" to reason)).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals(report.reportId.toString(), body["reportId"].asText())
        assertEquals(report.reporterId.toString(), body["reporter"]["userId"].asText())
        assertEquals(report.email, body["reporter"]["email"].asText())
        assertEquals(report.displayName, body["reporter"]["displayName"].asText())
        assertTrue(response.response.getHeader("Cache-Control")!!.contains("no-store"))

        val audit = revealedRows()
        assertEquals(1, audit.size)
        val row = audit.single()
        assertEquals(first.admin.id.toString(), row["actor_admin_id"].toString())
        assertEquals(reason, row["reason"])
        assertEquals("REPORT", row["target_type"])
        assertEquals(report.reportId.toString(), row["target_id"])
        assertEquals("reporterDeleted=false", row["details"])
        assertEquals("SUCCESS", row["outcome"])

        val text = auditText()
        listOf(report.reporterId.toString(), report.email, report.displayName).forEach {
            assertFalse(text.contains(it), "no admin_audit_log column may contain the reporter's identity ($it)")
        }
    }

    @Test
    fun `reveal works for an open an in review and a resolved report and for an admin who never claimed it`() {
        listOf("OPEN", "IN_REVIEW", "RESOLVED").forEach { status ->
            val report = reportFiledByProfiledReporter(status.lowercase().replace('_', '-'), status)
            val before = triage.reportRow(report.reportId)

            reveal(report.reportId, mapOf("reason" to "check $status"), first.token)
                .andExpect(status().isOk)
                .andReturn().response.contentAsString
                .also { assertTrue(it.contains(report.email), "$status report reveals its reporter") }

            assertEquals(before, triage.reportRow(report.reportId), "reveal must leave the $status report byte-identical")
        }
        assertEquals(3, revealedRows().size)
    }

    @Test
    fun `two reveals of one report write two audit rows`() {
        val report = reportFiledByProfiledReporter("twice")

        reveal(report.reportId, mapOf("reason" to "first look")).andExpect(status().isOk)
        reveal(report.reportId, mapOf("reason" to "second look"), second.token).andExpect(status().isOk)

        val audit = revealedRows()
        assertEquals(2, audit.size)
        assertEquals(setOf("first look", "second look"), audit.map { it["reason"] as String }.toSet())
        assertEquals(
            setOf(first.admin.id.toString(), second.admin.id.toString()),
            audit.map { it["actor_admin_id"].toString() }.toSet()
        )
    }

    @Test
    fun `a reporter without a profile has a null display name`() {
        val reporter = users.registerVerifiedUser("no-profile-reporter@example.com")
        val reportId = triage.seedReport(triage.seedUser("reported"), reporter.id)

        val body = objectMapper.readTree(
            reveal(reportId, mapOf("reason" to "no profile")).andExpect(status().isOk).andReturn().response.contentAsString
        )

        assertEquals(reporter.id.toString(), body["reporter"]["userId"].asText())
        assertEquals("no-profile-reporter@example.com", body["reporter"]["email"].asText())
        assertTrue(body["reporter"]["displayName"].isNull)
    }

    @Test
    fun `a report whose reporter was deleted answers 200 with a null reporter and still writes one audit row`() {
        val reportId = triage.seedOrphanReport(triage.seedUser("reported"))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports WHERE id = ? AND reporter_id IS NOT NULL", Int::class.java, reportId))

        val response = reveal(reportId, mapOf("reason" to "reporter account is gone")).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals(reportId.toString(), body["reportId"].asText())
        assertTrue(body["reporter"].isNull)
        assertTrue(response.response.getHeader("Cache-Control")!!.contains("no-store"))
        val audit = revealedRows()
        assertEquals(1, audit.size)
        assertEquals("reporterDeleted=true", audit.single()["details"])
        assertEquals(reportId.toString(), audit.single()["target_id"])
    }

    @Test
    fun `a reporter set to NULL after filing reads as a deleted reporter`() {
        val report = reportFiledByProfiledReporter("deleted-later")
        jdbcTemplate.update("UPDATE reports SET reporter_id = NULL WHERE id = ?", report.reportId)

        val body = objectMapper.readTree(
            reveal(report.reportId, mapOf("reason" to "after deletion")).andExpect(status().isOk).andReturn().response.contentAsString
        )

        assertTrue(body["reporter"].isNull)
        assertEquals("reporterDeleted=true", revealedRows().single()["details"])
        assertFalse(auditText().contains(report.email))
    }

    // ---- refusals write nothing ----

    @Test
    fun `an unknown report is a 404 and writes no audit row`() {
        reveal(UUID.randomUUID(), mapOf("reason" to "nobody home")).andExpect(status().isNotFound)

        assertEquals(0, revealedRows().size)
        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `a missing null empty blank or oversized reason is a 400 with no audit row and no change`() {
        val report = reportFiledByProfiledReporter("badreason")
        val before = triage.reportRow(report.reportId)
        val variants: List<Map<String, Any?>> = listOf(
            emptyMap(),
            mapOf("reason" to null),
            mapOf("reason" to ""),
            mapOf("reason" to "   \t "),
            mapOf("reason" to "r".repeat(1001))
        )

        variants.forEach { body ->
            val content = reveal(report.reportId, body).andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertFalse(content.contains(report.email), "a 400 body must not carry the reporter")
            assertEquals(before, triage.reportRow(report.reportId), "rejected body $body must not change the report")
            assertEquals(0, revealedRows().size, "rejected body $body must not write a REPORTER_REVEALED row")
        }
        reveal(report.reportId, mapOf("reason" to "r".repeat(1000))).andExpect(status().isOk)
        assertEquals(1, revealedRows().size)
    }

    @Test
    fun `a path id that is not a UUID is a 400 and no token or an app user token is a 401`() {
        val report = reportFiledByProfiledReporter("auth")
        val appUser = users.registerVerifiedUser("app-user-reveal@example.com")
        val before = triage.reportRow(report.reportId)

        reveal("not-a-uuid", mapOf("reason" to "bad id")).andExpect(status().isBadRequest)
        reveal(report.reportId, mapOf("reason" to "anonymous"), token = null).andExpect(status().isUnauthorized)
        reveal(report.reportId, mapOf("reason" to "app user"), token = appUser.token).andExpect(status().isUnauthorized)

        assertEquals(before, triage.reportRow(report.reportId))
        assertEquals(0, revealedRows().size)
    }

    // ---- no bulk, per-group or per-user reveal ----

    @Test
    fun `there is no bulk per-group or per-user reveal route and a GET never reveals`() {
        val report = reportFiledByProfiledReporter("nobulk")
        val reportedId = UUID.randomUUID()
        val paths = listOf(
            "/api/admin/reports/reveal-reporter",
            "/api/admin/reports/groups/$reportedId/reveal-reporter",
            "/api/admin/reports/bulk-reveal",
            "/api/admin/users/$reportedId/reveal-reporter"
        )

        paths.forEach { path ->
            val result = mockMvc.perform(
                post(path).header("Authorization", support.bearer(first.token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("reason" to "harvest", "reportIds" to listOf(report.reportId))))
            ).andReturn().response
            assertNotEquals(200, result.status, "POST $path must never answer 200")
            assertFalse(result.contentAsString.contains(report.email))
        }
        val getResult = mockMvc.perform(
            get("/api/admin/reports/${report.reportId}/reveal-reporter").header("Authorization", support.bearer(first.token))
        ).andReturn().response
        assertNotEquals(200, getResult.status)

        assertEquals(0, revealedRows().size)
    }
}
