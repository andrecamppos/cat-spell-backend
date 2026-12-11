package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.push.model.DeviceToken
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.model.Platform
import com.catspell.api.push.service.PushNotificationService
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import java.time.Clock
import java.util.UUID

/**
 * SANC-04 (push half), D-10: no match or message push is sent to or about a sanctioned user, and device tokens are never
 * touched by a sanction so pushes resume with the same tokens when it ends. The push provider is replaced with a relaxed
 * [PushSendService] mock so provider calls are observed directly. Not @Transactional: the gate eviction runs AFTER_COMMIT.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PushSanctionSuppressionIntegrationTest.MockPushSendConfig::class)
class PushSanctionSuppressionIntegrationTest : BaseIntegrationTest() {

    @TestConfiguration
    class MockPushSendConfig {
        @Bean
        @Primary
        fun mockPushSendService(): PushSendService = mockk(relaxed = true)
    }

    @Autowired lateinit var pushNotificationService: PushNotificationService
    @Autowired lateinit var deviceTokenRepository: DeviceTokenRepository
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var pushSendService: PushSendService

    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUpActions() {
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
        clearMocks(pushSendService)
    }

    private fun createUser(email: String): UUID = userRepository.save(User(email = email, passwordHash = "x")).id!!

    private fun registerDevice(userId: UUID, token: String) {
        deviceTokenRepository.save(
            DeviceToken(userId = userId, deviceId = "dev-$token", token = token, platform = Platform.ANDROID)
        )
    }

    private fun deviceRows(userId: UUID): List<Pair<String, Boolean>> =
        jdbcTemplate.query(
            "SELECT token, active FROM device_tokens WHERE user_id = ? ORDER BY token",
            { rs, _ -> rs.getString("token") to rs.getBoolean("active") },
            userId
        )

    @Test
    fun `tracer - suspended recipient message push is skipped and the device token survives, healthy control still pushes`() {
        val sender = createUser("push-sanc-sender@example.com")
        val suspended = createUser("push-sanc-suspended@example.com")
        val control = createUser("push-sanc-control@example.com")
        registerDevice(suspended, "suspended-tok")
        registerDevice(control, "control-tok")
        val conv = UUID.randomUUID()

        actions.suspend(suspended)

        pushNotificationService.notifyMessage(suspended, conv, UUID.randomUUID(), sender, "S", "hi")

        verify(exactly = 0) { pushSendService.send(any(), any()) }
        assertEquals(listOf("suspended-tok" to true), deviceRows(suspended))

        // Non-vacuous: the same call for an unsanctioned recipient does reach the provider.
        pushNotificationService.notifyMessage(control, conv, UUID.randomUUID(), sender, "S", "hi")

        verify(exactly = 1) { pushSendService.send("control-tok", any()) }
        verify(exactly = 1) { pushSendService.send(any(), any()) }
    }
}
