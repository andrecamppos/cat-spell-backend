package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.admin.report.ReportGroupSql
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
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
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * ADM-03 / D-07 / D-08 / D-14: `GET /api/admin/reports/groups`. One row per reported user, open-report count descending,
 * then oldest open report ascending, then user id, paged by keyset so a tie on both never loses or repeats a group. The
 * reporter's identity is nowhere in any body.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportGroupListIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    private lateinit var triage: ReportTriageTestSupport
    private lateinit var admin: AdminSeed
    private val adminId = UUID.randomUUID()
    private val t0 = Instant.parse("2030-01-15T10:00:00Z")

    private lateinit var a: UUID
    private lateinit var b: UUID
    private lateinit var c: UUID
    private lateinit var d: UUID
    private lateinit var e: UUID
    private lateinit var f: UUID
    private lateinit var canaryReporter: UUID
    private val canaryEmail = "canary-reporter-do-not-leak@example.com"

    /** Open count, oldest open time (null when none) of a seeded group, used to compute the expected order. */
    private data class Facts(val id: UUID, val openCount: Int, val oldestOpen: Instant?)

    private lateinit var facts: List<Facts>

    @BeforeEach
    fun setUp() {
        support.resetClock()
        triage = ReportTriageTestSupport(jdbcTemplate)
        admin = support.authenticated("ops@example.com")
        seedScenario()
    }

    /** The same tie scenario as the plan 01 spike, plus a photo report and two reports from one reporter. */
    private fun seedScenario() {
        a = triage.seedUser("group-a")
        b = triage.seedUser("group-b")
        c = triage.seedUser("group-c")
        d = triage.seedUser("group-d")
        e = triage.seedUser("group-e")
        f = triage.seedUser("group-f")
        canaryReporter = triage.seedUser("canary", email = canaryEmail)

        // A and B tie on open count (3) and on oldest-open time (t0); C has three OPEN with an earlier oldest-open.
        triage.seedReport(a, reporterId = canaryReporter, category = "SPAM", createdAt = t0)
        triage.seedReport(a, reporterId = canaryReporter, category = "SPAM", createdAt = t0.plus(Duration.ofHours(1)))
        triage.seedReport(
            a, category = "HARASSMENT", createdAt = t0.plus(Duration.ofHours(2)),
            photoType = "USER", photoId = UUID.randomUUID()
        )
        repeat(3) { i -> triage.seedOpen(b, t0.plus(Duration.ofHours(i.toLong()))) }
        repeat(3) { i -> triage.seedOpen(c, t0.minus(Duration.ofHours(1)).plus(Duration.ofHours(i.toLong()))) }
        // D: one OPEN and two RESOLVED. E: two RESOLVED only. F: one IN_REVIEW only.
        triage.seedOpen(d, t0.plus(Duration.ofMinutes(5)))
        triage.seedResolved(d, adminId)
        triage.seedResolved(d, adminId)
        triage.seedResolved(e, adminId)
        triage.seedResolved(e, adminId)
        triage.seedInReview(f, adminId, t0)

        facts = listOf(
            Facts(a, 3, t0), Facts(b, 3, t0), Facts(c, 3, t0.minus(Duration.ofHours(1))),
            Facts(d, 1, t0.plus(Duration.ofMinutes(5))), Facts(e, 0, null), Facts(f, 0, null)
        )
    }

    private fun list(vararg params: Pair<String, String>, token: String? = admin.token): ResultActions {
        val request = get("/api/admin/reports/groups")
        params.forEach { (name, value) -> request.param(name, value) }
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun body(result: ResultActions): String = result.andReturn().response.contentAsString

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(body(result))

    private fun ids(page: JsonNode): List<UUID> = page["items"].toList().map { UUID.fromString(it["reportedUserId"].asText()) }

    /** Open count desc, oldest open asc (no open report sorts last), then id asc as PostgreSQL compares uuids. */
    private fun expectedOrder(candidates: List<Facts>): List<UUID> {
        val far = Instant.parse(ReportGroupSql.SORT_SENTINEL)
        return candidates
            .sortedWith(compareBy<Facts>({ -it.openCount }, { it.oldestOpen ?: far }, { it.id.toString() }))
            .map { it.id }
    }

    /** Follows nextCursor to the end and returns every page body; fails if paging does not terminate. */
    private fun pageAll(limit: Int, vararg extra: Pair<String, String>): List<JsonNode> {
        val pages = mutableListOf<JsonNode>()
        var cursor: String? = null
        while (true) {
            val params = (listOf("limit" to limit.toString()) + extra.toList()).toMutableList()
            if (cursor != null) params += "cursor" to cursor
            val page = json(list(*params.toTypedArray()).andExpect(status().isOk))
            pages.add(page)
            if (page["nextCursor"].isNull) break
            cursor = page["nextCursor"].asText()
            check(pages.size < 50) { "paging did not terminate" }
        }
        return pages
    }

    // ---- tracer ----

    @Test
    fun `the first page lists groups by open count then oldest open and carries real aggregates`() {
        val page = json(list().andExpect(status().isOk))

        assertEquals(expectedOrder(facts), ids(page))
        assertTrue(page["nextCursor"].isNull, "six groups fit in one default page")

        val byId = page["items"].associateBy { UUID.fromString(it["reportedUserId"].asText()) }
        val groupA = byId.getValue(a)
        assertEquals(listOf(3L, 0L, 0L), listOf(groupA["openCount"].asLong(), groupA["inReviewCount"].asLong(), groupA["resolvedCount"].asLong()))
        assertEquals(t0, Instant.parse(groupA["oldestOpenAt"].asText()))
        assertEquals(t0.plus(Duration.ofHours(2)), Instant.parse(groupA["latestReportAt"].asText()))
        assertEquals(2L, groupA["distinctReporterCount"].asLong(), "two of the three reports share one reporter")
        assertEquals(3L, byId.getValue(b)["distinctReporterCount"].asLong())

        val groupD = byId.getValue(d)
        assertEquals(listOf(1L, 0L, 2L), listOf(groupD["openCount"].asLong(), groupD["inReviewCount"].asLong(), groupD["resolvedCount"].asLong()))
        val groupF = byId.getValue(f)
        assertEquals(listOf(0L, 1L, 0L), listOf(groupF["openCount"].asLong(), groupF["inReviewCount"].asLong(), groupF["resolvedCount"].asLong()))
        assertTrue(groupF["oldestOpenAt"].isNull, "a group with no open report has no oldest open time")
    }

    @Test
    fun `limit 2 paging visits every group exactly once through ties and ends with a null cursor`() {
        listOf(2, 1, 4).forEach { size ->
            val pages = pageAll(size)
            val visited = pages.flatMap { ids(it) }

            assertEquals(expectedOrder(facts), visited, "page size $size must reproduce the expected order once per group")
            assertEquals(visited.size, visited.toSet().size, "page size $size must not repeat a group")
            assertTrue(pages.dropLast(1).all { it["nextCursor"].isTextual }, "every page but the last has a cursor")
            assertTrue(pages.last()["nextCursor"].isNull, "the last page has no cursor")
        }
    }

    @Test
    fun `a legacy-style open report and a photo report appear in the same group under the reported user`() {
        val legacyOwner = triage.seedUser("legacy-owner")
        triage.seedOpen(legacyOwner, t0)
        triage.seedReport(legacyOwner, category = "INAPPROPRIATE_CONTENT", photoType = "CAT", photoId = UUID.randomUUID(), createdAt = t0)

        val group = json(list().andExpect(status().isOk))["items"].first { it["reportedUserId"].asText() == legacyOwner.toString() }

        assertEquals(2L, group["openCount"].asLong())
    }

    @Test
    fun `no body contains the reporter id or email`() {
        val bodies = pageAll(2).map { it.toString() }

        bodies.forEach { text ->
            assertFalse(text.contains(canaryReporter.toString()), "the reporter id must not appear")
            assertFalse(text.contains(canaryEmail), "the reporter email must not appear")
            assertFalse(text.contains("reporterId"), "no reporter property may exist")
        }
        assertFalse(body(list()).contains(canaryReporter.toString()))
    }

    // ---- status filter (D-08, orchestrator resolution 5) ----

    @Test
    fun `each status filter keeps exactly the groups with a report in that status and the counts still cover every report`() {
        fun filtered(status: String): List<UUID> = ids(json(list("status" to status).andExpect(status().isOk)))

        assertEquals(expectedOrder(facts.filter { it.id in setOf(a, b, c, d) }), filtered("OPEN"))
        assertEquals(listOf(f), filtered("IN_REVIEW"))
        assertEquals(expectedOrder(facts.filter { it.id in setOf(d, e) }), filtered("RESOLVED"))

        val groupD = json(list("status" to "RESOLVED").andExpect(status().isOk))["items"]
            .first { it["reportedUserId"].asText() == d.toString() }
        assertEquals(listOf(1L, 0L, 2L), listOf(groupD["openCount"].asLong(), groupD["inReviewCount"].asLong(), groupD["resolvedCount"].asLong()))
    }

    @Test
    fun `paging under a status filter has no gap and no duplicate`() {
        mapOf("OPEN" to setOf(a, b, c, d), "RESOLVED" to setOf(d, e), "IN_REVIEW" to setOf(f)).forEach { (name, members) ->
            listOf(1, 2).forEach { size ->
                val visited = pageAll(size, "status" to name).flatMap { ids(it) }
                assertEquals(expectedOrder(facts.filter { it.id in members }), visited, "status $name, page size $size")
            }
        }
    }

    @Test
    fun `an unknown, wrong-case or empty status is a 400 that does not echo the input`() {
        listOf("open", "DONE", "", "OPEN ", "RESOLVED'; DROP TABLE reports; --").forEach { value ->
            val text = body(list("status" to value).andExpect(status().isBadRequest))
            assertTrue(text.contains("Unknown 'status' value"), "fixed message for status '$value'")
            if (value.isNotEmpty()) assertFalse(text.contains(value), "the response must not echo the status")
        }
    }

    // ---- limit ----

    @Test
    fun `limit zero and a negative limit behave as 1`() {
        listOf("0", "-5").forEach { value ->
            val page = json(list("limit" to value).andExpect(status().isOk))
            assertEquals(1, page["items"].size(), "limit=$value is clamped to 1")
            assertTrue(page["nextCursor"].isTextual)
        }
    }

    @Test
    fun `a limit over 200 returns 200 groups with a cursor when 201 groups exist and a non-numeric limit is 400`() {
        val reporter = triage.seedUser("bulk-reporter")
        repeat(201) { triage.seedReport(triage.seedUser("bulk"), reporterId = reporter) }

        val page = json(list("limit" to "1000").andExpect(status().isOk))

        assertEquals(200, page["items"].size())
        assertTrue(page["nextCursor"].isTextual)
        list("limit" to "many").andExpect(status().isBadRequest)
    }

    // ---- cursor rejection (T-22-16) ----

    private fun cursorOf(payload: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.US_ASCII))

    @Test
    fun `a malformed, tampered or non-canonical cursor is a 400 with a fixed message that never echoes it`() {
        val valid = json(list("limit" to "1").andExpect(status().isOk))["nextCursor"].asText()
        val payload = String(Base64.getUrlDecoder().decode(valid), Charsets.US_ASCII)
        val (open, micros, user) = payload.removePrefix("v1:").split(":")
        val bad = listOf(
            "not*base64*at*all",
            cursorOf("v2:$open:$micros:$user"),
            cursorOf("v1:0$open:$micros:$user"),
            cursorOf("v1:+$open:$micros:$user"),
            cursorOf("v1:-1:$micros:$user"),
            cursorOf("v1:$open:-$micros:$user"),
            cursorOf("v1:$open:$micros:${user.uppercase()}"),
            cursorOf("v1:$open:$micros:${user.dropLast(4)}zzzz"),
            cursorOf("v1:$open:$micros"),
            cursorOf("v1:$open:$micros:$user:extra"),
            valid + "=",
            valid.dropLast(1)
        )

        bad.forEach { cursor ->
            val text = body(list("cursor" to cursor).andExpect(status().isBadRequest))
            assertTrue(text.contains("Invalid cursor"), "fixed message for $cursor")
            assertFalse(text.contains(cursor), "the response must not echo the cursor")
        }
    }

    @Test
    fun `the cursor of one request is accepted again unchanged`() {
        val valid = json(list("limit" to "1").andExpect(status().isOk))["nextCursor"].asText()

        list("limit" to "1", "cursor" to valid).andExpect(status().isOk)
    }

    // ---- enrichment ----

    @Test
    fun `categoryCounts lists the per-category totals for a group with mixed categories`() {
        val items = json(list().andExpect(status().isOk))["items"].toList().associateBy { it["reportedUserId"].asText() }

        val counts = items.getValue(a.toString())["categoryCounts"]
        assertEquals(2L, counts["SPAM"].asLong())
        assertEquals(1L, counts["HARASSMENT"].asLong())
        assertEquals(2, counts.size())
        assertEquals(3L, items.getValue(b.toString())["categoryCounts"]["SPAM"].asLong())
    }

    @Test
    fun `displayName is the profile name when a profile exists and null otherwise`() {
        val users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        val withProfile = users.registerVerifiedUser("with-profile@example.com")
        users.createProfile(withProfile.token, "Whisker Fan", "MALE")
        triage.seedOpen(withProfile.id, t0)

        val items = json(list().andExpect(status().isOk))["items"].toList().associateBy { it["reportedUserId"].asText() }

        assertEquals("Whisker Fan", items.getValue(withProfile.id.toString())["displayName"].asText())
        assertTrue(items.getValue(a.toString())["displayName"].isNull, "a user without a profile has no display name")
    }

    @Test
    fun `restricted is true for a suspended user and false for everyone else`() {
        SanctionActions(sanctionService, accessGate, jdbcTemplate, clock).suspend(b)

        val items = json(list().andExpect(status().isOk))["items"].toList().associateBy { it["reportedUserId"].asText() }

        assertEquals(true, items.getValue(b.toString())["restricted"].asBoolean())
        listOf(a, c, d, e, f).forEach { assertEquals(false, items.getValue(it.toString())["restricted"].asBoolean()) }
    }

    // ---- access ----

    @Test
    fun `no token and an app user token are both 401`() {
        list(token = null).andExpect(status().isUnauthorized)

        val appUser = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate).registerVerifiedUser("app-user@example.com")
        list(token = appUser.token).andExpect(status().isUnauthorized)
    }
}
