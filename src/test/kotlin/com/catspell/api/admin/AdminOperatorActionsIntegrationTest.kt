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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

    // ---- Task 2: waitlist conversion ----

    private fun convert(id: UUID, token: String?, body: String? = """{"reason":"batch 1"}"""): ResultActions =
        mockMvc.perform(
            post("/api/admin/waitlist/{id}/invite", id)
                .apply { if (body != null) contentType(MediaType.APPLICATION_JSON).content(body) }
                .apply { if (token != null) header(HttpHeaders.AUTHORIZATION, support.bearer(token)) }
        )

    private fun entryStatus(id: UUID): String =
        jdbcTemplate.queryForObject("SELECT status FROM waitlist_entries WHERE id = ?", String::class.java, id)!!

    private fun assertNothingChanged(id: UUID, expectedStatus: String) {
        assertEquals(expectedStatus, entryStatus(id))
        assertEquals(0, inviteCount())
        assertEquals(0, auditCount())
        assertEquals(0, sentMessages.size)
    }

    @Test
    fun `converting a confirmed entry with a reason issues the invite and writes one audit row`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "convert-ok@example.com", "CONFIRMED")

        val result = convert(id, seed.token)
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.entryId").value(id.toString()))
            .andExpect(jsonPath("$.code").isNotEmpty)
        val code = codeOf(result)

        assertEquals("INVITED", entryStatus(id))
        assertEquals(1, sentMessages.size)
        assertEquals(1, inviteCount())
        assertEquals(1, auditCount())
        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log")
        assertEquals("WAITLIST_CONVERTED", row["action"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(seed.admin.id, row["actor_admin_id"])
        assertEquals("WAITLIST_ENTRY", row["target_type"])
        assertEquals(id.toString(), row["target_id"])
        assertEquals("batch 1", row["reason"])
        assertFalse(allAuditText().contains(code), "the raw invite code must never appear in an audit column")
    }

    @Test
    fun `a missing body or an invalid reason is 400 and changes nothing while 1000 characters is accepted`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "convert-validation@example.com", "CONFIRMED")

        convert(id, seed.token, body = null).andExpect(status().isBadRequest)
        convert(id, seed.token, body = "").andExpect(status().isBadRequest)
        convert(id, seed.token, body = "{}").andExpect(status().isBadRequest)
        convert(id, seed.token, body = """{"reason":""}""").andExpect(status().isBadRequest)
        convert(id, seed.token, body = """{"reason":"   "}""").andExpect(status().isBadRequest)
        convert(id, seed.token, body = """{"reason":null}""").andExpect(status().isBadRequest)
        convert(id, seed.token, body = """{"reason":"${"a".repeat(1001)}"}""").andExpect(status().isBadRequest)
        assertNothingChanged(id, "CONFIRMED")

        val longReason = "b".repeat(1000)
        convert(id, seed.token, body = """{"reason":"$longReason"}""").andExpect(status().isCreated)
        assertEquals(longReason, jdbcTemplate.queryForObject("SELECT reason FROM admin_audit_log", String::class.java))
    }

    @Test
    fun `the invite endpoint applies the same reason rules`() {
        val seed = support.authenticated()

        issue(seed.token, "{}").andExpect(status().isBadRequest)
        issue(seed.token, """{"reason":"  "}""").andExpect(status().isBadRequest)
        issue(seed.token, """{"reason":"${"a".repeat(1001)}"}""").andExpect(status().isBadRequest)
        assertEquals(0, inviteCount())
        assertEquals(0, auditCount())

        val longReason = "c".repeat(1000)
        issue(seed.token, """{"reason":"$longReason"}""").andExpect(status().isCreated)
        assertEquals(longReason, jdbcTemplate.queryForObject("SELECT reason FROM admin_audit_log", String::class.java))
    }

    @Test
    fun `a failed or hung email rolls back the conversion and its audit row`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "convert-502@example.com", "CONFIRMED")

        every { emailSender.send(any()) } returns EmailResult(EmailSendStatus.ERROR, errorDetail = "provider down")
        convert(id, seed.token).andExpect(status().isBadGateway)
        assertNothingChanged(id, "CONFIRMED")

        every { emailSender.send(any()) } throws RuntimeException("smtp exploded")
        convert(id, seed.token).andExpect(status().isBadGateway)
        assertNothingChanged(id, "CONFIRMED")

        every { emailSender.send(any()) } answers {
            Thread.sleep(10_000)
            EmailResult(EmailSendStatus.SUCCESS, messageId = "late")
        }
        convert(id, seed.token).andExpect(status().isBadGateway)
        assertNothingChanged(id, "CONFIRMED")
    }

    @Test
    fun `rejected conversions leave no audit row and send no email`() {
        val seed = support.authenticated()
        val pending = seedWaitlistEntry(jdbcTemplate, "convert-pending@example.com", "PENDING")
        val invited = seedWaitlistEntry(jdbcTemplate, "convert-invited@example.com", "INVITED")

        convert(pending, seed.token).andExpect(status().isConflict)
        convert(invited, seed.token).andExpect(status().isConflict)
        convert(UUID.randomUUID(), seed.token).andExpect(status().isNotFound)

        assertEquals(0, inviteCount())
        assertEquals(0, auditCount())
        assertEquals(0, sentMessages.size)
        assertEquals("PENDING", entryStatus(pending))
        assertEquals("INVITED", entryStatus(invited))
    }

    @Test
    fun `two simultaneous conversions of one entry produce one winner one invite one email one audit row`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "convert-race@example.com", "CONFIRMED")
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val statuses = CopyOnWriteArrayList<Int>()
        try {
            val futures = (1..2).map {
                pool.submit {
                    start.await()
                    statuses.add(convert(id, seed.token).andReturn().response.status)
                }
            }
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(listOf(201, 409), statuses.sorted())
        assertEquals(1, inviteCount())
        assertEquals(1, sentMessages.size)
        assertEquals(1, auditCount())
        assertEquals("INVITED", entryStatus(id))
    }

    @Test
    fun `listing the waitlist needs an admin token and writes no audit row`() {
        val seed = support.authenticated()
        seedWaitlistEntry(jdbcTemplate, "listed@example.com", "CONFIRMED")

        mockMvc.perform(get("/api/admin/waitlist?status=confirmed").header(HttpHeaders.AUTHORIZATION, support.bearer(seed.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].email").value("listed@example.com"))
        mockMvc.perform(get("/api/admin/waitlist?status=confirmed")).andExpect(status().isUnauthorized)

        assertEquals(0, auditCount())
    }

    // ---- Task 3: contract edges ----

    @Test
    fun `a reason is stored trimmed`() {
        val seed = support.authenticated()

        issue(seed.token, """{"reason":"   padded reason \t "}""").andExpect(status().isCreated)

        assertEquals("padded reason", jdbcTemplate.queryForObject("SELECT reason FROM admin_audit_log", String::class.java))
    }

    @Test
    fun `a reason with newlines quotes markup and non-ascii text round trips unchanged`() {
        val seed = support.authenticated()
        val reason = "line one\nline \"two\" <script>alert('x')</script> café 猫 🐱 100% ; DROP TABLE invites;--"
        val body = objectMapper.writeValueAsString(mapOf("reason" to reason))

        issue(seed.token, body).andExpect(status().isCreated)

        assertEquals(reason, jdbcTemplate.queryForObject("SELECT reason FROM admin_audit_log", String::class.java))
        assertEquals(1, inviteCount(), "a hostile reason is data and must not change what is issued")
    }

    @Test
    fun `a validation 400 names the reason field in its violations`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "violations@example.com", "CONFIRMED")

        issue(seed.token, "{}")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.violations[0].field").value("reason"))
        convert(id, seed.token, body = """{"reason":"${"a".repeat(1001)}"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.violations[0].field").value("reason"))
    }

    @Test
    fun `an unknown extra field is ignored`() {
        val seed = support.authenticated()
        val id = seedWaitlistEntry(jdbcTemplate, "extra@example.com", "CONFIRMED")

        issue(seed.token, """{"reason":"with extras","actorAdminId":"${UUID.randomUUID()}","unexpected":true}""")
            .andExpect(status().isCreated)
        convert(id, seed.token, body = """{"reason":"with extras","adminId":"${UUID.randomUUID()}"}""")
            .andExpect(status().isCreated)

        assertEquals(2, auditCount())
        assertEquals(
            2,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE actor_admin_id = ?", Int::class.java, seed.admin.id)
        )
    }

    @Test
    fun `a disabled admin token is indistinguishable from a garbage token and both endpoints agree`() {
        val seed = support.authenticated()
        jdbcTemplate.update("UPDATE admins SET enabled = FALSE WHERE id = ?", seed.admin.id)
        val id = seedWaitlistEntry(jdbcTemplate, "disabled@example.com", "CONFIRMED")

        // No token is answered by the entry point and an invalid token by the JWT filter; both are generic 401s.
        // The disabled admin must not be distinguishable from any other invalid token (no account-state oracle).
        val garbage = "not-a-token"
        val disabledIssue = issue(seed.token, """{"reason":"x"}""").andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val garbageIssue = issue(garbage, """{"reason":"x"}""").andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val disabledConvert = convert(id, seed.token).andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val garbageConvert = convert(id, garbage).andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val anonymousIssue = issue(null, """{"reason":"x"}""").andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val anonymousConvert = convert(id, null).andExpect(status().isUnauthorized).andReturn().response.contentAsString

        assertEquals(garbageIssue, disabledIssue)
        assertEquals(garbageConvert, disabledConvert)
        assertEquals(disabledIssue, disabledConvert)
        assertEquals(anonymousIssue, anonymousConvert)
        assertFalse(disabledIssue.contains("disabled", ignoreCase = true))
        assertNothingChanged(id, "CONFIRMED")
    }
}
