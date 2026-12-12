package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.push.presence.PresenceRegistry
import org.awaitility.Awaitility
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.messaging.simp.stomp.StompSession
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter
import org.springframework.test.web.servlet.MockMvc
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * The guaranteed floor of STOMP enforcement (SANC-03, D-03): CONNECT, SEND and SUBSCRIBE from a restricted user are refused
 * even when the forced close never happens. Sanctions are seeded by JDBC plus gate.invalidate, which publishes no event and
 * therefore closes nothing, so these cases hold independently of StompSessionTerminator succeeding on the committing thread.
 * Not @Transactional.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class StompSanctionEnforcementIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var presenceRegistry: PresenceRegistry
    @Autowired lateinit var clock: Clock

    @LocalServerPort
    var port: Int = 0

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions
    private lateinit var stomp: StompTestSupport

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
        stomp = StompTestSupport(port)
    }

    @AfterEach
    fun tearDownSupport() {
        stomp.close()
    }

    /** Inserts a sanction row directly and evicts the gate; no SanctionChangedEvent is published, so nothing is closed. */
    private fun seed(userId: UUID, type: String) {
        val now = clock.instant()
        val endsAt = if (type == "BAN") null else Timestamp.from(now.plus(Duration.ofHours(1)))
        jdbcTemplate.update(
            """
            INSERT INTO user_sanctions (id, user_id, type, reason_code, starts_at, ends_at, created_by_admin_id)
            VALUES (?, ?, ?, 'HARASSMENT', ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(), userId, type, Timestamp.from(now.minusSeconds(60)), endsAt, actions.adminId
        )
        gate.invalidate(userId)
        assertTrue(gate.isRestricted(userId), "the seeded $type must be visible to the gate")
    }

    private fun send(session: StompSession, matchId: UUID, body: String) =
        stomp.send(session, "/app/chat.send", mapOf("matchId" to matchId.toString(), "content" to body))

    private fun countMessages(body: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages WHERE content = ?", Int::class.java, body) ?: 0

    private fun awaitPersisted(body: String): Boolean =
        try {
            Awaitility.await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).until { countMessages(body) == 1 }
            true
        } catch (_: org.awaitility.core.ConditionTimeoutException) {
            false
        }

    private fun uniqueBody(tag: String) = "$tag-${UUID.randomUUID()}"

    private fun pair(tag: String): Triple<SanctionTestSupport.TestUser, SanctionTestSupport.TestUser, UUID> {
        val a = support.setupUser("floor-a-$tag@example.com", "FloorA$tag", "FEMALE", "CatA$tag")
        val b = support.setupUser("floor-b-$tag@example.com", "FloorB$tag", "MALE", "CatB$tag")
        return Triple(a, b, support.matchPair(a, b))
    }

    private fun assertSendIsDropped(type: String, tag: String) {
        val (a, _, matchId) = pair(tag)
        val c = support.setupUser("floor-c-$tag@example.com", "FloorC$tag", "FEMALE", "CatC$tag")
        val d = support.setupUser("floor-d-$tag@example.com", "FloorD$tag", "MALE", "CatD$tag")
        val controlMatch = support.matchPair(c, d)

        val sessionA = stomp.connect(a.token)
        val sessionC = stomp.connect(c.token)

        seed(a.id, type)

        val droppedBody = uniqueBody("dropped")
        send(sessionA, matchId, droppedBody)
        val controlBody = uniqueBody("control")
        send(sessionC, controlMatch, controlBody)

        assertTrue(awaitPersisted(controlBody), "the control send by an unrestricted user must persist")
        Thread.sleep(2000)
        assertEquals(0, countMessages(droppedBody), "a restricted user's message must never be persisted")
        assertTrue(stomp.awaitClosed(sessionA), "the restricted session must be closed by the interceptor")
        assertTrue(sessionC.isConnected)
    }

    @Test
    fun `a SEND by a suspended user over an open session is dropped and persists nothing`() {
        assertSendIsDropped("SUSPENSION", "s1")
    }

    @Test
    fun `a SEND by a banned user over an open session is dropped and persists nothing`() {
        assertSendIsDropped("BAN", "b1")
    }

    @Test
    fun `a SUBSCRIBE by a restricted participant is never registered and closes the session`() {
        val (a, b, matchId) = pair("sub")
        val sessionA = stomp.connect(a.token)
        val sessionB = stomp.connect(b.token)

        val firstBody = uniqueBody("seed-conversation")
        send(sessionB, matchId, firstBody)
        assertTrue(awaitPersisted(firstBody))
        val conversationId = support.conversationIds(a.token).single()

        // Non-vacuous control: the unrestricted participant's subscription is registered.
        sessionB.subscribe("/topic/chat/$conversationId", object : StompSessionHandlerAdapter() {})
        Awaitility.await().atMost(Duration.ofSeconds(5))
            .until { presenceRegistry.isViewingConversation(b.id, conversationId) }

        seed(a.id, "SUSPENSION")
        sessionA.subscribe("/topic/chat/$conversationId", object : StompSessionHandlerAdapter() {})

        assertTrue(stomp.awaitClosed(sessionA), "the restricted session must be closed")
        assertFalse(presenceRegistry.isViewingConversation(a.id, conversationId))
    }

    private fun assertConnectRefused(type: String, tag: String) {
        val a = support.registerVerifiedUser("floor-conn-$tag@example.com")
        seed(a.id, type)

        val session = stomp.tryConnect(a.token)

        assertTrue(session == null || stomp.awaitClosed(session), "a restricted CONNECT must not yield a stable session")
        Thread.sleep(500)
        assertFalse(presenceRegistry.isOnline(a.id), "no session may reach the presence registry")
    }

    @Test
    fun `a CONNECT by a suspended user never yields a stable session`() {
        assertConnectRefused("SUSPENSION", "susp")
    }

    @Test
    fun `a CONNECT by a banned user never yields a stable session`() {
        assertConnectRefused("BAN", "ban")
    }

    @Test
    fun `after a lift and after an expiry a fresh CONNECT and SEND work again`() {
        val (a, _, matchId) = pair("back")

        actions.suspend(a.id)
        actions.lift(a.id)
        val afterLift = stomp.connect(a.token)
        val liftBody = uniqueBody("after-lift")
        send(afterLift, matchId, liftBody)
        assertTrue(awaitPersisted(liftBody), "a lifted user's message must persist")
        assertTrue(afterLift.isConnected)

        actions.suspend(a.id)
        assertTrue(stomp.awaitClosed(afterLift))
        actions.expire(a.id)
        val afterExpiry = stomp.connect(a.token)
        val expiryBody = uniqueBody("after-expiry")
        send(afterExpiry, matchId, expiryBody)
        assertTrue(awaitPersisted(expiryBody), "a message after the suspension ran out must persist")
    }

    @Test
    fun `a sanction through the service closes the session and refuses a new CONNECT while active`() {
        val a = support.registerVerifiedUser("floor-both@example.com")
        val session = stomp.connect(a.token)
        Awaitility.await().atMost(Duration.ofSeconds(5)).until { presenceRegistry.isOnline(a.id) }

        actions.suspend(a.id)

        assertTrue(stomp.awaitClosed(session))
        Awaitility.await().atMost(Duration.ofSeconds(5)).until { !presenceRegistry.isOnline(a.id) }

        val retry = stomp.tryConnect(a.token)
        assertTrue(retry == null || stomp.awaitClosed(retry), "a CONNECT while the suspension is active must be refused")
        Thread.sleep(500)
        assertFalse(presenceRegistry.isOnline(a.id))
    }
}
