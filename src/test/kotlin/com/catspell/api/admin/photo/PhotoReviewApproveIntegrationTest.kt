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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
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
}
