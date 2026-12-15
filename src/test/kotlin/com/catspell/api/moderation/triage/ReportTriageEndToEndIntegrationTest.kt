package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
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
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * The whole of Phase 22 through real endpoints, with a canary reporter (D-14): user report, photo report, group list, detail,
 * claim, release, claim conflicts, warn linked to a report, resolve with a reference, photo removal that leaves its report open
 * (D-11), resolve PHOTO_REMOVED, bulk dismiss and the audited reveal. The full body of every admin call except the reveal is
 * collected, and at the end neither those bodies nor any `admin_audit_log` column may contain a reporter's id, email or display
 * name. Resolve never performs a warning, sanction or removal (D-01).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportTriageEndToEndIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client

    private lateinit var users: SanctionTestSupport
    private lateinit var photos: ModerationTestSupport
    private lateinit var adminA: AdminSeed
    private lateinit var adminB: AdminSeed

    /** The full response body of every admin call except the reveal, 4xx bodies included. */
    private val bodies = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        photos = ModerationTestSupport(jdbcTemplate, s3Client)
        adminA = support.authenticated("admin-a@example.com")
        adminB = support.authenticated("admin-b@example.com")
        bodies.clear()
    }

    // ---- helpers ----

    private fun adminGet(path: String, token: String = adminA.token, params: Map<String, String> = emptyMap()): MockHttpServletResponse {
        val request = get(path).header("Authorization", support.bearer(token))
        params.forEach { (name, value) -> request.param(name, value) }
        val response = mockMvc.perform(request).andReturn().response
        bodies += response.contentAsString
        return response
    }

    private fun adminPost(path: String, body: Map<String, Any?>, token: String = adminA.token, collect: Boolean = true): MockHttpServletResponse {
        val response = mockMvc.perform(
            post(path).header("Authorization", support.bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
        ).andReturn().response
        if (collect) bodies += response.contentAsString
        return response
    }

    private fun json(response: MockHttpServletResponse): JsonNode = objectMapper.readTree(response.contentAsString)

    private fun userReport(token: String, reportedId: UUID, category: String = "SPAM"): UUID {
        val response = mockMvc.perform(
            post("/api/reports").header("Authorization", "Bearer $token").contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf("reportedUserId" to reportedId.toString(), "category" to category, "details" to "e2e report", "alsoBlock" to false)
                    )
                )
        ).andReturn().response
        assertEquals(201, response.status, response.contentAsString)
        return UUID.fromString(json(response)["reportId"].asText())
    }

    private fun photoReport(token: String, photoType: String, photoId: UUID): UUID {
        val response = mockMvc.perform(
            post("/api/reports/photos").header("Authorization", "Bearer $token").contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf(
                            "photoType" to photoType, "photoId" to photoId.toString(), "category" to "INAPPROPRIATE_CONTENT",
                            "details" to "e2e photo report", "alsoBlock" to false
                        )
                    )
                )
        ).andReturn().response
        assertEquals(201, response.status, response.contentAsString)
        return UUID.fromString(json(response)["reportId"].asText())
    }

    private fun reportRow(id: UUID): Map<String, Any?> = jdbcTemplate.queryForMap("SELECT * FROM reports WHERE id = ?", id)

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun tableCount(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    // ---- the workflow ----

    @Test
    fun `the whole triage workflow leaves the reporter identity in the reveal response and nowhere else`() {
        val reporter1 = users.setupHumanUser("canary-reporter-one@example.com", "Canary Reporter Zed", "FEMALE")
        val reporter2 = users.setupHumanUser("canary-reporter-two@example.com", "Second Canary Quux", "MALE")
        val reported = users.setupUser("e2e-reported@example.com", "Reported Person", "FEMALE", "Whiskers")
        val userPhoto = photos.latestUserPhoto(reported.id)

        // (1) reports: one user report and one photo report from R1, three user reports from R2
        val r1User = userReport(reporter1.token, reported.id)
        val r1Photo = photoReport(reporter1.token, "user", userPhoto.id)
        val r2 = (1..3).map { userReport(reporter2.token, reported.id, "HARASSMENT") }
        val all = listOf(r1User, r1Photo) + r2

        // (2) group list and detail
        val groups = json(adminGet("/api/admin/reports/groups"))
        assertEquals(1, groups["items"].size())
        val group = groups["items"][0]
        assertEquals(reported.id.toString(), group["reportedUserId"].asText())
        assertEquals("Reported Person", group["displayName"].asText())
        assertEquals(5, group["openCount"].asInt())
        assertEquals(2, group["distinctReporterCount"].asInt())
        assertEquals(5L, group["categoryCounts"].properties().sumOf { it.value.asLong() })
        assertEquals(0, json(adminGet("/api/admin/reports/groups", params = mapOf("status" to "RESOLVED")))["items"].size())

        val detail = json(adminGet("/api/admin/reports/groups/${reported.id}"))
        assertEquals(5, detail["items"].size())
        val createdAt = detail["items"].toList().map { java.time.Instant.parse(it["createdAt"].asText()) }
        assertEquals(createdAt.sortedDescending(), createdAt, "reports are listed newest first")
        val photoRows = detail["items"].toList().filter { !it["photoType"].isNull }
        assertEquals(1, photoRows.size)
        assertEquals("user", photoRows.single()["photoType"].asText())
        assertEquals(userPhoto.id.toString(), photoRows.single()["photoId"].asText())

        // (3) claim, conflict, release, takeover-free hand-over, resolve conflict
        all.forEach { id ->
            assertEquals(200, adminPost("/api/admin/reports/$id/claim", mapOf("reason" to "taking the queue")).status)
        }
        val conflict = adminPost("/api/admin/reports/${r2[0]}/claim", mapOf("reason" to "me too"), adminB.token)
        assertEquals(409, conflict.status)
        assertEquals("REPORT_NOT_OPEN", json(conflict)["code"].asText())
        assertEquals(400, adminPost("/api/admin/reports/${r2[0]}/claim", mapOf("reason" to " ")).status)

        assertEquals(200, adminPost("/api/admin/reports/${r2[0]}/release", mapOf("reason" to "handing over")).status)
        assertEquals(200, adminPost("/api/admin/reports/${r2[0]}/claim", mapOf("reason" to "mine now"), adminB.token).status)
        val notYours = adminPost("/api/admin/reports/${r2[0]}/resolve", mapOf("outcome" to "NO_ACTION", "reason" to "not mine"))
        assertEquals(409, notYours.status)
        assertEquals("REPORT_NOT_RESOLVABLE", json(notYours)["code"].asText())
        assertEquals(
            200,
            adminPost("/api/admin/reports/${r2[0]}/resolve", mapOf("outcome" to "NO_ACTION", "reason" to "nothing to do"), adminB.token).status
        )

        // (4) warn linked to R1's user report, then resolve it WARNED with the warning id
        val warn = adminPost(
            "/api/admin/users/${reported.id}/warn",
            mapOf("reasonCode" to "SPAM", "reason" to "spam reports confirmed", "reportId" to r1User.toString())
        )
        assertEquals(200, warn.status, warn.contentAsString)
        val warningId = UUID.fromString(json(warn)["warningId"].asText())
        val warned = adminPost(
            "/api/admin/reports/$r1User/resolve",
            mapOf("outcome" to "WARNED", "outcomeRefId" to warningId.toString(), "reason" to "warned the user")
        )
        assertEquals(200, warned.status, warned.contentAsString)
        assertEquals("RESOLVED", reportRow(r1User)["status"])
        assertEquals(
            r1User,
            jdbcTemplate.queryForObject("SELECT report_id FROM user_warnings WHERE id = ?", UUID::class.java, warningId)
        )

        // (5) removing the photo does not resolve its report (D-11); the admin resolves it PHOTO_REMOVED
        val removal = adminPost(
            "/api/admin/photos/user/${userPhoto.id}/remove",
            mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "explicit photo")
        )
        assertEquals(200, removal.status, removal.contentAsString)
        assertEquals("REMOVED", jdbcTemplate.queryForObject("SELECT status FROM user_photos WHERE id = ?", String::class.java, userPhoto.id))
        assertEquals("IN_REVIEW", reportRow(r1Photo)["status"], "photo removal must not auto-resolve its report")
        val photoResolved = adminPost(
            "/api/admin/reports/$r1Photo/resolve",
            mapOf("outcome" to "PHOTO_REMOVED", "outcomeRefId" to userPhoto.id.toString(), "reason" to "photo removed")
        )
        assertEquals(200, photoResolved.status, photoResolved.contentAsString)

        // (6) bulk dismiss of R2's two remaining reports
        val bulk = adminPost(
            "/api/admin/reports/bulk-resolve",
            mapOf("reportIds" to listOf(r2[1], r2[2]), "outcome" to "DISMISSED", "reason" to "no violation found")
        )
        assertEquals(200, bulk.status, bulk.contentAsString)
        assertEquals(2, json(bulk)["resolvedCount"].asInt())

        // (7) final state
        val finalGroup = json(adminGet("/api/admin/reports/groups"))["items"][0]
        assertEquals(0, finalGroup["openCount"].asInt())
        assertEquals(0, finalGroup["inReviewCount"].asInt())
        assertEquals(5, finalGroup["resolvedCount"].asInt())
        assertEquals(0, json(adminGet("/api/admin/reports/groups", params = mapOf("status" to "OPEN")))["items"].size())
        all.forEach { assertEquals("RESOLVED", reportRow(it)["status"], "report $it") }
        assertEquals(6, auditCount("REPORT_CLAIMED"))
        assertEquals(1, auditCount("REPORT_RELEASED"))
        assertEquals(3, auditCount("REPORT_RESOLVED"))
        assertEquals(2, auditCount("REPORT_DISMISSED"))
        assertEquals(0, auditCount("REPORT_TAKEN_OVER"))
        assertEquals(1, auditCount("USER_WARNED"))
        assertEquals(1, auditCount("PHOTO_REMOVED"))
        assertEquals(1, tableCount("user_warnings"), "resolve must never create a warning (D-01)")
        assertEquals(0, tableCount("user_sanctions"), "resolve must never create a sanction (D-01)")

        // (8) the audited reveal is the only place a reporter appears
        val reveal = adminPost(
            "/api/admin/reports/$r1User/reveal-reporter", mapOf("reason" to "verify the reporter before the warning stands"),
            collect = false
        )
        assertEquals(200, reveal.status, reveal.contentAsString)
        assertTrue(reveal.getHeader("Cache-Control")!!.contains("no-store"))
        val revealed = json(reveal)["reporter"]
        assertEquals(reporter1.id.toString(), revealed["userId"].asText())
        assertEquals("canary-reporter-one@example.com", revealed["email"].asText())
        assertEquals("Canary Reporter Zed", revealed["displayName"].asText())
        assertEquals(1, auditCount("REPORTER_REVEALED"))

        // (9) canary scan over every admin body and every audit column
        val auditText = jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java).joinToString("\n")
        val canaries = listOf(
            reporter1.id.toString(), reporter1.email, "Canary Reporter Zed",
            reporter2.id.toString(), reporter2.email, "Second Canary Quux"
        )
        assertTrue(bodies.size >= 20, "expected the workflow to collect many admin bodies, got ${bodies.size}")
        canaries.forEach { canary ->
            bodies.forEachIndexed { index, body ->
                assertFalse(body.contains(canary), "admin response #$index must not contain the reporter canary '$canary': $body")
            }
            assertFalse(auditText.contains(canary), "no admin_audit_log column may contain the reporter canary '$canary'")
        }
        assertTrue(reveal.contentAsString.contains(reporter1.email), "the reporter appears in the reveal response")
    }
}
