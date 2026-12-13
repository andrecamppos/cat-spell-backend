package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.model.ReportCategory
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.ReportService
import com.catspell.api.push.model.DeviceToken
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.model.Platform
import com.catspell.api.push.service.PushPayload
import com.catspell.api.push.service.PushResult
import com.catspell.api.push.service.PushSendService
import com.catspell.api.push.service.PushSendStatus
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import org.awaitility.Awaitility.await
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * NOTE-02 / D-08 / D-09 / D-11: delivery is after commit, a failing channel never rolls the action back and never skips the
 * other channel, a rejected request sends nothing, and no report or reporter detail reaches any notice. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class ModerationNoticeFailureIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService
    @Autowired lateinit var deviceTokenRepository: DeviceTokenRepository
    @Autowired lateinit var reportService: ReportService

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed
    private val emails = CopyOnWriteArrayList<EmailMessage>()
    private val pushes = CopyOnWriteArrayList<PushPayload>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        clearMocks(emailSender, pushSendService)
        emails.clear()
        pushes.clear()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("notice-fail-ops@example.com")
    }

    // ---- helpers ----

    /** Registers a user with one device, then clears the mocks so only the warn's deliveries are observed. */
    private fun userWithDevice(email: String, token: String): SanctionTestSupport.TestUser {
        val user = users.registerVerifiedUser(email)
        deviceTokenRepository.save(
            DeviceToken(userId = user.id, deviceId = "dev-$token", token = token, platform = Platform.ANDROID)
        )
        clearMocks(emailSender, pushSendService)
        emails.clear()
        pushes.clear()
        return user
    }

    private fun captureEmail() {
        every { emailSender.send(any()) } answers {
            emails.add(firstArg())
            EmailResult(EmailSendStatus.SUCCESS)
        }
    }

    private fun capturePush() {
        every { pushSendService.send(any(), any()) } answers {
            pushes.add(secondArg())
            PushResult(PushSendStatus.SUCCESS)
        }
    }

    private fun warn(userId: Any, body: Map<String, Any?>, token: String? = acting.token): ResultActions {
        val request = post("/api/admin/users/$userId/warn").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun validBody() = mapOf("reasonCode" to "SPAM", "reason" to "notice failure test")

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun assertRowsPersist(userId: UUID) {
        assertEquals(1, count("user_warnings WHERE user_id = '$userId'"), "warning row persists")
        assertEquals(1, count("admin_audit_log WHERE action = 'USER_WARNED' AND target_id = '$userId'"), "audit row persists")
    }

    // ---- failure isolation (NOTE-02, D-11) ----

    @Test
    fun `a failing email sender leaves the warn 200 with its rows and the push still goes out`() {
        val user = userWithDevice("notice-fail-email@example.com", "fail-email-tok")
        every { emailSender.send(any()) } throws RuntimeException("simulated mail outage secret@example.com")
        capturePush()

        warn(user.id, validBody()).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            verify(atLeast = 1) { emailSender.send(any()) }
            assertEquals(1, pushes.size, "the push is not skipped by the email failure")
        }
        assertRowsPersist(user.id)
    }

    @Test
    fun `a failing push sender leaves the warn 200 with its rows and the email still goes out`() {
        val user = userWithDevice("notice-fail-push@example.com", "fail-push-tok")
        captureEmail()
        every { pushSendService.send(any(), any()) } throws RuntimeException("simulated fcm outage")

        warn(user.id, validBody()).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            verify(atLeast = 1) { pushSendService.send(any(), any()) }
            assertEquals(1, emails.count { it.to == user.email }, "the email is not skipped by the push failure")
        }
        assertRowsPersist(user.id)
    }

    @Test
    fun `both channels failing still leaves the warn 200 with its rows`() {
        val user = userWithDevice("notice-fail-both@example.com", "fail-both-tok")
        every { emailSender.send(any()) } throws RuntimeException("simulated mail outage")
        every { pushSendService.send(any(), any()) } throws RuntimeException("simulated fcm outage")

        warn(user.id, validBody()).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            verify(atLeast = 1) { emailSender.send(any()) }
            verify(atLeast = 1) { pushSendService.send(any(), any()) }
        }
        assertRowsPersist(user.id)
    }

    // ---- after commit ----

    @Test
    fun `the notice is sent only after the warning row is visible to another connection`() {
        val user = userWithDevice("notice-aftercommit@example.com", "aftercommit-tok")
        val countAtSend = CopyOnWriteArrayList<Int>()
        every { emailSender.send(any()) } answers {
            countAtSend.add(
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_warnings WHERE user_id = ?", Int::class.java, user.id)!!
            )
            EmailResult(EmailSendStatus.SUCCESS)
        }

        warn(user.id, validBody()).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, countAtSend.size) }
        assertEquals(listOf(1), countAtSend.toList(), "the warning was committed before the send ran")
    }

    // ---- rejected requests send nothing (D-08) ----

    @Test
    fun `a 400, a 404 and a 401 send no notice on either channel`() {
        val user = userWithDevice("notice-rejected@example.com", "rejected-tok")
        captureEmail()
        capturePush()

        warn(user.id, mapOf("reasonCode" to "SPAM", "reason" to "   ")).andExpect(status().isBadRequest)
        warn(UUID.randomUUID(), validBody()).andExpect(status().isNotFound)
        warn(user.id, validBody(), token = null).andExpect(status().isUnauthorized)

        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(4)).untilAsserted {
            assertTrue(emails.isEmpty(), "no email")
            assertTrue(pushes.isEmpty(), "no push")
        }
        assertEquals(0, count("user_warnings"))
    }

    // ---- D-09: no reporter or report detail in any channel ----

    @Test
    fun `a notice for a user with a report against them contains no report or reporter detail`() {
        val reporter = users.registerVerifiedUser("notice-reporter@example.com")
        val warned = userWithDevice("notice-reported@example.com", "reported-tok")
        val detailsText = "details text"
        val reportId = reportService.report(reporter.id, warned.id, ReportCategory.HARASSMENT, detailsText, alsoBlock = false)
        clearMocks(emailSender, pushSendService)
        emails.clear()
        pushes.clear()
        captureEmail()
        capturePush()

        warn(warned.id, validBody()).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(1, emails.count { it.to == warned.email })
            assertEquals(1, pushes.size)
        }
        val secrets = listOf(reporter.id.toString(), reporter.email, reportId.toString(), detailsText)
        val notice = emails.single { it.to == warned.email }
        val push = pushes.single()
        val surfaces = mapOf(
            "subject" to notice.subject, "html" to notice.htmlBody, "text" to notice.textBody,
            "push title" to push.title, "push body" to push.body, "push data" to push.data.toString()
        )
        surfaces.forEach { (name, value) ->
            secrets.forEach { secret -> assertFalse(value.contains(secret), "$name leaks '$secret'") }
        }
    }
}
