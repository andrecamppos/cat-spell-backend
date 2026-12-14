package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ADM-06 / NOTE-02 tracer: after `POST /api/admin/users/{id}/warn` commits, the user's account email receives exactly one
 * fixed-subject notice with the reason label, the admin's text, the warning id and the appeal address. Not @Transactional:
 * AFTER_COMMIT never fires inside a test transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class ModerationNoticeEmailIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    @Value("\${app.moderation.appeal-email}")
    lateinit var appealEmail: String

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed
    private val sent = CopyOnWriteArrayList<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("notice-ops@example.com")
    }

    /** Registers the user (which sends a verification email), then starts capturing from a clean slate. */
    private fun registerAndCapture(email: String): SanctionTestSupport.TestUser {
        val user = users.registerVerifiedUser(email)
        clearMocks(emailSender, pushSendService)
        sent.clear()
        every { emailSender.send(any()) } answers {
            sent.add(firstArg())
            EmailResult(EmailSendStatus.SUCCESS)
        }
        return user
    }

    private fun warn(userId: Any, body: Map<String, Any?>): ResultActions =
        mockMvc.perform(
            post("/api/admin/users/$userId/warn")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
        )

    @Test
    fun `tracer - a warn emails the user one escaped notice with the reason, reference id and appeal address`() {
        val user = registerAndCapture("notice-email-warned@example.com")
        val reason = "Repeated promotional links"

        val response = warn(user.id, mapOf("reasonCode" to "SPAM", "reason" to reason)).andExpect(status().isOk).andReturn()
        val warningId = objectMapper.readTree(response.response.contentAsString)["warningId"].asText()

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(1, sent.count { it.to == user.email })
        }
        val message = sent.single { it.to == user.email }
        assertEquals("Warning about your Cat Spell account", message.subject)
        for (body in listOf(message.htmlBody, message.textBody)) {
            assertTrue(body.contains("Spam"), "reason label")
            assertTrue(body.contains(reason), "admin text")
            assertTrue(body.contains(warningId), "reference id is the warning id")
            assertTrue(body.contains(appealEmail), "appeal address")
        }
        assertTrue(message.textBody.contains("access to Cat Spell is unaffected"), "a warning states access is unaffected")
    }
}
