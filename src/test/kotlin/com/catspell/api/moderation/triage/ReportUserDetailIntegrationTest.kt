package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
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
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * ADM-03 / ADM-07 / D-08 / D-14: `GET /api/admin/reports/groups/{reportedUserId}`. One user's reports newest first with
 * the report id as tie-break, filterable by status, paged by keyset, photo reports included, and no reporter identity in any
 * body.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportUserDetailIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var admin: AdminSeed
    private val claimingAdmin = UUID.randomUUID()
    private val t0 = Instant.parse("2030-01-15T10:00:00Z")

    private lateinit var reported: UUID
    private lateinit var tieOne: UUID
    private lateinit var tieTwo: UUID
    private lateinit var claimed: UUID
    private lateinit var resolved: UUID
    private val userPhotoId = UUID.randomUUID()
    private val catPhotoId = UUID.randomUUID()
    private val outcomeRef = UUID.randomUUID()

    private lateinit var canaryId: UUID
    private val canaryEmail = "canary-detail-reporter@example.com"
    private val canaryName = "CanaryDetailReporterName"

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        admin = support.authenticated("ops@example.com")

        val users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        val canary = users.registerVerifiedUser(canaryEmail)
        users.createProfile(canary.token, canaryName, "MALE")
        canaryId = canary.id

        reported = triage.seedUser("reported")
        // Two OPEN reports tie on created_at; one is a user-photo report. The IN_REVIEW one is a cat-photo report.
        tieOne = triage.seedReport(reported, reporterId = canaryId, createdAt = t0, details = "tie one")
        tieTwo = triage.seedReport(
            reported, reporterId = canaryId, createdAt = t0, details = "tie two", photoType = "USER", photoId = userPhotoId
        )
        claimed = triage.seedReport(
            reported, createdAt = t0.plus(Duration.ofHours(1)), status = "IN_REVIEW", category = "INAPPROPRIATE_CONTENT",
            claimedByAdminId = claimingAdmin, claimedAt = t0.plus(Duration.ofHours(2)), photoType = "CAT", photoId = catPhotoId
        )
        resolved = triage.seedReport(
            reported, createdAt = t0.minus(Duration.ofHours(1)), status = "RESOLVED", category = "HARASSMENT",
            claimedByAdminId = claimingAdmin, claimedAt = t0, resolvedByAdminId = claimingAdmin,
            resolvedAt = t0.plus(Duration.ofMinutes(30)), outcome = "WARNED", outcomeRefId = outcomeRef,
            resolutionReason = "warned the user"
        )
    }

    private fun detail(
        userId: Any = reported,
        vararg params: Pair<String, String>,
        token: String? = admin.token
    ): ResultActions {
        val request = get("/api/admin/reports/groups/$userId")
        params.forEach { (name, value) -> request.param(name, value) }
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun body(result: ResultActions): String = result.andReturn().response.contentAsString

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(body(result))

    private fun ids(page: JsonNode): List<UUID> = page["items"].toList().map { UUID.fromString(it["reportId"].asText()) }

    /** Created-at descending, then id descending as PostgreSQL compares uuids (string order of the lowercase form). */
    private val expectedNewestFirst: List<UUID>
        get() = listOf(claimed) + listOf(tieOne, tieTwo).sortedByDescending { it.toString() } + listOf(resolved)

    private fun pageAll(limit: Int, vararg extra: Pair<String, String>): List<JsonNode> {
        val pages = mutableListOf<JsonNode>()
        var cursor: String? = null
        while (true) {
            val params = (listOf("limit" to limit.toString()) + extra.toList()).toMutableList()
            if (cursor != null) params += "cursor" to cursor
            val page = json(detail(reported, *params.toTypedArray()).andExpect(status().isOk))
            pages.add(page)
            if (page["nextCursor"].isNull) break
            cursor = page["nextCursor"].asText()
            check(pages.size < 50) { "paging did not terminate" }
        }
        return pages
    }

    private fun item(page: JsonNode, id: UUID): JsonNode = page["items"].toList().first { it["reportId"].asText() == id.toString() }

    // ---- order and paging ----

    @Test
    fun `reports come newest first with the report id breaking the created at tie`() {
        val page = json(detail().andExpect(status().isOk))

        assertEquals(expectedNewestFirst, ids(page))
        assertTrue(page["nextCursor"].isNull)
    }

    @Test
    fun `limit 2 and limit 1 paging visits every report once and ends with a null cursor`() {
        listOf(2, 1, 3).forEach { size ->
            val pages = pageAll(size)
            val visited = pages.flatMap { ids(it) }

            assertEquals(expectedNewestFirst, visited, "page size $size")
            assertEquals(visited.size, visited.toSet().size, "page size $size must not repeat a report")
            assertTrue(pages.dropLast(1).all { it["nextCursor"].isTextual })
            assertTrue(pages.last()["nextCursor"].isNull)
        }
    }

    @Test
    fun `paging under a status filter has no gap and no duplicate`() {
        val open = pageAll(1, "status" to "OPEN").flatMap { ids(it) }
        assertEquals(listOf(tieOne, tieTwo).sortedByDescending { it.toString() }, open)

        assertEquals(listOf(claimed), pageAll(1, "status" to "IN_REVIEW").flatMap { ids(it) })
    }

    // ---- content ----

    @Test
    fun `the resolved filter returns only resolved reports with outcome, reference, reason, resolver and time`() {
        val page = json(detail(reported, "status" to "RESOLVED").andExpect(status().isOk))

        assertEquals(listOf(resolved), ids(page))
        val row = page["items"][0]
        assertEquals("RESOLVED", row["status"].asText())
        assertEquals("HARASSMENT", row["category"].asText())
        assertEquals("WARNED", row["outcome"].asText())
        assertEquals(outcomeRef.toString(), row["outcomeRefId"].asText())
        assertEquals("warned the user", row["resolutionReason"].asText())
        assertEquals(claimingAdmin.toString(), row["resolvedByAdminId"].asText())
        assertEquals(t0.plus(Duration.ofMinutes(30)), Instant.parse(row["resolvedAt"].asText()))
    }

    @Test
    fun `a claimed report shows the claiming admin and the claim time`() {
        val row = item(json(detail().andExpect(status().isOk)), claimed)

        assertEquals("IN_REVIEW", row["status"].asText())
        assertEquals(claimingAdmin.toString(), row["claimedByAdminId"].asText())
        assertEquals(t0.plus(Duration.ofHours(2)), Instant.parse(row["claimedAt"].asText()))
        assertTrue(row["outcome"].isNull)
        assertTrue(row["resolvedAt"].isNull)
    }

    @Test
    fun `photo reports show the lowercase photo type and id while user reports show nulls`() {
        val page = json(detail().andExpect(status().isOk))

        assertEquals("user", item(page, tieTwo)["photoType"].asText())
        assertEquals(userPhotoId.toString(), item(page, tieTwo)["photoId"].asText())
        assertEquals("cat", item(page, claimed)["photoType"].asText())
        assertEquals(catPhotoId.toString(), item(page, claimed)["photoId"].asText())
        assertTrue(item(page, tieOne)["photoType"].isNull)
        assertTrue(item(page, tieOne)["photoId"].isNull)
        assertEquals("tie one", item(page, tieOne)["details"].asText())
    }

    @Test
    fun `a known user with no reports is an empty page and an unknown user is 404`() {
        val quiet = triage.seedUser("quiet")

        val page = json(detail(quiet).andExpect(status().isOk))
        assertEquals(0, page["items"].size())
        assertTrue(page["nextCursor"].isNull)

        detail(UUID.randomUUID()).andExpect(status().isNotFound)
        detail("not-a-uuid").andExpect(status().isBadRequest)
    }

    // ---- input validation ----

    @Test
    fun `an unknown status is a 400 and does not echo the input`() {
        listOf("open", "DONE", "").forEach { value ->
            val text = body(detail(reported, "status" to value).andExpect(status().isBadRequest))
            assertTrue(text.contains("Unknown 'status' value"))
            if (value.isNotEmpty()) assertFalse(text.contains(value))
        }
    }

    private fun cursorOf(payload: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.US_ASCII))

    @Test
    fun `a malformed, tampered or non-canonical cursor is a 400 with a fixed message that never echoes it`() {
        val valid = json(detail(reported, "limit" to "1").andExpect(status().isOk))["nextCursor"].asText()
        val payload = String(Base64.getUrlDecoder().decode(valid), Charsets.US_ASCII)
        val (micros, id) = payload.removePrefix("v1:").split(":")
        val bad = listOf(
            "not*base64*at*all",
            cursorOf("v2:$micros:$id"),
            cursorOf("v1:0$micros:$id"),
            cursorOf("v1:+$micros:$id"),
            cursorOf("v1:-$micros:$id"),
            cursorOf("v1:$micros:${id.uppercase()}"),
            cursorOf("v1:$micros:${id.dropLast(4)}zzzz"),
            cursorOf("v1:$micros"),
            cursorOf("v1:$micros:$id:extra"),
            valid + "=",
            valid.dropLast(1)
        )

        bad.forEach { cursor ->
            val text = body(detail(reported, "cursor" to cursor).andExpect(status().isBadRequest))
            assertTrue(text.contains("Invalid cursor"), "fixed message for $cursor")
            assertFalse(text.contains(cursor), "the response must not echo the cursor")
        }
    }

    @Test
    fun `limit zero and a negative limit behave as 1`() {
        listOf("0", "-5").forEach { value ->
            val page = json(detail(reported, "limit" to value).andExpect(status().isOk))
            assertEquals(1, page["items"].size())
            assertTrue(page["nextCursor"].isTextual)
        }
    }

    // ---- reporter secrecy and access ----

    @Test
    fun `no body contains the reporter id, email or display name`() {
        val texts = pageAll(1).map { it.toString() } + body(detail()) + body(detail(reported, "status" to "OPEN"))

        texts.forEach { text ->
            assertFalse(text.contains(canaryId.toString()), "the reporter id must not appear")
            assertFalse(text.contains(canaryEmail), "the reporter email must not appear")
            assertFalse(text.contains(canaryName), "the reporter display name must not appear")
            assertFalse(text.contains("reporterId"), "no reporter property may exist")
        }
    }

    @Test
    fun `no token and an app user token are both 401`() {
        detail(token = null).andExpect(status().isUnauthorized)

        val appUser = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate).registerVerifiedUser("detail-app-user@example.com")
        detail(token = appUser.token).andExpect(status().isUnauthorized)
    }
}
