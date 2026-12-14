package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.push.model.DeviceToken
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.model.Platform
import com.catspell.api.push.service.PushNotificationService
import com.catspell.api.push.service.PushPayload
import com.catspell.api.push.service.PushResult
import com.catspell.api.push.service.PushSendStatus
import com.catspell.api.push.service.PushSendService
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
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * D-12 / A5: a notice is pushed to every active device token of the user, with the reason label and the appeal address but
 * never the admin's free text, and it is pushed even to a suspended or banned user while match and message pushes to that
 * user stay suppressed. Not @Transactional: the notice is delivered AFTER_COMMIT.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class ModerationNoticePushIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService
    @Autowired lateinit var deviceTokenRepository: DeviceTokenRepository
    @Autowired lateinit var pushNotificationService: PushNotificationService
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    @Value("\${app.moderation.appeal-email}")
    lateinit var appealEmail: String

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed
    private lateinit var sanctions: SanctionActions
    private val pushed = CopyOnWriteArrayList<Pair<String, PushPayload>>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("notice-push-ops@example.com")
        sanctions = SanctionActions(sanctionService, accessGate, jdbcTemplate, clock)
    }

    /** Registers the user (which sends a verification email), then clears the mocks and starts capturing pushes. */
    private fun registerAndCapture(email: String): SanctionTestSupport.TestUser {
        val user = users.registerVerifiedUser(email)
        clearMocks(emailSender, pushSendService)
        pushed.clear()
        every { pushSendService.send(any(), any()) } answers {
            pushed.add(firstArg<String>() to secondArg())
            PushResult(PushSendStatus.SUCCESS)
        }
        return user
    }

    private fun registerDevice(userId: UUID, token: String) {
        deviceTokenRepository.save(
            DeviceToken(userId = userId, deviceId = "dev-$token", token = token, platform = Platform.ANDROID)
        )
    }

    private fun warn(userId: Any, reason: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/users/$userId/warn")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "HARASSMENT", "reason" to reason)))
        )

    @Test
    fun `a warned user gets one push per active device with the label and appeal address but not the free text`() {
        val user = registerAndCapture("notice-push-two@example.com")
        registerDevice(user.id, "notice-tok-1")
        registerDevice(user.id, "notice-tok-2")
        val freeText = "private admin detail xyzzy"

        warn(user.id, freeText).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(setOf("notice-tok-1", "notice-tok-2"), pushed.map { it.first }.toSet())
        }
        assertEquals(2, pushed.size, "one push per token")
        pushed.forEach { (_, payload) ->
            assertEquals(mapOf("type" to "moderation_notice", "kind" to "WARNING"), payload.data)
            assertTrue(payload.body.contains("Harassment"), "reason label")
            assertTrue(payload.body.contains(appealEmail), "appeal address")
            assertFalse(payload.body.contains(freeText), "free text never on the lock screen")
            assertFalse(payload.title.contains(freeText))
        }
    }

    @Test
    fun `a user without a device token is warned, no push is sent and the email still goes out`() {
        val user = registerAndCapture("notice-push-none@example.com")

        warn(user.id, "no device").andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            verify(exactly = 1) { emailSender.send(match { it.to == user.email }) }
        }
        verify(exactly = 0) { pushSendService.send(any(), any()) }
        assertTrue(pushed.isEmpty())
    }

    @Test
    fun `a banned user still receives the notice push while message pushes to them stay suppressed`() {
        val sender = registerAndCapture("notice-push-sender@example.com")
        val banned = users.registerVerifiedUser("notice-push-banned@example.com")
        registerDevice(banned.id, "banned-notice-tok")
        sanctions.ban(banned.id)

        warn(banned.id, "warned while banned").andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(listOf("banned-notice-tok"), pushed.map { it.first })
        }
        assertEquals("moderation_notice", pushed.single().second.data["type"])

        // Control: the gate was not loosened, a message push to the same banned user is still dropped.
        pushed.clear()
        pushNotificationService.notifyMessage(banned.id, UUID.randomUUID(), UUID.randomUUID(), sender.id, "S", "hello")
        assertTrue(pushed.isEmpty(), "message push to a banned user stays suppressed")
    }

    @Test
    fun `a suspended user still receives the notice push while match pushes involving them stay suppressed`() {
        val other = registerAndCapture("notice-push-other@example.com")
        val suspended = users.registerVerifiedUser("notice-push-suspended@example.com")
        registerDevice(suspended.id, "susp-notice-tok")
        registerDevice(other.id, "other-tok")
        sanctions.suspend(suspended.id)

        warn(suspended.id, "warned while suspended").andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(listOf("susp-notice-tok"), pushed.map { it.first })
        }

        pushed.clear()
        pushNotificationService.notifyMatch(listOf(other.id, suspended.id), UUID.randomUUID())
        assertTrue(pushed.isEmpty(), "match push involving a suspended user stays suppressed")
    }
}
