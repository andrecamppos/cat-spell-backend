package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Seeds one waitlist row supplying every NOT NULL column (the create-drop test schema has no DB defaults). */
private fun seedWaitlistEntry(jdbcTemplate: org.springframework.jdbc.core.JdbcTemplate, email: String, status: String): UUID {
    val id = UUID.randomUUID()
    val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    jdbcTemplate.update(
        """
        INSERT INTO waitlist_entries (id, email, normalized_email, status, confirm_token_hash, confirm_token_expires_at,
                                      confirmed_at, invited_at, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent(),
        id,
        email,
        email.lowercase(),
        status,
        "hash-$id".take(64),
        Timestamp.from(now.plus(7, ChronoUnit.DAYS)),
        if (status == "PENDING") null else Timestamp.from(now),
        if (status == "INVITED") Timestamp.from(now) else null,
        Timestamp.from(now),
        Timestamp.from(now)
    )
    return id
}

/**
 * ADM-11 / ADM-12 / D-08 / D-09: invite issuance and waitlist conversion with an admin JWT, a mandatory reason and
 * one audit row written in the same transaction as the mutation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, AdminOperatorActionsIntegrationTest.MockEmailConfig::class)
@TestPropertySource(properties = ["app.waitlist.invite-send-timeout-ms=1000"])
class AdminOperatorActionsIntegrationTest : BaseIntegrationTest() {

    @TestConfiguration
    class MockEmailConfig {
        @Bean
        @Primary
        fun emailSender(): EmailSender = mockk(relaxed = true)
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var userRepository: UserRepository

    private val sentMessages = CopyOnWriteArrayList<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        clearMocks(emailSender)
        sentMessages.clear()
        every { emailSender.send(capture(sentMessages)) } returns EmailResult(EmailSendStatus.SUCCESS, messageId = "test")
    }

    private fun inviteCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM invites", Int::class.java)!!

    private fun auditCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Int::class.java)!!

    private fun sha256Hex(s: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))

    private fun issue(token: String?, body: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/invites")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .apply { if (token != null) header(HttpHeaders.AUTHORIZATION, support.bearer(token)) }
        )

    private fun codeOf(result: ResultActions): String =
        objectMapper.readTree(result.andReturn().response.contentAsString)["code"].asText()

    /** Every text column of every audit row, concatenated, for raw-secret absence checks. */
    private fun allAuditText(): String =
        jdbcTemplate.queryForList(
            """
            SELECT COALESCE(attempted_email, '') || '|' || action || '|' || COALESCE(target_type, '') || '|' ||
                   COALESCE(target_id, '') || '|' || COALESCE(reason, '') || '|' || outcome || '|' ||
                   COALESCE(ip, '') || '|' || COALESCE(user_agent, '') || '|' || COALESCE(details, '')
            FROM admin_audit_log
            """.trimIndent(),
            String::class.java
        ).joinToString("\n")

    // ---- Task 1: invite issuance ----

    @Test
    fun `issuing an invite with an admin token stores a hashed code and one audit row`() {
        val seed = support.authenticated()

        val result = issue(seed.token, """{"reason":"partner outreach"}""")
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.code").isNotEmpty)
        val code = codeOf(result)

        assertEquals(1, inviteCount())
        assertEquals(sha256Hex(code), jdbcTemplate.queryForObject("SELECT code_hash FROM invites", String::class.java))
        assertEquals(1, auditCount())
        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log")
        assertEquals("INVITE_ISSUED", row["action"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(seed.admin.id, row["actor_admin_id"])
        assertEquals("partner outreach", row["reason"])
        assertEquals("INVITE", row["target_type"])
        val targetId = row["target_id"] as String
        assertTrue(Regex("^[0-9a-f]{12}$").matches(targetId), "target id must be 12 lowercase hex chars, was $targetId")
        assertEquals(sha256Hex(code).take(12), targetId)
        assertFalse(allAuditText().contains(code), "the raw invite code must never appear in an audit column")
    }

    @Test
    fun `a real referrer is named in details and an unknown referrer is rejected without side effects`() {
        val seed = support.authenticated()
        val referrerId = requireNotNull(userRepository.save(User(email = "referrer@example.com", passwordHash = "x")).id)

        val code = codeOf(
            issue(seed.token, """{"referrerUserId":"$referrerId","reason":"friend of the family"}""")
                .andExpect(status().isCreated)
        )

        assertEquals("referrer=$referrerId", jdbcTemplate.queryForObject("SELECT details FROM admin_audit_log", String::class.java))
        assertFalse(allAuditText().contains(code))
        assertEquals(1, inviteCount())

        val unknown = UUID.randomUUID()
        issue(seed.token, """{"referrerUserId":"$unknown","reason":"nobody"}""").andExpect(status().isBadRequest)

        assertEquals(1, inviteCount(), "an unknown referrer must not issue a second invite")
        assertEquals(1, auditCount(), "an unknown referrer must not leave an audit row")
    }

    @Test
    fun `issuing an invite without a token is 401 with no rows`() {
        issue(null, """{"reason":"partner outreach"}""").andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
        assertEquals(0, auditCount())
        assertNotNull(support)
    }
}
