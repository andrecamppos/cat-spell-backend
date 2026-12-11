package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Authentication-surface enforcement (SANC-02, SANC-06): login, refresh, register and confirm-email-change. Not
 * @Transactional on purpose: gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionAuthEnforcementIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUp() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    private fun body(result: MvcResult): JsonNode = objectMapper.readTree(result.response.contentAsString)

    private fun refreshTokenCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Int::class.java)!!

    private fun storedEndsAt(userId: UUID): Instant =
        jdbcTemplate.queryForObject(
            "SELECT ends_at FROM user_sanctions WHERE user_id = ? AND lifted_at IS NULL",
            Timestamp::class.java,
            userId
        )!!.toInstant()

    // ---- login (Task 1) ----

    @Test
    fun `a suspended user with the correct password gets 403 ACCOUNT_SUSPENDED with reason code and end date`() {
        val user = support.registerVerifiedUser("login-susp@example.com")
        actions.suspend(user.id, Duration.ofHours(2), SanctionReasonCode.SPAM)

        val result = support.login(user.email)
        assertEquals(403, result.response.status)
        assertTrue(result.response.contentType!!.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE))
        val json = body(result)
        assertEquals("Forbidden", json["title"].asText())
        assertEquals(403, json["status"].asInt())
        assertEquals("ACCOUNT_SUSPENDED", json["code"].asText())
        assertEquals("SPAM", json["reasonCode"].asText())
        assertEquals(storedEndsAt(user.id), Instant.parse(json["suspendedUntil"].asText()))
    }

    @Test
    fun `the 403 body never carries the free text reason`() {
        val user = support.registerVerifiedUser("login-secret@example.com")
        sanctionService.suspend(
            user.id, actions.adminId, clock.instant().plus(Duration.ofHours(1)), SanctionReasonCode.HARASSMENT,
            reasonText = "INTERNAL-NOTE-reporter-names-here"
        )

        val raw = support.login(user.email).response.contentAsString
        assertFalse(raw.contains("INTERNAL-NOTE"))
        assertFalse(raw.contains("reporter"))
        assertFalse(raw.contains("reasonText"))
    }

    @Test
    fun `a banned user gets ACCOUNT_BANNED with reason code and no suspendedUntil key`() {
        val user = support.registerVerifiedUser("login-ban@example.com")
        actions.ban(user.id, SanctionReasonCode.TERMS_VIOLATION)

        val result = support.login(user.email)
        assertEquals(403, result.response.status)
        val json = body(result)
        assertEquals("ACCOUNT_BANNED", json["code"].asText())
        assertEquals("TERMS_VIOLATION", json["reasonCode"].asText())
        assertFalse(json.has("suspendedUntil"))
    }

    @Test
    fun `a sanctioned user with a wrong password or an unknown email still gets a generic 401`() {
        val user = support.registerVerifiedUser("login-generic@example.com")
        actions.ban(user.id)

        val wrong = support.login(user.email, "not-the-password")
        assertEquals(401, wrong.response.status)
        assertFalse(wrong.response.contentAsString.contains("ACCOUNT_"))

        val unknown = support.login("nobody-here@example.com")
        assertEquals(401, unknown.response.status)
        assertFalse(unknown.response.contentAsString.contains("ACCOUNT_"))
    }

    @Test
    fun `a sanctioned but unverified user gets the sanction code not EMAIL_NOT_VERIFIED`() {
        support.register("login-unverified@example.com")
        val userId = support.userId("login-unverified@example.com")
        actions.suspend(userId)

        val result = support.login("login-unverified@example.com")
        assertEquals(403, result.response.status)
        assertEquals("ACCOUNT_SUSPENDED", body(result)["code"].asText())
    }

    @Test
    fun `login works again after the suspension expires and after a lift`() {
        val expiring = support.registerVerifiedUser("login-expire@example.com")
        actions.suspend(expiring.id)
        assertEquals(403, support.login(expiring.email).response.status)
        actions.expire(expiring.id)
        assertEquals(200, support.login(expiring.email).response.status)

        val lifted = support.registerVerifiedUser("login-lift@example.com")
        actions.ban(lifted.id)
        assertEquals(403, support.login(lifted.email).response.status)
        actions.lift(lifted.id)
        assertEquals(200, support.login(lifted.email).response.status)
    }

    @Test
    fun `a refused login creates no refresh token row`() {
        val user = support.registerVerifiedUser("login-nomint@example.com")
        actions.suspend(user.id)
        // The suspension revoked existing tokens but did not delete them; only the count must not grow.
        val before = refreshTokenCount()

        assertEquals(403, support.login(user.email).response.status)
        assertEquals(before, refreshTokenCount())
    }

    @Test
    fun `the 403 is application problem json`() {
        val user = support.registerVerifiedUser("login-media@example.com")
        actions.suspend(user.id)

        mockMvc.perform(
            post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("email" to user.email, "password" to "password123")))
        )
            .andExpect(status().isForbidden)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"))
    }
}
