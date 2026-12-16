package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.admin.ModerationNoticeTestConfig
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.triage.ReportTriageTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * ADM-02 / D-03 to D-07, D-09, D-10: `GET /api/admin/photos/review-queue`. Photos are created through the real upload and
 * confirm flow (tracer) or seeded directly in a controlled review state with a controlled `created_at`. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class PhotoReviewQueueIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var triage: ReportTriageTestSupport
    private lateinit var acting: AdminSeed

    private val base: Instant = Instant.parse("2030-02-01T00:00:00Z")

    /** One seeded queue candidate and the order key the test expects for it. */
    private data class Seeded(val type: String, val id: UUID, val createdAt: Instant, val open: Int)

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        triage = ReportTriageTestSupport(jdbcTemplate)
        acting = support.authenticated("queue-ops@example.com")
        clearMocks(emailSender, pushSendService)
    }

    // ---- helpers ----

    private fun queue(
        photoType: String? = null,
        limit: String? = null,
        cursor: String? = null,
        token: String? = acting.token
    ): ResultActions {
        val request = get("/api/admin/photos/review-queue")
        photoType?.let { request.param("photoType", it) }
        limit?.let { request.param("limit", it) }
        cursor?.let { request.param("cursor", it) }
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun body(result: ResultActions): String = result.andReturn().response.contentAsString

    private fun items(page: JsonNode): List<JsonNode> = (0 until page["items"].size()).map { page["items"][it] }

    private fun ids(page: JsonNode): List<String> = items(page).map { it["photoId"].asString() }

    private fun fetch(photoType: String? = null, limit: String? = null, cursor: String? = null): JsonNode =
        objectMapper.readTree(body(queue(photoType, limit, cursor).andExpect(status().isOk)))

    /** Follows `nextCursor` with the given page size until it is null and returns every page's ids in order. */
    private fun pageThrough(photoType: String?, limit: Int): List<String> {
        val all = mutableListOf<String>()
        var cursor: String? = null
        var guard = 0
        do {
            val page = fetch(photoType, limit.toString(), cursor)
            all += ids(page)
            cursor = page["nextCursor"].let { if (it.isNull) null else it.asString() }
            check(++guard < 100) { "paging did not terminate" }
        } while (cursor != null)
        return all
    }

    /** Marks every existing photo row APPROVED, so the queue holds exactly the rows a test seeds afterwards. */
    private fun approveAll() {
        jdbcTemplate.update("UPDATE user_photos SET review_status = 'APPROVED'")
        jdbcTemplate.update("UPDATE cat_photos SET review_status = 'APPROVED'")
    }

    private fun at(seconds: Long): Instant = base.plusSeconds(seconds)

    private fun queuedUserPhoto(
        createdAt: Instant = at(0),
        status: String = "ACTIVE",
        reviewStatus: String = "PENDING_REVIEW",
        owner: UUID = triage.seedUser("owner")
    ) = fixtures.seedUserPhoto(owner, status = status, reviewStatus = reviewStatus, createdAt = createdAt)

    private fun queuedCatPhoto(
        catId: UUID,
        createdAt: Instant = at(0),
        status: String = "ACTIVE",
        reviewStatus: String = "PENDING_REVIEW"
    ) = fixtures.seedCatPhoto(catId, status = status, reviewStatus = reviewStatus, createdAt = createdAt)

    /** A cat owned by a real user; its own upload photos are approved away by [approveAll]. */
    private fun catOwner(email: String, name: String): Pair<SanctionTestSupport.TestUser, UUID> {
        val user = users.setupUser(email, "Owner$name", "FEMALE", name)
        return user to UUID.fromString(requireNotNull(user.catId))
    }

    /** Seeds a photo report in any state; IN_REVIEW and RESOLVED carry the columns the table CHECK requires. */
    private fun reportOn(type: String, photoId: UUID, status: String = "OPEN", reporter: UUID? = triage.seedUser("reporter")) {
        val owner = triage.seedUser("reported")
        val adminId = acting.admin.id
        when (status) {
            "OPEN" -> triage.seedReport(owner, reporterId = reporter, photoType = type, photoId = photoId)
            "IN_REVIEW" -> triage.seedReport(
                owner, reporterId = reporter, status = status, claimedByAdminId = adminId, claimedAt = at(0),
                photoType = type, photoId = photoId
            )
            else -> triage.seedReport(
                owner, reporterId = reporter, status = status, claimedByAdminId = adminId, claimedAt = at(0),
                resolvedByAdminId = adminId, resolvedAt = at(10), outcome = "NO_ACTION", resolutionReason = "seeded",
                photoType = type, photoId = photoId
            )
        }
    }

    private fun expectedOrder(rows: List<Seeded>): List<String> =
        rows.sortedWith(
            compareByDescending<Seeded> { it.open }.thenBy { it.createdAt }.thenBy { it.type }.thenBy { it.id.toString() }
        ).map { it.id.toString() }

    private fun cursorOf(text: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.US_ASCII))

    // ---- tracer ----

    @Test
    fun `tracer - freshly uploaded user and cat photos are listed together with the reported one first`() {
        val user = users.setupUser("queue-a@example.com", "QueueA", "FEMALE", "QueueCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val userPhoto = fixtures.latestUserPhoto(user.id)
        val catPhoto = fixtures.latestCatPhoto(catId)
        triage.seedReport(reportedId = user.id, photoType = "CAT", photoId = catPhoto.id)

        val result = queue().andExpect(status().isOk)
        val body = result.andReturn().response.contentAsString
        val page = objectMapper.readTree(body)
        val rows = items(page)

        assertEquals(2, rows.size)
        assertTrue(page["nextCursor"].isNull)

        assertEquals("cat", rows[0]["photoType"].asString())
        assertEquals(catPhoto.id.toString(), rows[0]["photoId"].asString())
        assertEquals(1, rows[0]["openReportCount"].asInt())
        assertEquals("QueueCat", rows[0]["cat"]["name"].asString())
        assertEquals(catId.toString(), rows[0]["cat"]["catId"].asString())
        assertEquals(user.id.toString(), rows[0]["owner"]["userId"].asString())
        assertEquals(catPhoto.s3Key, rows[0]["s3Key"].asString())
        assertEquals(catPhoto.thumbnailKey, rows[0]["thumbnailS3Key"].asString())

        assertEquals("user", rows[1]["photoType"].asString())
        assertEquals(userPhoto.id.toString(), rows[1]["photoId"].asString())
        assertEquals(0, rows[1]["openReportCount"].asInt())
        assertTrue(rows[1]["cat"] == null || rows[1]["cat"].isNull)
        assertEquals("QueueA", rows[1]["owner"]["displayName"].asString())

        assertFalse(body.contains("reporter", ignoreCase = true), "no reporter field of any kind")
    }

    // ---- filter ----

    @Test
    fun `photoType filters to one table and an unmatched filter is an empty page`() {
        val (_, catId) = catOwner("filter-a@example.com", "FilterCat")
        approveAll()
        val u1 = queuedUserPhoto(at(1))
        val u2 = queuedUserPhoto(at(2))
        val c1 = queuedCatPhoto(catId, at(3))

        assertEquals(listOf(u1.id.toString(), u2.id.toString()), ids(fetch(photoType = "user")))
        assertEquals(listOf(c1.id.toString()), ids(fetch(photoType = "cat")))
        assertEquals(setOf(u1.id.toString(), u2.id.toString(), c1.id.toString()), ids(fetch()).toSet())

        jdbcTemplate.update("UPDATE cat_photos SET review_status = 'APPROVED'")
        val onlyUsers = fetch(photoType = "cat")
        assertEquals(0, onlyUsers["items"].size())
        assertTrue(onlyUsers["nextCursor"].isNull)
    }

    // ---- ordering (D-05, D-06) ----

    @Test
    fun `open report count dominates age, RESOLVED is ignored, IN_REVIEW counts and rows are counted per photo type`() {
        approveAll()
        val a = queuedUserPhoto(at(0)) // no report
        val b = queuedUserPhoto(at(1)) // 1 OPEN
        val c = queuedUserPhoto(at(2)) // 2 OPEN
        val d = queuedUserPhoto(at(3)) // only a RESOLVED report: counts as 0
        val e = queuedUserPhoto(at(4)) // 1 IN_REVIEW and 1 RESOLVED: counts as 1
        val f = queuedUserPhoto(at(5)) // a CAT-typed report carrying this user photo's id: not attributed to it
        reportOn("USER", b.id)
        reportOn("USER", c.id)
        reportOn("USER", c.id)
        reportOn("USER", d.id, status = "RESOLVED")
        reportOn("USER", e.id, status = "IN_REVIEW")
        reportOn("USER", e.id, status = "RESOLVED")
        reportOn("CAT", f.id)

        val page = fetch()
        assertEquals(listOf(c.id, b.id, e.id, a.id, d.id, f.id).map { it.toString() }, ids(page))
        assertEquals(listOf(2, 1, 1, 0, 0, 0), items(page).map { it["openReportCount"].asInt() })
    }

    @Test
    fun `equal age and count tie-break by photo type then photo id`() {
        val (_, catId) = catOwner("ties-a@example.com", "TieCat")
        approveAll()
        val tie = at(7)
        val user1 = queuedUserPhoto(tie)
        val user2 = queuedUserPhoto(tie)
        val cat = queuedCatPhoto(catId, tie)

        val order = ids(fetch())
        // CAT sorts before USER; the two user photos follow in ascending id order.
        assertEquals(cat.id.toString(), order[0])
        assertEquals(listOf(user1.id.toString(), user2.id.toString()).sorted(), order.drop(1))
    }

    @Test
    fun `following nextCursor visits every row exactly once through ties and reported rows`() {
        val (_, catId) = catOwner("paging-a@example.com", "PageCat")
        approveAll()
        val rows = mutableListOf<Seeded>()
        // Three user photos and two cat photos sharing one created_at, zero reports.
        repeat(3) { rows += Seeded("user", queuedUserPhoto(at(10)).id, at(10), 0) }
        repeat(2) { rows += Seeded("cat", queuedCatPhoto(catId, at(10)).id, at(10), 0) }
        // Older and newer rows, two of them reported (one with 2 open reports).
        rows += Seeded("user", queuedUserPhoto(at(1)).id, at(1), 0)
        rows += Seeded("cat", queuedCatPhoto(catId, at(20)).id, at(20), 0)
        val reported1 = queuedUserPhoto(at(30)).also { reportOn("USER", it.id) }
        rows += Seeded("user", reported1.id, at(30), 1)
        val reported2 = queuedCatPhoto(catId, at(31)).also {
            reportOn("CAT", it.id)
            reportOn("CAT", it.id, "IN_REVIEW")
        }
        rows += Seeded("cat", reported2.id, at(31), 2)
        assertTrue(rows.size >= 7)

        val expected = expectedOrder(rows)
        assertEquals(expected, ids(fetch(limit = "200")), "unpaged order matches the documented ordering")
        for (size in listOf(1, 2, 3)) {
            val paged = pageThrough(null, size)
            assertEquals(expected, paged, "page size $size visits every row once, in order")
            assertEquals(paged.size, paged.toSet().size, "no duplicates")
        }
        assertEquals(expectedOrder(rows.filter { it.type == "user" }), pageThrough("user", 2))
        assertEquals(expectedOrder(rows.filter { it.type == "cat" }), pageThrough("cat", 2))
    }

    // ---- limit and validation (D-04, T-23-09, T-23-12) ----

    @Test
    fun `a limit below one behaves as one, a non-numeric limit is a 400 and the page size is capped`() {
        approveAll()
        repeat(3) { queuedUserPhoto(at(it.toLong())) }

        assertEquals(1, fetch(limit = "0")["items"].size())
        assertEquals(1, fetch(limit = "-5")["items"].size())
        assertEquals(3, fetch(limit = "100000")["items"].size())
        queue(limit = "abc").andExpect(status().isBadRequest)
    }

    @Test
    fun `a malformed or foreign cursor is a 400 with a fixed message that never echoes it`() {
        approveAll()
        val photo = queuedUserPhoto(at(0))
        val bad = listOf(
            "not-base64!!",
            cursorOf("0:0:USER:${photo.id}"),
            cursorOf("v1:0:0:DOG:${photo.id}"),
            cursorOf("v1:0:0:user:${photo.id}"),
            cursorOf("v1:0:0:USER"),
            cursorOf("v1:-1:0:USER:${photo.id}")
        )

        bad.forEach { cursor ->
            val text = body(queue(cursor = cursor).andExpect(status().isBadRequest))
            assertTrue(text.contains("Invalid cursor"), "fixed message for $cursor")
            assertFalse(text.contains(cursor), "the response must not echo the cursor")
        }
    }

    @Test
    fun `an unknown photoType is a 400 that does not echo it and nothing is written`() {
        approveAll()
        val photo = queuedUserPhoto(at(0))
        val userRowsBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_photos", Int::class.java)!!
        val catRowsBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM cat_photos", Int::class.java)!!

        listOf("USER", "user ", "dog", "", "user' OR '1'='1").forEach { value ->
            val text = body(queue(photoType = value).andExpect(status().isBadRequest))
            assertTrue(text.contains("Unknown 'photoType' value"), "fixed message for [$value]")
            if (value.isNotEmpty()) assertFalse(text.contains(value), "the response must not echo [$value]")
        }

        assertEquals(userRowsBefore, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_photos", Int::class.java))
        assertEquals(catRowsBefore, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM cat_photos", Int::class.java))
        assertEquals(listOf(photo.id.toString()), ids(fetch()))
    }

    // ---- exclusions (D-03) ----

    @Test
    fun `only ACTIVE photos in PENDING_REVIEW are queued`() {
        val (_, catId) = catOwner("excl-a@example.com", "ExclCat")
        approveAll()
        val queuedUser = queuedUserPhoto(at(1))
        val queuedCat = queuedCatPhoto(catId, at(2))
        queuedUserPhoto(at(3), status = "PENDING")
        queuedUserPhoto(at(4), status = "REMOVED")
        queuedUserPhoto(at(5), reviewStatus = "APPROVED")
        queuedCatPhoto(catId, at(6), status = "PENDING")
        queuedCatPhoto(catId, at(7), status = "REMOVED")
        queuedCatPhoto(catId, at(8), reviewStatus = "APPROVED")

        assertEquals(setOf(queuedUser.id.toString(), queuedCat.id.toString()), ids(fetch()).toSet())
        assertEquals(2, fetch()["items"].size())
    }

    @Test
    fun `an empty queue is an empty page and a cursor past the last row is an empty page`() {
        val empty = fetch()
        assertEquals(0, empty["items"].size())
        assertTrue(empty["nextCursor"].isNull)

        approveAll()
        val photo = queuedUserPhoto(at(0))
        val cursor = cursorOf("v1:0:${at(0).epochSecond * 1_000_000L}:USER:${photo.id}")
        val after = fetch(cursor = cursor)
        assertEquals(0, after["items"].size())
        assertTrue(after["nextCursor"].isNull)
    }

    // ---- privacy and access (T-23-10, T-23-11) ----

    @Test
    fun `no row names the reporter`() {
        approveAll()
        val photo = queuedUserPhoto(at(0))
        val reporter = triage.seedUser("secret-reporter")
        reportOn("USER", photo.id, reporter = reporter)

        val text = body(queue().andExpect(status().isOk))
        assertTrue(text.contains(photo.id.toString()))
        assertFalse(text.contains("reporter", ignoreCase = true), "no reporter key")
        assertFalse(text.contains(reporter.toString()), "no reporter id")
    }

    @Test
    fun `no token and an app user token are both 401`() {
        queue(token = null).andExpect(status().isUnauthorized)
        val appUser = users.registerVerifiedUser("queue-app-user@example.com")
        queue(token = appUser.token).andExpect(status().isUnauthorized)
    }

    // ---- removal leaves the queue (D-09, D-10) ----

    @Test
    fun `removing a queued photo through the Phase 21 route drops it from the queue and keeps its reports open`() {
        // D-09: there is no queue-scoped removal route; the existing remove route is the only path.
        val user = users.setupHumanUser("queue-remove@example.com", "RemoveMe", "FEMALE")
        val removed = fixtures.latestUserPhoto(user.id)
        val other = queuedUserPhoto(at(0))
        val reportId = triage.seedReport(reportedId = user.id, photoType = "USER", photoId = removed.id)
        assertEquals(setOf(removed.id.toString(), other.id.toString()), ids(fetch()).toSet())

        mockMvc.perform(
            post("/api/admin/photos/user/${removed.id}/remove")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "Explicit")))
        ).andExpect(status().isOk)

        assertEquals(listOf(other.id.toString()), ids(fetch()))
        assertEquals("OPEN", triage.reportRow(reportId)["status"], "removal leaves the report untouched")
    }
}
