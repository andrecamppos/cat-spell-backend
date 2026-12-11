package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.EmailChangeRequest
import com.catspell.api.auth.model.EmailChangeRequestRepository
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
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
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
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
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var emailChangeRequestRepository: EmailChangeRequestRepository
    @Autowired lateinit var userRepository: UserRepository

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

    private fun refresh(refreshToken: String): MvcResult = mockMvc.perform(
        post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(mapOf("refreshToken" to refreshToken)))
    ).andReturn()

    private fun registerAs(email: String, dateOfBirth: String = "2000-01-15"): MvcResult =
        support.register(email, dateOfBirth = dateOfBirth)

    private fun userCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users", Int::class.java)!!

    private fun sha256Hex(raw: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

    private fun confirmEmailChange(rawToken: String): MvcResult = mockMvc.perform(
        post("/api/auth/confirm-email-change").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(mapOf("token" to rawToken)))
    ).andReturn()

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

    // ---- refresh (D-09) ----

    @Test
    fun `refresh with a pre sanction token answers 403 ACCOUNT_SUSPENDED not reuse and a lift makes it 401`() {
        val user = support.registerVerifiedUser("refresh-susp@example.com")
        val control = support.registerVerifiedUser("refresh-control@example.com")
        actions.suspend(user.id)

        val refused = refresh(user.refreshToken)
        assertEquals(403, refused.response.status)
        val json = body(refused)
        assertEquals("ACCOUNT_SUSPENDED", json["code"].asText())
        assertFalse(json["detail"].asText().lowercase().contains("reuse"))
        assertFalse(refused.response.contentAsString.lowercase().contains("reuse"))

        assertEquals(200, refresh(control.refreshToken).response.status)

        actions.lift(user.id)
        assertEquals(401, refresh(user.refreshToken).response.status)
        assertEquals(200, support.login(user.email).response.status)
    }

    @Test
    fun `a sanctioned refresh revokes no other session of the user`() {
        val user = support.registerVerifiedUser("refresh-other@example.com")
        val secondSession = body(support.login(user.email))["refreshToken"].asText()
        actions.suspend(user.id)
        // The suspension already revoked every token; a refused refresh must not change that state any further.
        val revokedBefore = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM refresh_tokens WHERE revoked = true", Int::class.java
        )!!

        assertEquals(403, refresh(secondSession).response.status)
        assertEquals(
            revokedBefore,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE revoked = true", Int::class.java)!!
        )
    }

    @Test
    fun `refresh under a ban answers ACCOUNT_BANNED`() {
        val user = support.registerVerifiedUser("refresh-ban@example.com")
        actions.ban(user.id)

        val refused = refresh(user.refreshToken)
        assertEquals(403, refused.response.status)
        val json = body(refused)
        assertEquals("ACCOUNT_BANNED", json["code"].asText())
        assertFalse(json.has("suspendedUntil"))
    }

    // ---- register denylist (D-06) ----

    @Test
    fun `a banned address cannot register in any normalized spelling and repeated attempts are identical`() {
        val user = support.registerVerifiedUser("banned-person@example.com")
        actions.ban(user.id)
        val usersBefore = userCount()

        val spellings = listOf(
            "banned-person@example.com",
            "BANNED-PERSON@EXAMPLE.COM",
            "banned-person+tag@example.com",
            "BANNED-Person+Tag@Example.com"
        )
        for (spelling in spellings) {
            val result = registerAs(spelling)
            assertEquals(403, result.response.status, spelling)
            assertEquals("ACCOUNT_BANNED", body(result)["code"].asText(), spelling)
        }
        val first = registerAs("banned-person@example.com").response.contentAsString
        val second = registerAs("banned-person@example.com").response.contentAsString
        assertEquals(first, second)
        assertFalse(body(registerAs("banned-person@example.com")).has("suspendedUntil"))
        assertFalse(body(registerAs("banned-person@example.com")).has("reasonCode"))
        assertEquals(usersBefore, userCount())

        assertEquals(201, registerAs("unrelated-person@example.com").response.status)
    }

    @Test
    fun `the age gate runs before the denylist`() {
        val user = support.registerVerifiedUser("banned-minor@example.com")
        actions.ban(user.id)

        val result = registerAs("banned-minor@example.com", LocalDate.now().minusYears(10).toString())
        assertEquals(422, result.response.status)
        assertEquals("UNDER_MINIMUM_AGE", body(result)["code"].asText())
    }

    @Test
    fun `after a lift the address is no longer denied and register falls through to the duplicate check`() {
        val user = support.registerVerifiedUser("banned-lifted@example.com")
        actions.ban(user.id)
        assertEquals(403, registerAs("banned-lifted@example.com").response.status)

        actions.lift(user.id)
        assertFalse(bannedEmailService.isDenied("banned-lifted@example.com"))
        assertEquals(409, registerAs("banned-lifted@example.com").response.status)
    }

    @Test
    fun `the denylist survives deleting the user row`() {
        val user = support.registerVerifiedUser("banned-deleted@example.com")
        actions.ban(user.id)
        jdbcTemplate.execute("TRUNCATE TABLE users CASCADE")
        assertEquals(0, userCount())

        val result = registerAs("banned-deleted@example.com")
        assertEquals(403, result.response.status)
        assertEquals("ACCOUNT_BANNED", body(result)["code"].asText())
        assertEquals(0, userCount())
    }

    // ---- confirm-email-change (Pitfall 10) ----

    @Test
    fun `confirming an email change on a banned account denies the new address`() {
        val user = support.registerVerifiedUser("swap-banned@example.com")
        actions.ban(user.id)
        pendingEmailChange(user.id, "swap-banned-new@example.com", "raw-token-banned")

        assertEquals(200, confirmEmailChange("raw-token-banned").response.status)
        assertTrue(bannedEmailService.isDenied("swap-banned-new@example.com"))
        assertTrue(bannedEmailService.isDenied("swap-banned@example.com"))

        // Lifting the ban releases both rows.
        actions.lift(user.id)
        assertFalse(bannedEmailService.isDenied("swap-banned-new@example.com"))
        assertFalse(bannedEmailService.isDenied("swap-banned@example.com"))
    }

    @Test
    fun `confirming an email change on a suspended or unsanctioned account denies nothing`() {
        val suspended = support.registerVerifiedUser("swap-susp@example.com")
        actions.suspend(suspended.id)
        pendingEmailChange(suspended.id, "swap-susp-new@example.com", "raw-token-susp")
        assertEquals(200, confirmEmailChange("raw-token-susp").response.status)
        assertFalse(bannedEmailService.isDenied("swap-susp-new@example.com"))

        val plain = support.registerVerifiedUser("swap-plain@example.com")
        pendingEmailChange(plain.id, "swap-plain-new@example.com", "raw-token-plain")
        assertEquals(200, confirmEmailChange("raw-token-plain").response.status)
        assertFalse(bannedEmailService.isDenied("swap-plain-new@example.com"))
    }
}
