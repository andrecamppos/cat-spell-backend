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
import java.util.UUID

/**
 * RPT-02 / D-01 / D-02 / D-04 / D-14 / D-16: `POST /api/admin/reports/{id}/resolve` and `/dismiss`. The admin who holds the
 * claim closes the report with a recorded outcome and exactly one audit row commits with it. Anyone else, and any report that
 * is not IN_REVIEW, is a 409 REPORT_NOT_RESOLVABLE that changes nothing and writes no audit row. Resolve is record-only.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportResolveIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var first: AdminSeed
    private lateinit var second: AdminSeed
    private lateinit var reporterId: UUID
    private lateinit var reportedId: UUID

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        first = support.authenticated("first@example.com")
        second = support.authenticated("second@example.com")
        reporterId = triage.seedUser("canary", email = CANARY_EMAIL)
        reportedId = triage.seedUser("reported")
    }

    private fun act(action: String, id: Any, body: Map<String, Any?>, token: String? = first.token): ResultActions {
        val request = post("/api/admin/reports/$id/$action")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun resolve(id: Any, body: Map<String, Any?>, token: String? = first.token) = act("resolve", id, body, token)

    private fun claimedByFirst(): UUID =
        triage.seedReport(
            reportedId,
            reporterId = reporterId,
            status = "IN_REVIEW",
            claimedByAdminId = first.admin.id!!,
            claimedAt = ADMIN_TEST_ANCHOR
        )

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    // ---- tracer ----

    @Test
    fun `the claimer resolves a report and one REPORT_RESOLVED audit row commits with it`() {
        val reportId = claimedByFirst()
        val reason = "  Reviewed, nothing to act on  "

        val response = resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to reason)).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals(reportId.toString(), body["reportId"].asText())
        assertEquals("RESOLVED", body["status"].asText())
        assertEquals("NO_ACTION", body["outcome"].asText())
        assertEquals(true, body["outcomeRefId"].isNull)

        val row = triage.reportRow(reportId)
        assertEquals("RESOLVED", row["status"])
        assertEquals("NO_ACTION", row["outcome"])
        assertEquals(first.admin.id, row["resolved_by_admin_id"])
        assertEquals(ADMIN_TEST_ANCHOR, (row["resolved_at"] as Timestamp).toInstant())
        assertEquals("Reviewed, nothing to act on", row["resolution_reason"])
        assertEquals(first.admin.id, row["claimed_by_admin_id"], "the claim stays as claim history")
        assertEquals(ADMIN_TEST_ANCHOR, (row["claimed_at"] as Timestamp).toInstant())

        val audit = triage.auditRows("REPORT_RESOLVED")
        assertEquals(1, audit.size)
        val entry = audit.single()
        assertEquals(first.admin.id.toString(), entry["actor_admin_id"].toString())
        assertEquals("Reviewed, nothing to act on", entry["reason"])
        assertEquals("REPORT", entry["target_type"])
        assertEquals(reportId.toString(), entry["target_id"])
        assertEquals(true, entry["details"].toString().contains("outcome=NO_ACTION"))
        assertEquals(0, triage.auditRows("REPORT_DISMISSED").size)
    }

    @Test
    fun `resolve is record-only and changes no warning sanction or user row`() {
        val reportId = claimedByFirst()
        val userBefore = jdbcTemplate.queryForMap("SELECT * FROM users WHERE id = ?", reportedId)
        val warningsBefore = count("user_warnings")
        val sanctionsBefore = count("user_sanctions")

        resolve(reportId, mapOf("outcome" to "BANNED", "reason" to "ban was applied elsewhere")).andExpect(status().isOk)

        assertEquals(warningsBefore, count("user_warnings"))
        assertEquals(sanctionsBefore, count("user_sanctions"))
        assertEquals(userBefore, jdbcTemplate.queryForMap("SELECT * FROM users WHERE id = ?", reportedId))
    }

    @Test
    fun `WARNED with a reference to a real warning of the reported user stores the reference`() {
        val reportId = claimedByFirst()
        val warningId = warnReportedUser()

        resolve(reportId, mapOf("outcome" to "WARNED", "outcomeRefId" to warningId, "reason" to "warned the user"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.outcomeRefId").value(warningId.toString()))

        assertEquals(warningId, triage.reportRow(reportId)["outcome_ref_id"])
    }

    private fun warnReportedUser(): UUID {
        val response = mockMvc.perform(
            post("/api/admin/users/$reportedId/warn")
                .header("Authorization", support.bearer(first.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "SPAM", "reason" to "spam warning")))
        ).andExpect(status().isOk).andReturn()
        return UUID.fromString(objectMapper.readTree(response.response.contentAsString)["warningId"].asText())
    }

    // ---- refusals write nothing ----

    @Test
    fun `an OPEN report an other-admin claim a released report and a resolved report are 409 REPORT_NOT_RESOLVABLE`() {
        val open = triage.seedOpen(reportedId)
        val foreign = triage.seedInReview(reportedId, second.admin.id!!, ADMIN_TEST_ANCHOR)
        val released = claimedByFirst()
        act("release", released, mapOf("reason" to "back to the queue")).andExpect(status().isOk)
        val resolved = triage.seedResolved(reportedId, first.admin.id!!, "NO_ACTION", ADMIN_TEST_ANCHOR.minusSeconds(600))
        val auditBefore = triage.auditCount()

        listOf(open, foreign, released, resolved).forEach { id ->
            val before = triage.reportRow(id)

            resolve(id, mapOf("outcome" to "NO_ACTION", "reason" to "not mine to close"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("REPORT_NOT_RESOLVABLE"))

            assertEquals(before, triage.reportRow(id), "a refused resolve must not touch report $id")
        }
        assertEquals(auditBefore, triage.auditCount(), "refusals write no audit row")
    }

    @Test
    fun `resolving the same report twice leaves the first resolution untouched`() {
        val reportId = claimedByFirst()
        resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to "first")).andExpect(status().isOk)
        val before = triage.reportRow(reportId)

        resolve(reportId, mapOf("outcome" to "WARNED", "reason" to "second"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("REPORT_NOT_RESOLVABLE"))

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(1, triage.auditRows("REPORT_RESOLVED").size)
    }

    @Test
    fun `an unknown report id is a 404 and writes no audit row`() {
        resolve(UUID.randomUUID(), mapOf("outcome" to "NO_ACTION", "reason" to "nobody home")).andExpect(status().isNotFound)

        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `invalid bodies are a 400 that changes nothing`() {
        val reportId = claimedByFirst()
        val before = triage.reportRow(reportId)
        val bodies: List<Pair<String, Map<String, Any?>>> = listOf(
            "missing outcome" to mapOf("reason" to "r"),
            "null outcome" to mapOf("outcome" to null, "reason" to "r"),
            "unknown outcome" to mapOf("outcome" to "EXPLODED", "reason" to "r"),
            "missing reason" to mapOf("outcome" to "NO_ACTION"),
            "null reason" to mapOf("outcome" to "NO_ACTION", "reason" to null),
            "empty reason" to mapOf("outcome" to "NO_ACTION", "reason" to ""),
            "blank reason" to mapOf("outcome" to "NO_ACTION", "reason" to "   \t "),
            "1001 character reason" to mapOf("outcome" to "NO_ACTION", "reason" to "r".repeat(1001)),
            "non-UUID reference" to mapOf("outcome" to "WARNED", "outcomeRefId" to "not-a-uuid", "reason" to "r"),
            "reference with NO_ACTION" to mapOf("outcome" to "NO_ACTION", "outcomeRefId" to UUID.randomUUID(), "reason" to "r"),
            "reference with DISMISSED" to mapOf("outcome" to "DISMISSED", "outcomeRefId" to UUID.randomUUID(), "reason" to "r")
        )

        bodies.forEach { (label, body) ->
            resolve(reportId, body).andExpect(status().isBadRequest)

            assertEquals(before, triage.reportRow(reportId), "$label must not change the report")
            assertEquals(0, triage.auditCount(), "$label must not write an audit row")
        }
    }

    @Test
    fun `a path id that is not a UUID is a 400`() {
        resolve("not-a-uuid", mapOf("outcome" to "NO_ACTION", "reason" to "bad id")).andExpect(status().isBadRequest)

        assertEquals(0, triage.auditCount())
    }

    @Test
    fun `no token and an app-user token are a 401`() {
        val reportId = claimedByFirst()
        val before = triage.reportRow(reportId)
        val appUser = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate).registerVerifiedUser("app-user@example.com")

        resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to "anonymous"), token = null).andExpect(status().isUnauthorized)
        resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to "app user"), token = appUser.token).andExpect(status().isUnauthorized)

        assertEquals(before, triage.reportRow(reportId))
        assertEquals(0, triage.auditCount())
    }

    // ---- D-14: the reporter never leaves ----

    @Test
    fun `no resolve body conflict body or audit column contains the reporter id or email`() {
        val reportId = claimedByFirst()
        val ok = resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to "anonymous resolve")).andExpect(status().isOk).andReturn()
        val conflict = resolve(reportId, mapOf("outcome" to "NO_ACTION", "reason" to "again")).andExpect(status().isConflict).andReturn()

        val audit = jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java).joinToString("\n")
        listOf(ok.response.contentAsString, conflict.response.contentAsString, audit).forEach { text ->
            assertFalse(text.contains(reporterId.toString()), "the reporter id must not appear")
            assertFalse(text.contains(CANARY_EMAIL), "the reporter email must not appear")
        }
    }

    // ---- dismiss ----

    @Test
    fun `dismiss ends RESOLVED with outcome DISMISSED and writes one REPORT_DISMISSED row`() {
        val reportId = claimedByFirst()

        val response = act("dismiss", reportId, mapOf("reason" to "Not a violation")).andExpect(status().isOk).andReturn()
        val body = objectMapper.readTree(response.response.contentAsString)

        assertEquals("RESOLVED", body["status"].asText())
        assertEquals("DISMISSED", body["outcome"].asText())
        val row = triage.reportRow(reportId)
        assertEquals("RESOLVED", row["status"])
        assertEquals("DISMISSED", row["outcome"])
        assertEquals("Not a violation", row["resolution_reason"])
        assertEquals(1, triage.auditRows("REPORT_DISMISSED").size)
        assertEquals(0, triage.auditRows("REPORT_RESOLVED").size)
    }

    @Test
    fun `resolve with outcome DISMISSED behaves like dismiss`() {
        val reportId = claimedByFirst()

        resolve(reportId, mapOf("outcome" to "DISMISSED", "reason" to "Not a violation")).andExpect(status().isOk)

        assertEquals("DISMISSED", triage.reportRow(reportId)["outcome"])
        assertEquals(1, triage.auditRows("REPORT_DISMISSED").size)
        assertEquals(0, triage.auditRows("REPORT_RESOLVED").size)
    }

    @Test
    fun `dismiss refusals are 400 409 and 404 and the status column only holds the three known values`() {
        val reportId = claimedByFirst()
        val foreign = triage.seedInReview(reportedId, second.admin.id!!, ADMIN_TEST_ANCHOR)
        val open = triage.seedOpen(reportedId)

        act("dismiss", reportId, emptyMap()).andExpect(status().isBadRequest)
        act("dismiss", foreign, mapOf("reason" to "not mine"))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("REPORT_NOT_RESOLVABLE"))
        act("dismiss", open, mapOf("reason" to "still open"))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("REPORT_NOT_RESOLVABLE"))
        act("dismiss", UUID.randomUUID(), mapOf("reason" to "nobody")).andExpect(status().isNotFound)
        assertEquals(0, triage.auditCount(), "refusals write no audit row")
        act("dismiss", reportId, mapOf("reason" to "ok")).andExpect(status().isOk)

        assertEquals(
            0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports WHERE status NOT IN ('OPEN', 'IN_REVIEW', 'RESOLVED')", Int::class.java)
        )
        assertEquals(1, triage.auditCount())
    }

    private companion object {
        const val CANARY_EMAIL = "canary-reporter-5f3a@example.com"
    }
}
