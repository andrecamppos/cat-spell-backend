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
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * ADM-02 / PHOTO-02 / D-08 to D-10, D-14: `POST /api/admin/photos/{type}/{photoId}/approve`. Photos are created through the
 * real upload and confirm flow (tracer) or seeded directly in a controlled state. Assertions read the database rows, not only
 * the HTTP answer. Not @Transactional: the approval commits on its own transaction and races need real commits.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class PhotoReviewApproveIntegrationTest : BaseIntegrationTest() {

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

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        triage = ReportTriageTestSupport(jdbcTemplate)
        acting = support.authenticated("approve-ops@example.com")
        clearMocks(emailSender, pushSendService)
    }

    // ---- helpers ----

    /** POSTs the approve route. [body] null sends no body and no content type; otherwise the raw JSON text is sent. */
    private fun approve(
        type: String,
        photoId: Any,
        body: String? = null,
        token: String? = acting.token
    ): ResultActions {
        val request = post("/api/admin/photos/$type/$photoId/approve")
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body)
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun queue(): JsonNode {
        val result = mockMvc.perform(
            get("/api/admin/photos/review-queue").header("Authorization", support.bearer(acting.token))
        ).andExpect(status().isOk)
        return objectMapper.readTree(result.andReturn().response.contentAsString)
    }

    private fun queuedIds(): List<String> {
        val items = queue()["items"]
        return (0 until items.size()).map { items[it]["photoId"].asString() }
    }

    private fun photoRow(table: String, id: UUID): Map<String, Any?> = fixtures.photoRow(table, id)

    private fun instantOf(value: Any?): Instant = (value as Timestamp).toInstant()

    private fun approvedAudit(): List<Map<String, Any?>> = fixtures.auditRows("PHOTO_APPROVED")

    /** Seeds one ACTIVE photo of a fresh owner waiting for review; [status] and [reviewStatus] override the defaults. */
    private fun queuedUserPhoto(
        owner: UUID = triage.seedUser("owner"),
        status: String = "ACTIVE",
        reviewStatus: String = "PENDING_REVIEW",
        createdAt: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS),
        removedAt: Instant? = null,
        quarantineState: String? = null
    ): ModerationTestSupport.SeededPhoto = fixtures.seedUserPhoto(
        owner, status = status, reviewStatus = reviewStatus, createdAt = createdAt, removedAt = removedAt,
        quarantineState = quarantineState
    )

    private fun auditFor(photoId: UUID): List<Map<String, Any?>> =
        approvedAudit().filter { it["target_id"] == photoId.toString() }

    private fun applied(result: ResultActions): Boolean =
        objectMapper.readTree(result.andReturn().response.contentAsString)["applied"].asBoolean()

    /** Marks every existing photo row APPROVED, so the queue holds exactly the rows a test seeds afterwards. */
    private fun approveAll() {
        jdbcTemplate.update("UPDATE user_photos SET review_status = 'APPROVED'")
        jdbcTemplate.update("UPDATE cat_photos SET review_status = 'APPROVED'")
    }

    private fun remove(type: String, photoId: Any): ResultActions =
        mockMvc.perform(
            post("/api/admin/photos/$type/$photoId/remove")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "removed after approval")))
                .header("Authorization", support.bearer(acting.token))
        )

    // ---- tracer ----

    @Test
    fun `tracer - an admin approves a freshly uploaded user photo and it leaves the queue, audited`() {
        val user = users.setupUser("approve-a@example.com", "ApproveA", "FEMALE", "ApproveCat")
        val photo = fixtures.latestUserPhoto(user.id)
        val before = photoRow("user_photos", photo.id)
        assertEquals("PENDING_REVIEW", before["review_status"])
        assertEquals("ACTIVE", before["status"])
        assertTrue(queuedIds().contains(photo.id.toString()), "the fresh upload is queued")
        val auditBefore = approvedAudit().size
        clearMocks(emailSender, pushSendService) // account setup sent its own verification email

        val result = approve("user", photo.id).andExpect(status().isOk)
        val json = objectMapper.readTree(result.andReturn().response.contentAsString)
        assertEquals(photo.id.toString(), json["photoId"].asString())
        assertEquals("APPROVED", json["status"].asString())
        assertTrue(json["applied"].asBoolean())

        val after = photoRow("user_photos", photo.id)
        assertEquals("APPROVED", after["review_status"])
        assertEquals(support.clock.instant().truncatedTo(ChronoUnit.MICROS), instantOf(after["reviewed_at"]))
        assertEquals(acting.admin.id, after["reviewed_by_admin_id"])
        assertEquals("ACTIVE", after["status"], "approval never changes the photo status")
        assertNull(after["quarantine_state"])

        val audit = approvedAudit()
        assertEquals(auditBefore + 1, audit.size, "exactly one audit row")
        val row = audit.last()
        assertEquals("SUCCESS", row["outcome"])
        assertEquals("USER_PHOTO", row["target_type"])
        assertEquals(photo.id.toString(), row["target_id"])
        assertEquals(acting.admin.id, row["actor_admin_id"])
        assertNull(row["reason"])
        assertEquals("ownerUserId=${user.id}", row["details"])

        assertTrue(!queuedIds().contains(photo.id.toString()), "the approved photo left the queue")

        verify(exactly = 0) { emailSender.send(any()) }
        verify(exactly = 0) { pushSendService.send(any(), any()) }
    }

    // ---- optional reason (D-08) ----

    @Test
    fun `the reason is optional, blank counts as absent and a reason is trimmed`() {
        val bodies: List<String?> = listOf(
            null,
            "{}",
            """{"reason":null}""",
            objectMapper.writeValueAsString(mapOf("reason" to "   ")),
            objectMapper.writeValueAsString(mapOf("reason" to "\t \t"))
        )
        bodies.forEach { body ->
            val photo = queuedUserPhoto()
            val result = approve("user", photo.id, body).andExpect(status().isOk)
            assertTrue(applied(result), "body $body approves")
            assertEquals("APPROVED", photoRow("user_photos", photo.id)["review_status"])
            assertNull(auditFor(photo.id).single()["reason"], "body $body stores a null reason")
        }

        val trimmed = queuedUserPhoto()
        approve("user", trimmed.id, objectMapper.writeValueAsString(mapOf("reason" to "  looks fine  "))).andExpect(status().isOk)
        assertEquals("looks fine", auditFor(trimmed.id).single()["reason"])

        val whole = queuedUserPhoto()
        val thousand = "r".repeat(1000)
        approve("user", whole.id, objectMapper.writeValueAsString(mapOf("reason" to thousand))).andExpect(status().isOk)
        assertEquals(thousand, auditFor(whole.id).single()["reason"])

        val tooLong = queuedUserPhoto()
        approve("user", tooLong.id, objectMapper.writeValueAsString(mapOf("reason" to "r".repeat(1001)))).andExpect(status().isBadRequest)
        assertEquals("PENDING_REVIEW", photoRow("user_photos", tooLong.id)["review_status"])
        assertTrue(auditFor(tooLong.id).isEmpty(), "a rejected reason writes no audit row")
    }

    // ---- idempotence (D-08) ----

    @Test
    fun `a repeat approval is a 200 no-op that keeps the first reviewer and time`() {
        val photo = queuedUserPhoto()
        approve("user", photo.id).andExpect(status().isOk)
        val first = photoRow("user_photos", photo.id)

        support.clock.advance(Duration.ofMinutes(1))
        val other = support.authenticated("approve-second@example.com")
        val again = approve("user", photo.id, token = other.token).andExpect(status().isOk)
        assertFalse(applied(again), "the repeat reports applied false")

        val second = photoRow("user_photos", photo.id)
        assertEquals(first["reviewed_at"], second["reviewed_at"])
        assertEquals(acting.admin.id, second["reviewed_by_admin_id"])
        assertEquals(1, auditFor(photo.id).size, "the repeat writes no audit row")
    }

    @Test
    fun `a legacy row that is already APPROVED is a no-op`() {
        val legacy = queuedUserPhoto(reviewStatus = "APPROVED")
        val before = photoRow("user_photos", legacy.id)

        val result = approve("user", legacy.id).andExpect(status().isOk)

        assertFalse(applied(result))
        assertEquals(before, photoRow("user_photos", legacy.id), "the legacy row is untouched")
        assertTrue(auditFor(legacy.id).isEmpty())
    }

    // ---- conflicts and not-found (D-08) ----

    @Test
    fun `a REMOVED photo is 409 PHOTO_REMOVED and stays untouched`() {
        val removedUser = queuedUserPhoto(status = "REMOVED", removedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS), quarantineState = "DONE")
        val userBefore = photoRow("user_photos", removedUser.id)
        approve("user", removedUser.id).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PHOTO_REMOVED"))
        assertEquals(userBefore, photoRow("user_photos", removedUser.id))
        assertTrue(auditFor(removedUser.id).isEmpty())

        val user = users.setupUser("approve-removed@example.com", "ApproveRemoved", "FEMALE", "RemovedCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val removedCat = fixtures.seedCatPhoto(
            catId, status = "REMOVED", removedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS), quarantineState = "DONE",
            reviewStatus = "PENDING_REVIEW"
        )
        val catBefore = photoRow("cat_photos", removedCat.id)
        approve("cat", removedCat.id).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PHOTO_REMOVED"))
        assertEquals(catBefore, photoRow("cat_photos", removedCat.id))
        assertTrue(auditFor(removedCat.id).isEmpty())
    }

    @Test
    fun `a photo that is not ACTIVE is 409 PHOTO_NOT_ACTIVE and stays PENDING`() {
        val pending = queuedUserPhoto(status = "PENDING", reviewStatus = "APPROVED")
        val before = photoRow("user_photos", pending.id)

        approve("user", pending.id).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("PHOTO_NOT_ACTIVE"))

        assertEquals(before, photoRow("user_photos", pending.id))
        assertEquals("PENDING", photoRow("user_photos", pending.id)["status"])
        assertTrue(auditFor(pending.id).isEmpty())
    }

    @Test
    fun `unknown ids and the other photo type are 404 and an unknown type is a 400 that does not echo it`() {
        val user = users.setupUser("approve-types@example.com", "ApproveTypes", "FEMALE", "TypeCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val userPhoto = queuedUserPhoto()
        val catPhoto = fixtures.seedCatPhoto(catId, reviewStatus = "PENDING_REVIEW")
        val auditBefore = approvedAudit().size

        approve("user", UUID.randomUUID()).andExpect(status().isNotFound)
        approve("cat", UUID.randomUUID()).andExpect(status().isNotFound)
        approve("cat", userPhoto.id).andExpect(status().isNotFound)
        approve("user", catPhoto.id).andExpect(status().isNotFound)

        listOf("USER", "dog", "%20").forEach { type ->
            val body = approve(type, userPhoto.id).andExpect(status().isBadRequest).andReturn().response.contentAsString
            val problem = objectMapper.readTree(body)
            // The standard `instance` member carries the caller's own request path; the message members must not echo the segment.
            assertFalse(problem.path("detail").asString("").contains("dog"), "the problem detail never echoes the type segment")
            assertFalse(problem.path("title").asString("").contains("dog"), "the problem title never echoes the type segment")
        }

        assertEquals("PENDING_REVIEW", photoRow("user_photos", userPhoto.id)["review_status"])
        assertEquals("PENDING_REVIEW", photoRow("cat_photos", catPhoto.id)["review_status"])
        assertEquals(auditBefore, approvedAudit().size, "no rejected call writes an audit row")
    }

    // ---- authentication (T-23-14) ----

    @Test
    fun `no token, an app-user token and a garbage bearer are 401 with no state change`() {
        val appUser = users.setupUser("approve-app@example.com", "ApproveApp", "FEMALE", "AppCat")
        val photo = queuedUserPhoto()
        val auditBefore = approvedAudit().size

        approve("user", photo.id, token = null).andExpect(status().isUnauthorized)
        approve("user", photo.id, token = appUser.token).andExpect(status().isUnauthorized)
        approve("user", photo.id, token = "garbage.bearer.value").andExpect(status().isUnauthorized)

        assertEquals("PENDING_REVIEW", photoRow("user_photos", photo.id)["review_status"])
        assertEquals(auditBefore, approvedAudit().size)
    }

    // ---- cat photo ----

    @Test
    fun `an approved cat photo flips to APPROVED, leaves the queue and names the cat owner in the audit row`() {
        val user = users.setupUser("approve-cat@example.com", "ApproveCat", "FEMALE", "ReviewedCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val photo = fixtures.seedCatPhoto(catId, reviewStatus = "PENDING_REVIEW")
        assertTrue(queuedIds().contains(photo.id.toString()))
        clearMocks(emailSender, pushSendService)

        val result = approve("cat", photo.id).andExpect(status().isOk)
        val json = objectMapper.readTree(result.andReturn().response.contentAsString)
        assertEquals("APPROVED", json["status"].asString())
        assertTrue(json["applied"].asBoolean())

        val row = photoRow("cat_photos", photo.id)
        assertEquals("APPROVED", row["review_status"])
        assertEquals(acting.admin.id, row["reviewed_by_admin_id"])
        assertEquals(support.clock.instant().truncatedTo(ChronoUnit.MICROS), instantOf(row["reviewed_at"]))
        assertEquals("ACTIVE", row["status"])

        val audit = auditFor(photo.id).single()
        assertEquals("CAT_PHOTO", audit["target_type"])
        assertEquals("ownerUserId=${user.id}", audit["details"])
        assertTrue(!queuedIds().contains(photo.id.toString()))

        verify(exactly = 0) { emailSender.send(any()) }
        verify(exactly = 0) { pushSendService.send(any(), any()) }
    }

    // ---- no side effects (D-08) ----

    @Test
    fun `approval is not a sanction - no notice, no quarantine and the owner keeps the photo visible`() {
        val photo = queuedUserPhoto()
        clearMocks(emailSender, pushSendService)

        approve("user", photo.id).andExpect(status().isOk)

        val row = photoRow("user_photos", photo.id)
        assertNull(row["quarantine_state"])
        assertNull(row["removed_at"])
        assertEquals("ACTIVE", row["status"])
        verify(exactly = 0) { emailSender.send(any()) }
        verify(exactly = 0) { pushSendService.send(any(), any()) }
    }

    // ---- reports untouched (D-10) ----

    @Test
    fun `approve and a following removal leave the photo's reports byte-identical`() {
        val owner = triage.seedUser("reported-owner")
        val photo = queuedUserPhoto(owner = owner)
        val open = triage.seedReport(owner, photoType = "USER", photoId = photo.id)
        val inReview = triage.seedReport(
            owner, status = "IN_REVIEW", claimedByAdminId = acting.admin.id, claimedAt = Instant.now().truncatedTo(ChronoUnit.MICROS),
            photoType = "USER", photoId = photo.id
        )
        val openBefore = triage.reportRow(open)
        val inReviewBefore = triage.reportRow(inReview)

        approve("user", photo.id).andExpect(status().isOk)

        assertEquals(openBefore, triage.reportRow(open))
        assertEquals(inReviewBefore, triage.reportRow(inReview))
        assertEquals("APPROVED", photoRow("user_photos", photo.id)["review_status"])

        remove("user", photo.id).andExpect(status().isOk)

        assertEquals("REMOVED", photoRow("user_photos", photo.id)["status"])
        assertEquals(openBefore, triage.reportRow(open))
        assertEquals(inReviewBefore, triage.reportRow(inReview))
    }

    // ---- queue effect (D-09) ----

    @Test
    fun `approving photos shrinks the queue in order and the last approval leaves an empty page`() {
        approveAll()
        val base = Instant.parse("2030-03-01T00:00:00Z")
        val first = queuedUserPhoto(createdAt = base.plusSeconds(1))
        val middle = queuedUserPhoto(createdAt = base.plusSeconds(2))
        val last = queuedUserPhoto(createdAt = base.plusSeconds(3))
        assertEquals(listOf(first, middle, last).map { it.id.toString() }, queuedIds())

        approve("user", middle.id).andExpect(status().isOk)
        assertEquals(listOf(first, last).map { it.id.toString() }, queuedIds())

        approve("user", first.id).andExpect(status().isOk)
        approve("user", last.id).andExpect(status().isOk)
        val page = queue()
        assertEquals(0, page["items"].size())
        assertTrue(page["nextCursor"].isNull)
    }

    // ---- concurrency (probe) ----

    @Test
    fun `two simultaneous approvals produce one applied true, one applied false and one audit row`() {
        val photo = queuedUserPhoto()

        val results = triage.race(
            { approve("user", photo.id).andExpect(status().isOk) },
            { approve("user", photo.id).andExpect(status().isOk) }
        )

        assertEquals(listOf(false, true), results.map { applied(it) }.sorted())
        assertEquals(1, auditFor(photo.id).size)
        assertEquals("APPROVED", photoRow("user_photos", photo.id)["review_status"])
    }

    @Test
    fun `a simultaneous approve and remove never produces a 5xx and ends REMOVED`() {
        val photo = queuedUserPhoto()

        val results = triage.race(
            { approve("user", photo.id) },
            { remove("user", photo.id) }
        )

        val codes = results.map { it.andReturn().response.status }
        assertTrue(codes.all { it < 500 }, "no 5xx, got $codes")
        assertEquals("REMOVED", photoRow("user_photos", photo.id)["status"])
        assertTrue(auditFor(photo.id).size <= 1, "at most one PHOTO_APPROVED row")
    }
}
