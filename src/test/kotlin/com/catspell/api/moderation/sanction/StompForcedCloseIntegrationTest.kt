package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.messaging.simp.stomp.StompSession
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock

/**
 * Forced close of live STOMP sessions (SANC-03, D-03). Not @Transactional: the close is triggered AFTER_COMMIT, which never
 * fires inside a test-managed transaction. Written first and run red before the close existed (assumption A8).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class StompForcedCloseIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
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

    private fun twoUsers(tag: String): Pair<SanctionTestSupport.TestUser, SanctionTestSupport.TestUser> =
        support.registerVerifiedUser("close-a-$tag@example.com") to support.registerVerifiedUser("close-b-$tag@example.com")

    @Test
    fun `a suspension closes the live session of the user and leaves another user connected`() {
        val (a, b) = twoUsers("susp")
        val sessionA = stomp.connect(a.token)
        val sessionB = stomp.connect(b.token)
        assertTrue(sessionA.isConnected)

        actions.suspend(a.id)

        assertTrue(stomp.awaitClosed(sessionA), "the suspended user's session must be closed")
        assertTrue(stomp.staysConnected(sessionB), "the control user's session must stay open")
    }

    @Test
    fun `a ban closes the live session of the user and leaves another user connected`() {
        val (a, b) = twoUsers("ban")
        val sessionA = stomp.connect(a.token)
        val sessionB = stomp.connect(b.token)

        actions.ban(a.id)

        assertTrue(stomp.awaitClosed(sessionA), "the banned user's session must be closed")
        assertTrue(stomp.staysConnected(sessionB), "the control user's session must stay open")
    }

    @Test
    fun `every session of the sanctioned user closes`() {
        val (a, b) = twoUsers("multi")
        val first = stomp.connect(a.token)
        val second = stomp.connect(a.token)
        val control = stomp.connect(b.token)

        actions.suspend(a.id)

        assertTrue(stomp.awaitClosed(first), "first session must close")
        assertTrue(stomp.awaitClosed(second), "second session must close")
        assertTrue(stomp.staysConnected(control))
    }

    @Test
    fun `after a lift the user reconnects cleanly and the close is not sticky`() {
        val (a, _) = twoUsers("lift")
        val before: StompSession = stomp.connect(a.token)
        actions.suspend(a.id)
        assertTrue(stomp.awaitClosed(before))

        actions.lift(a.id)

        val after = stomp.tryConnect(a.token)
        assertNotNull(after, "a lifted user must be able to reconnect")
        assertTrue(stomp.staysConnected(after!!))
        assertFalse(before.isConnected)
    }
}
