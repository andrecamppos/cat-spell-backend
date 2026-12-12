package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.EmailChangeRequest
import com.catspell.api.auth.model.EmailChangeRequestRepository
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.HexFormat
import java.util.UUID

/**
 * Denylist enforcement on the email-change flow (SANC-06, D-06, WR-01): a banned mailbox can be neither requested nor
 * confirmed as the new address of another account, with the same 403 ACCOUNT_BANNED that register answers and no side
 * effects. Not @Transactional on purpose: gate eviction runs AFTER_COMMIT, which never fires inside a test-managed
 * transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SanctionEmailChangeDenylistIntegrationTest.MockEmailConfig::class)
class SanctionEmailChangeDenylistIntegrationTest : BaseIntegrationTest() {

    @TestConfiguration
    class MockEmailConfig {
        @Bean
        @Primary
        fun emailSender(): EmailSender = mockk(relaxed = true)
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var emailChangeRequestRepository: EmailChangeRequestRepository
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var emailSender: EmailSender

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions
    private val sentMessages = mutableListOf<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
        clearMocks(emailSender)
        sentMessages.clear()
        every { emailSender.send(capture(sentMessages)) } returns EmailResult(EmailSendStatus.SUCCESS, messageId = "test")
    }

    // ---- helpers ----

    private fun body(result: MvcResult): JsonNode = objectMapper.readTree(result.response.contentAsString)

    private fun changeEmail(token: String, newEmail: String, currentPassword: String = "password123"): MvcResult =
        mockMvc.perform(
            post("/api/auth/change-email").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("currentPassword" to currentPassword, "newEmail" to newEmail)))
        ).andReturn()

    private fun confirmEmailChange(rawToken: String): MvcResult = mockMvc.perform(
        post("/api/auth/confirm-email-change").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(mapOf("token" to rawToken)))
    ).andReturn()

    private fun sha256Hex(raw: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

    private fun pendingEmailChange(userId: UUID, newEmail: String, rawToken: String) {
        emailChangeRequestRepository.save(
            EmailChangeRequest(
                user = userRepository.findById(userId).get(),
                newEmail = newEmail,
                tokenHash = sha256Hex(rawToken),
                expiresAt = clock.instant().plus(Duration.ofHours(1))
            )
        )
    }

    private fun requestRowCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM email_change_requests", Int::class.java)!!

    private fun unusedRequestCount(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM email_change_requests WHERE user_id = ? AND used_at IS NULL", Int::class.java, userId
    )!!

    private fun emailOf(userId: UUID): String =
        jdbcTemplate.queryForObject("SELECT email FROM users WHERE id = ?", String::class.java, userId)!!

    private fun verifiedAtIsSet(userId: UUID): Boolean = jdbcTemplate.queryForObject(
        "SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?", Boolean::class.java, userId
    )!!

    private fun activeRefreshTokenCount(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ? AND revoked = false", Int::class.java, userId
    )!!

    /** The register body: problem+json, code ACCOUNT_BANNED, and neither a sanction end date nor a reason code. */
    private fun assertBannedBody(result: MvcResult, label: String) {
        assertEquals(403, result.response.status, label)
        assertTrue(result.response.contentType!!.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE), label)
        val json = body(result)
        assertEquals("ACCOUNT_BANNED", json["code"].asText(), label)
        assertFalse(json.has("suspendedUntil"), label)
        assertFalse(json.has("reasonCode"), label)
    }

    // ---- request step (T-20-50) ----

    @Test
    fun `change-email to a banned mailbox answers 403 ACCOUNT_BANNED in every spelling and does nothing`() {
        val owner = support.registerVerifiedUser("req-owner@example.com")
        actions.ban(owner.id)
        val requester = support.registerVerifiedUser("req-requester@example.com")

        val spellings = listOf("req-owner@example.com", "REQ-OWNER@EXAMPLE.COM", "req-owner+tag@example.com")
        for (spelling in spellings) {
            sentMessages.clear()
            val rowsBefore = requestRowCount()
            assertBannedBody(changeEmail(requester.token, spelling), spelling)
            assertEquals(rowsBefore, requestRowCount(), spelling)
            assertEquals(0, requestRowCount(), spelling)
            assertTrue(sentMessages.isEmpty(), spelling)
            assertEquals("req-requester@example.com", emailOf(requester.id), spelling)
        }
    }

    @Test
    fun `a denied mailbox with no account row answers 403 as well`() {
        val requester = support.registerVerifiedUser("req-ghost-requester@example.com")
        bannedEmailService.deny("req-ghost@example.com", UUID.randomUUID(), UUID.randomUUID())
        sentMessages.clear()

        assertBannedBody(changeEmail(requester.token, "req-ghost@example.com"), "ghost")
        assertEquals(0, requestRowCount())
        assertTrue(sentMessages.isEmpty())
    }

    @Test
    fun `a wrong current password with a denied target answers INVALID_CURRENT_PASSWORD not ACCOUNT_BANNED`() {
        val owner = support.registerVerifiedUser("req-pw-owner@example.com")
        actions.ban(owner.id)
        val requester = support.registerVerifiedUser("req-pw-requester@example.com")

        val result = changeEmail(requester.token, "req-pw-owner@example.com", currentPassword = "not-my-password")
        assertEquals(403, result.response.status)
        assertEquals("INVALID_CURRENT_PASSWORD", body(result)["code"].asText())
    }

    @Test
    fun `a denied request invalidates no earlier pending request`() {
        val owner = support.registerVerifiedUser("req-prior-owner@example.com")
        actions.ban(owner.id)
        val requester = support.registerVerifiedUser("req-prior-requester@example.com")

        assertEquals(202, changeEmail(requester.token, "req-prior-clean@example.com").response.status)
        assertEquals(1, unusedRequestCount(requester.id))

        assertBannedBody(changeEmail(requester.token, "req-prior-owner@example.com"), "denied")
        assertEquals(1, unusedRequestCount(requester.id))
        assertEquals(1, requestRowCount())
    }

    @Test
    fun `the same denied request twice returns equal bodies and still leaves no row and no mail`() {
        val owner = support.registerVerifiedUser("req-idem-owner@example.com")
        actions.ban(owner.id)
        val requester = support.registerVerifiedUser("req-idem-requester@example.com")
        sentMessages.clear()

        val first = changeEmail(requester.token, "req-idem-owner@example.com")
        val second = changeEmail(requester.token, "req-idem-owner@example.com")
        assertBannedBody(first, "first")
        assertBannedBody(second, "second")
        assertEquals(first.response.contentAsString, second.response.contentAsString)
        assertEquals(0, requestRowCount())
        assertTrue(sentMessages.isEmpty())
    }

    @Test
    fun `a denied attempt consumes no per address throttle token`() {
        val owner = support.registerVerifiedUser("req-bucket-owner@example.com")
        actions.ban(owner.id)
        val requester = support.registerVerifiedUser("req-bucket-requester@example.com")

        // The per-address capacity is 3; five denied attempts would have exhausted it and turned into 429 if they counted.
        repeat(5) { assertBannedBody(changeEmail(requester.token, "req-bucket-owner@example.com"), "attempt $it") }
    }

    @Test
    fun `controls - a clean address is accepted and a lifted or released mailbox is no longer denied`() {
        val requester = support.registerVerifiedUser("req-ctl-requester@example.com")

        // Clean address: 202, exactly one new row, exactly one mail.
        sentMessages.clear()
        assertEquals(202, changeEmail(requester.token, "req-ctl-clean@example.com").response.status)
        assertEquals(1, requestRowCount())
        assertEquals(1, sentMessages.count { it.to == "req-ctl-clean@example.com" })

        // After a lift the owner's mailbox is no longer denied; the owner account row still exists, so the answer is the
        // ordinary 409 duplicate, which proves the denylist no longer refuses it.
        val owner = support.registerVerifiedUser("req-ctl-owner@example.com")
        actions.ban(owner.id)
        assertBannedBody(changeEmail(requester.token, "req-ctl-owner@example.com"), "banned")
        actions.lift(owner.id)
        assertEquals(409, changeEmail(requester.token, "req-ctl-owner@example.com").response.status)

        // A mailbox that is denied and then released (no account row) becomes available: 202.
        val sanctionId = UUID.randomUUID()
        bannedEmailService.deny("req-ctl-released@example.com", UUID.randomUUID(), sanctionId)
        assertBannedBody(changeEmail(requester.token, "req-ctl-released@example.com"), "denied")
        bannedEmailService.releaseForSanction(sanctionId)
        assertEquals(202, changeEmail(requester.token, "req-ctl-released@example.com").response.status)

        // A suspension denylists nothing: the suspended owner's mailbox answers the ordinary 409, never the ban 403.
        val suspended = support.registerVerifiedUser("req-ctl-suspended@example.com")
        actions.suspend(suspended.id)
        assertEquals(409, changeEmail(requester.token, "req-ctl-suspended@example.com").response.status)
    }

    // ---- confirm step (T-20-51) ----

    private fun usedAtOf(rawToken: String): Any? = jdbcTemplate.queryForList(
        "SELECT used_at FROM email_change_requests WHERE token_hash = ?", sha256Hex(rawToken)
    ).single()["used_at"]

    @Test
    fun `confirm toward a target that became denied answers 403 writes nothing and a release makes the same token work`() {
        val requester = support.registerVerifiedUser("conf-requester@example.com")
        val target = "conf-target@example.com"
        pendingEmailChange(requester.id, target, "conf-raw-token")

        // The target becomes denied after the request was issued.
        val sanctionId = UUID.randomUUID()
        bannedEmailService.deny(target, UUID.randomUUID(), sanctionId)
        sentMessages.clear()
        assertEquals(1, activeRefreshTokenCount(requester.id))

        assertBannedBody(confirmEmailChange("conf-raw-token"), "denied confirm")
        assertEquals("conf-requester@example.com", emailOf(requester.id))
        assertTrue(verifiedAtIsSet(requester.id))
        assertNull(usedAtOf("conf-raw-token"), "the token must stay unused")
        assertEquals(1, activeRefreshTokenCount(requester.id), "no refresh token may be revoked")
        assertTrue(sentMessages.isEmpty())

        // Releasing the denylist row proves the refusal did not consume the token.
        bannedEmailService.releaseForSanction(sanctionId)
        assertEquals(200, confirmEmailChange("conf-raw-token").response.status)
        assertEquals(target, emailOf(requester.id))
        assertNotNull(usedAtOf("conf-raw-token"))
        assertEquals(0, activeRefreshTokenCount(requester.id), "a successful swap revokes every session")
    }

    @Test
    fun `confirm toward the mailbox of a banned account answers 403 and leaves the token unused`() {
        val owner = support.registerVerifiedUser("conf-owner@example.com")
        val requester = support.registerVerifiedUser("conf-owner-requester@example.com")
        pendingEmailChange(requester.id, "conf-owner@example.com", "conf-owner-token")
        actions.ban(owner.id)

        assertBannedBody(confirmEmailChange("conf-owner-token"), "owner banned")
        assertEquals("conf-owner-requester@example.com", emailOf(requester.id))
        assertNull(usedAtOf("conf-owner-token"))
        assertEquals(1, activeRefreshTokenCount(requester.id))
    }

    @Test
    fun `the same denied confirm twice returns equal bodies and changes nothing`() {
        val requester = support.registerVerifiedUser("conf-idem-requester@example.com")
        pendingEmailChange(requester.id, "conf-idem-target@example.com", "conf-idem-token")
        bannedEmailService.deny("conf-idem-target@example.com", UUID.randomUUID(), UUID.randomUUID())
        sentMessages.clear()

        val first = confirmEmailChange("conf-idem-token")
        val second = confirmEmailChange("conf-idem-token")
        assertBannedBody(first, "first")
        assertBannedBody(second, "second")
        assertEquals(first.response.contentAsString, second.response.contentAsString)
        assertEquals("conf-idem-requester@example.com", emailOf(requester.id))
        assertNull(usedAtOf("conf-idem-token"))
        assertEquals(1, requestRowCount())
        assertTrue(sentMessages.isEmpty())
    }

    @Test
    fun `a banned requester swapping to another banned mailbox is refused while a swap to a clean address still succeeds`() {
        val otherBanned = support.registerVerifiedUser("conf-other-banned@example.com")
        actions.ban(otherBanned.id)
        val bannedRequester = support.registerVerifiedUser("conf-banned-requester@example.com")
        actions.ban(bannedRequester.id)

        pendingEmailChange(bannedRequester.id, "conf-other-banned@example.com", "conf-banned-to-banned")
        assertBannedBody(confirmEmailChange("conf-banned-to-banned"), "banned to banned")
        assertEquals("conf-banned-requester@example.com", emailOf(bannedRequester.id))
        assertNull(usedAtOf("conf-banned-to-banned"))

        // Existing behavior kept (Pitfall 10): a clean target is still swapped and denied under the requester's own ban.
        pendingEmailChange(bannedRequester.id, "conf-banned-clean@example.com", "conf-banned-to-clean")
        assertEquals(200, confirmEmailChange("conf-banned-to-clean").response.status)
        assertEquals("conf-banned-clean@example.com", emailOf(bannedRequester.id))
        assertTrue(bannedEmailService.isDenied("conf-banned-clean@example.com"))
    }
}
