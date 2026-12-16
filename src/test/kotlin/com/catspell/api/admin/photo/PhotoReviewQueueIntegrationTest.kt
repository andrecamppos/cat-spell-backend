package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.admin.ModerationNoticeTestConfig
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.triage.ReportTriageTestSupport
import io.mockk.clearMocks
import com.catspell.api.email.service.EmailSender
import com.catspell.api.push.service.PushSendService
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
import java.util.UUID

/**
 * ADM-02 / D-03 to D-07, D-09, D-10: `GET /api/admin/photos/review-queue`. Photos are created through the real upload and
 * confirm flow (tracer) or seeded directly in a controlled review state. Not @Transactional.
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

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun items(page: JsonNode): List<JsonNode> = (0 until page["items"].size()).map { page["items"][it] }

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
}
