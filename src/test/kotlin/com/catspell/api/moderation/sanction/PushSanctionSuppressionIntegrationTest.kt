package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.match.service.MatchService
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
import org.awaitility.Awaitility.await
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
import java.time.Duration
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
    @Autowired lateinit var matchService: MatchService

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

    @Test
    fun `notifyMatch sends nothing for either user when one participant is suspended or banned, and pushes when neither is restricted`() {
        val a = createUser("push-sanc-match-a@example.com")
        val b = createUser("push-sanc-match-b@example.com")
        registerDevice(a, "match-a-tok")
        registerDevice(b, "match-b-tok")
        val matchId = UUID.randomUUID()

        actions.suspend(b)
        pushNotificationService.notifyMatch(listOf(a, b), matchId)
        verify(exactly = 0) { pushSendService.send(any(), any()) }

        actions.lift(b)
        actions.ban(b)
        pushNotificationService.notifyMatch(listOf(a, b), matchId)
        verify(exactly = 0) { pushSendService.send(any(), any()) }

        // Control: with the ban lifted both offline users are pushed, so the pipeline is live.
        actions.lift(b)
        pushNotificationService.notifyMatch(listOf(a, b), matchId)
        verify(exactly = 1) { pushSendService.send("match-a-tok", any()) }
        verify(exactly = 1) { pushSendService.send("match-b-tok", any()) }
    }

    @Test
    fun `match created event for a pair with a suspended participant sends no push, while an unsanctioned pair does`() {
        val a = createUser("push-sanc-pipe-a@example.com")
        val b = createUser("push-sanc-pipe-b@example.com")
        val c = createUser("push-sanc-pipe-c@example.com")
        val d = createUser("push-sanc-pipe-d@example.com")
        listOf(a to "pipe-a-tok", b to "pipe-b-tok", c to "pipe-c-tok", d to "pipe-d-tok").forEach { (u, t) -> registerDevice(u, t) }
        actions.suspend(b)

        // createMatch publishes MatchCreatedEvent; PushNotificationListener handles it asynchronously AFTER_COMMIT.
        matchService.createMatch(a, b)

        await().during(Duration.ofMillis(1500)).atMost(Duration.ofSeconds(4)).untilAsserted {
            verify(exactly = 0) { pushSendService.send(any(), any()) }
        }

        // Positive control: an unsanctioned pair reaches the provider through the same pipeline.
        matchService.createMatch(c, d)

        await().atMost(Duration.ofSeconds(5)).untilAsserted {
            verify(atLeast = 1) { pushSendService.send("pipe-c-tok", any()) }
            verify(atLeast = 1) { pushSendService.send("pipe-d-tok", any()) }
        }
        verify(exactly = 0) { pushSendService.send("pipe-a-tok", any()) }
        verify(exactly = 0) { pushSendService.send("pipe-b-tok", any()) }
    }

    @Test
    fun `message push for a restricted recipient is suppressed at the service boundary (ChatService refuses the send itself)`() {
        val sender = createUser("push-sanc-boundary-sender@example.com")
        val banned = createUser("push-sanc-boundary-banned@example.com")
        registerDevice(banned, "boundary-tok")
        actions.ban(banned)

        pushNotificationService.notifyMessage(banned, UUID.randomUUID(), UUID.randomUUID(), sender, "S", "hello")

        verify(exactly = 0) { pushSendService.send(any(), any()) }
    }

    @Test
    fun `device tokens are identical before and after suspend, ban and lift`() {
        val user = createUser("push-sanc-retention@example.com")
        registerDevice(user, "retain-tok-1")
        registerDevice(user, "retain-tok-2")
        val baseline = deviceRows(user)
        assertEquals(listOf("retain-tok-1" to true, "retain-tok-2" to true), baseline)

        actions.suspend(user)
        assertEquals(baseline, deviceRows(user))

        actions.ban(user)
        assertEquals(baseline, deviceRows(user))

        actions.lift(user)
        assertEquals(baseline, deviceRows(user))
    }

    @Test
    fun `pushes resume with the same stored token after a ban is lifted or a suspension expires, without replaying suppressed pushes`() {
        val sender = createUser("push-sanc-resume-sender@example.com")
        val banned = createUser("push-sanc-resume-banned@example.com")
        val suspended = createUser("push-sanc-resume-suspended@example.com")
        registerDevice(banned, "resume-ban-tok")
        registerDevice(suspended, "resume-susp-tok")
        val conv = UUID.randomUUID()

        actions.ban(banned)
        actions.suspend(suspended)
        pushNotificationService.notifyMessage(banned, conv, UUID.randomUUID(), sender, "S", "while banned")
        pushNotificationService.notifyMessage(suspended, conv, UUID.randomUUID(), sender, "S", "while suspended")
        verify(exactly = 0) { pushSendService.send(any(), any()) }

        actions.lift(banned)
        actions.expire(suspended)
        verify(exactly = 0) { pushSendService.send(any(), any()) }

        pushNotificationService.notifyMessage(banned, conv, UUID.randomUUID(), sender, "S", "after lift")
        pushNotificationService.notifyMessage(suspended, conv, UUID.randomUUID(), sender, "S", "after expiry")

        verify(exactly = 1) { pushSendService.send("resume-ban-tok", any()) }
        verify(exactly = 1) { pushSendService.send("resume-susp-tok", any()) }
        verify(exactly = 2) { pushSendService.send(any(), any()) }
    }

    @Test
    fun `message push from a suspended sender to a healthy recipient is suppressed, and sent once after the suspension expires`() {
        val sender = createUser("push-sanc-restricted-sender@example.com")
        val recipient = createUser("push-sanc-healthy-recipient@example.com")
        registerDevice(recipient, "healthy-tok")
        val conv = UUID.randomUUID()

        actions.suspend(sender)
        pushNotificationService.notifyMessage(recipient, conv, UUID.randomUUID(), sender, "S", "in flight")
        verify(exactly = 0) { pushSendService.send(any(), any()) }

        actions.expire(sender)
        pushNotificationService.notifyMessage(recipient, conv, UUID.randomUUID(), sender, "S", "after expiry")
        verify(exactly = 1) { pushSendService.send("healthy-tok", any()) }
    }
}
