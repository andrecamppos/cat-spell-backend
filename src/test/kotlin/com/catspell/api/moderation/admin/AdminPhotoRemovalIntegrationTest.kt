package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.every
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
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
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ADM-04 / ADM-06 / D-01, D-03, D-05, D-08, D-13, D-16: `POST /api/admin/photos/{type}/{photoId}/remove`. The removal is a
 * soft delete audited in the same transaction, the owner is told after commit, and no-ops and rejections write nothing and
 * notify nobody. Not @Transactional: AFTER_COMMIT never fires inside a test transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class AdminPhotoRemovalIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    @Value("\${app.moderation.appeal-email}")
    lateinit var appealEmail: String

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var acting: AdminSeed
    private val sent = CopyOnWriteArrayList<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        acting = support.authenticated("photo-ops@example.com")
        sent.clear()
        clearMocks(emailSender, pushSendService)
        every { emailSender.send(any()) } answers {
            sent.add(firstArg())
            EmailResult(EmailSendStatus.SUCCESS)
        }
    }

    // ---- helpers ----

    private fun remove(
        type: String,
        photoId: Any,
        body: Map<String, Any?> = removeBody(),
        token: String? = acting.token
    ): ResultActions {
        val request = post("/api/admin/photos/$type/$photoId/remove")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun removeBody(reason: String? = "Explicit content", reasonCode: String? = "INAPPROPRIATE_CONTENT") =
        mapOf("reasonCode" to reasonCode, "reason" to reason)

    private fun instantOf(value: Any?): Instant = (value as Timestamp).toInstant()

    private fun emailsTo(user: SanctionTestSupport.TestUser) = sent.filter { it.to == user.email }

    // ---- tracer ----

    @Test
    fun `tracer - removing a user photo soft-removes it, audits once and emails the owner`() {
        val user = users.registerVerifiedUser("photo-tracer@example.com")
        users.addUserPhoto(user.token)
        val photo = fixtures.latestUserPhoto(user.id)
        val before = fixtures.photoRow("user_photos", photo.id)
        sent.clear()

        val response = remove("user", photo.id).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(response.response.contentAsString)
        assertEquals(photo.id.toString(), json["photoId"].asText())
        assertEquals("REMOVED", json["status"].asText())
        assertTrue(json["applied"].asBoolean())

        val row = fixtures.photoRow("user_photos", photo.id)
        assertEquals("REMOVED", row["status"])
        assertEquals(ADMIN_TEST_ANCHOR, instantOf(row["removed_at"]))
        assertEquals(acting.admin.id.toString(), row["removed_by_admin_id"].toString())
        assertEquals("INAPPROPRIATE_CONTENT", row["removal_reason_code"])
        assertEquals("Explicit content", row["removal_reason"])
        assertTrue(row["quarantine_state"] in listOf("PENDING", "DONE"), "quarantine_state is ${row["quarantine_state"]}")
        for (column in listOf("s3_key", "thumbnail_s3_key", "medium_s3_key", "display_order")) {
            assertEquals(before[column], row[column], "$column is unchanged")
        }

        val audit = fixtures.auditRows("PHOTO_REMOVED").single()
        assertEquals("SUCCESS", audit["outcome"])
        assertEquals("USER_PHOTO", audit["target_type"])
        assertEquals(photo.id.toString(), audit["target_id"])
        assertEquals("Explicit content", audit["reason"])
        assertEquals(acting.admin.id.toString(), audit["actor_admin_id"].toString())

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer ${user.token}")).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(user).size) }
        val message = emailsTo(user).single()
        assertEquals("A photo was removed from your Cat Spell profile", message.subject)
        for (body in listOf(message.htmlBody, message.textBody)) {
            assertTrue(body.contains("Inappropriate content"), "reason label")
            assertTrue(body.contains("Explicit content"), "admin text")
            assertTrue(body.contains(photo.id.toString()), "reference is the photo id")
            assertTrue(body.contains(appealEmail), "appeal address")
        }
    }
}
