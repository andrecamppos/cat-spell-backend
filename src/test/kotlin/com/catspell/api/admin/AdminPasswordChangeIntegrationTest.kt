package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * D-07 / D-12 / D-13 / ADM-09 / ADM-10 / ADM-12: `POST /api/admin/auth/change-password`. The forced mode exchanges a
 * temporary password for the next challenge (never a session); the self-service mode revokes every session.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminPasswordChangeIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService
    @Autowired lateinit var passwordService: AdminPasswordService
    @Autowired lateinit var jwtService: AdminJwtService

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    private fun login(email: String = EMAIL, password: String = TEMP_PASSWORD): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("email" to email, "password" to password)))
        )

    private fun change(
        challenge: String?,
        current: String?,
        new: String?,
        bearer: String? = null
    ): ResultActions {
        val body = linkedMapOf<String, Any?>()
        if (challenge != null) body["challengeToken"] = challenge
        if (current != null) body["currentPassword"] = current
        if (new != null) body["newPassword"] = new
        val request = post("/api/admin/auth/change-password")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (bearer != null) request.header("Authorization", support.bearer(bearer))
        return mockMvc.perform(request)
    }

    private fun json(result: ResultActions): JsonNode =
        objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun count(table: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun adminRow(): Map<String, Any?> = jdbcTemplate.queryForMap("SELECT * FROM admins")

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

    /** Logs in with the temporary password and returns the PASSWORD_CHANGE challenge token. */
    private fun forcedChallenge(): String {
        val response = json(login().andExpect(status().isOk))
        assertEquals("PASSWORD_CHANGE_REQUIRED", response["status"].asText())
        return response["challengeToken"].asText()
    }

    // ---- Task 1: forced change ----

    @Test
    fun `forcing the change of a temporary password returns the enrollment challenge and no session`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()

        val response = json(
            change(challenge, TEMP_PASSWORD, NEW_PASSWORD)
                .andExpect(status().isOk)
                .andExpect(header().string("Cache-Control", "no-store"))
        )

        assertEquals("TOTP_ENROLLMENT_REQUIRED", response["status"].asText())
        assertTrue(response["challengeToken"].asText().isNotBlank())
        assertTrue(response["otpauthUri"].asText().startsWith("otpauth://totp/"))
        assertTrue(response["totpSecret"].asText().isNotBlank())
        assertNull(response["accessToken"])
        assertNull(response["refreshToken"])
        assertNotEquals(challenge, response["challengeToken"].asText())
    }

    @Test
    fun `after the forced change the flag is cleared, the new hash verifies and no session or refresh row exists`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        change(forcedChallenge(), TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk)

        val admin = adminRow()
        assertEquals(false, admin["must_change_password"])
        assertNotNull(admin["password_changed_at"])
        val hash = admin["password_hash"] as String
        assertTrue(passwordService.matches(NEW_PASSWORD, hash))
        assertFalse(passwordService.matches(TEMP_PASSWORD, hash))
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, count("admin_refresh_tokens"))
    }

    @Test
    fun `the forced change writes one success audit row without any secret`() {
        val seeded = support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        val response = change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk)
        val body = response.andReturn().response.contentAsString

        assertEquals(1, auditCount("ADMIN_PASSWORD_CHANGED"))
        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_PASSWORD_CHANGED'")
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(seeded.id.toString(), row["actor_admin_id"].toString())
        assertEquals(seeded.id.toString(), row["target_id"])
        assertEquals("ADMIN", row["target_type"])
        assertNull(row["reason"])
        assertEquals("mode=forced", row["details"])

        val audit = allAuditText()
        assertFalse(audit.contains(TEMP_PASSWORD) || audit.contains(NEW_PASSWORD))
        assertFalse(audit.contains(challenge))
        assertFalse(body.contains(TEMP_PASSWORD) || body.contains(NEW_PASSWORD))
    }

    @Test
    fun `an already enrolled admin gets a code challenge, not enrollment, after the forced change`() {
        support.createAdmin(
            password = TEMP_PASSWORD,
            mustChangePassword = true,
            totpSecret = totpService.generateSecret()
        )

        val response = json(change(forcedChallenge(), TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk))

        assertEquals("TOTP_REQUIRED", response["status"].asText())
        assertTrue(response["totpSecret"] == null || response["totpSecret"].isNull)
        assertTrue(response["otpauthUri"] == null || response["otpauthUri"].isNull)
        assertEquals(0, count("admin_sessions"))
    }

    // ---- Task 2: self-service change, revocation, policy edges, lockout counting ----

    private fun getAudit(token: String): ResultActions =
        mockMvc.perform(get("/api/admin/audit").header("Authorization", support.bearer(token)))

    private fun hashOf(email: String): String =
        jdbcTemplate.queryForObject("SELECT password_hash FROM admins WHERE email = ?", String::class.java, email)!!

    private fun failedAttempts(email: String): Int =
        jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins WHERE email = ?", Int::class.java, email)!!

    private fun lockedUntil(email: String): Timestamp? =
        jdbcTemplate.queryForObject("SELECT locked_until FROM admins WHERE email = ?", Timestamp::class.java, email)

    private fun wrongPasswordAttempt(token: String): ResultActions = change(null, "Not-The-Current-Pw-9", NEW_PASSWORD, token)

    @Test
    fun `a self-service change returns 204 and revokes every session so the old token stops working`() {
        val seed = support.authenticated()
        val second = support.createSession(seed.admin)
        getAudit(seed.token).andExpect(status().isOk)

        change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, seed.token)
            .andExpect(status().isNoContent)
            .andExpect(content().string(""))

        val sessions = jdbcTemplate.queryForList("SELECT id, revoked_at, revoked_reason FROM admin_sessions")
        assertEquals(2, sessions.size)
        sessions.forEach {
            assertNotNull(it["revoked_at"])
            assertEquals("PASSWORD_CHANGED", it["revoked_reason"])
        }
        assertEquals(setOf(seed.session.id, second.id), sessions.map { it["id"] as java.util.UUID }.toSet())
        getAudit(seed.token).andExpect(status().isUnauthorized)
        getAudit(support.accessToken(seed.admin, second)).andExpect(status().isUnauthorized)

        assertEquals(1, auditCount("ADMIN_PASSWORD_CHANGED"))
        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_PASSWORD_CHANGED'")
        assertEquals("SUCCESS", row["outcome"])
        assertEquals("mode=self_service", row["details"])
        assertNull(row["reason"])
        assertFalse(allAuditText().contains(NEW_PASSWORD))
    }

    @Test
    fun `a real login session and its refresh token row are revoked by a self-service change`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = json(login(password = AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))["challengeToken"].asText()
        val session = json(
            mockMvc.perform(
                post("/api/admin/auth/totp").contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("challengeToken" to challenge, "code" to totpService.code(secret, totpService.currentStep()))))
            ).andExpect(status().isOk)
        )
        val access = session["accessToken"].asText()
        assertEquals(1, count("admin_refresh_tokens"))

        change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, access).andExpect(status().isNoContent)

        val revoked = jdbcTemplate.queryForMap("SELECT revoked_at, revoked_reason FROM admin_sessions")
        assertNotNull(revoked["revoked_at"])
        assertEquals("PASSWORD_CHANGED", revoked["revoked_reason"])
        getAudit(access).andExpect(status().isUnauthorized)
    }

    @Test
    fun `after a self-service change the new password logs in and the old one is rejected`() {
        val seed = support.authenticated()
        change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, seed.token).andExpect(status().isNoContent)

        val ok = json(login(password = NEW_PASSWORD).andExpect(status().isOk))
        assertEquals("TOTP_REQUIRED", ok["status"].asText())
        login(password = AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isUnauthorized)
    }

    @Test
    fun `new password length boundaries are exact in characters and bytes`() {
        val rejected = support.authenticated("reject@example.com")
        val before = hashOf("reject@example.com")
        val cases = listOf(
            "Abcdefghij1", // 11 characters
            "A" + "b".repeat(70) + "11", // 73 bytes
            "€".repeat(37), // 37 three-byte characters = 111 bytes
            AdminTestSupport.DEFAULT_PASSWORD // equal to the current password
        )
        cases.forEach { change(null, AdminTestSupport.DEFAULT_PASSWORD, it, rejected.token).andExpect(status().isBadRequest) }

        assertEquals(before, hashOf("reject@example.com"))
        assertEquals(0, failedAttempts("reject@example.com"))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_sessions WHERE revoked_at IS NOT NULL", Int::class.java))
        assertEquals(0, count("admin_audit_log"))
        getAudit(rejected.token).andExpect(status().isOk)

        listOf(
            "twelve@example.com" to "Abcdefghijk1", // 12 characters
            "bytes72@example.com" to ("A" + "b".repeat(70) + "1") // 72 bytes
        ).forEach { (email, pw) ->
            val seed = support.authenticated(email)
            change(null, AdminTestSupport.DEFAULT_PASSWORD, pw, seed.token).andExpect(status().isNoContent)
            assertTrue(passwordService.matches(pw, hashOf(email)), "$email should accept its new password")
        }
    }

    @Test
    fun `five wrong current passwords lock the account and the correct one is then refused identically`() {
        val seed = support.authenticated()
        val bodies = (1..5).map {
            wrongPasswordAttempt(seed.token).andExpect(status().isUnauthorized).andReturn().response.contentAsString
        }
        assertEquals(1, bodies.toSet().size)

        val locked = change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, seed.token)
            .andExpect(status().isUnauthorized).andReturn().response.contentAsString
        assertEquals(bodies.first(), locked)

        assertNotNull(lockedUntil(EMAIL))
        assertTrue(passwordService.matches(AdminTestSupport.DEFAULT_PASSWORD, hashOf(EMAIL)))
        assertEquals(
            5,
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'ADMIN_PASSWORD_CHANGED' AND outcome = 'FAILURE' AND details = 'bad_current_password'",
                Int::class.java
            )
        )
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE outcome = 'SUCCESS'", Int::class.java))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_sessions WHERE revoked_at IS NOT NULL", Int::class.java))
    }

    @Test
    fun `wrong current passwords count together with login failures`() {
        val seed = support.authenticated()
        repeat(3) { login(password = "Wrong-Login-Password-1").andExpect(status().isUnauthorized) }
        repeat(2) { wrongPasswordAttempt(seed.token).andExpect(status().isUnauthorized) }

        assertEquals(5, failedAttempts(EMAIL))
        assertNotNull(lockedUntil(EMAIL))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
        login(password = AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isUnauthorized)
    }

    @Test
    fun `a disabled admin with a still valid token and a locked admin with a live session are both refused`() {
        val disabled = support.authenticated("disabled@example.com")
        jdbcTemplate.update("UPDATE admins SET enabled = false WHERE email = ?", "disabled@example.com")
        change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, disabled.token).andExpect(status().isUnauthorized)
        assertTrue(passwordService.matches(AdminTestSupport.DEFAULT_PASSWORD, hashOf("disabled@example.com")))
        assertEquals(0, auditCount("ADMIN_PASSWORD_CHANGED"))

        val locked = support.authenticated("locked@example.com")
        jdbcTemplate.update(
            "UPDATE admins SET locked_until = ? WHERE email = ?",
            Timestamp.from(support.clock.instant().plus(Duration.ofMinutes(10))),
            "locked@example.com"
        )
        change(null, AdminTestSupport.DEFAULT_PASSWORD, NEW_PASSWORD, locked.token).andExpect(status().isUnauthorized)

        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_PASSWORD_CHANGED'")
        assertEquals("FAILURE", row["outcome"])
        assertTrue((row["details"] as String).startsWith("locked_until="))
        assertEquals(locked.admin.id.toString(), row["actor_admin_id"].toString())
        assertTrue(passwordService.matches(AdminTestSupport.DEFAULT_PASSWORD, hashOf("locked@example.com")))
        assertEquals(0, failedAttempts("locked@example.com"))
    }

    // ---- Task 3: challenge misuse, concurrency, failure evidence ----

    private fun failureDetails(): List<String?> =
        jdbcTemplate.queryForList(
            "SELECT details FROM admin_audit_log WHERE action = 'ADMIN_PASSWORD_CHANGED' AND outcome = 'FAILURE' ORDER BY id",
            String::class.java
        )

    @Test
    fun `challenges of the wrong kind are refused with the identical generic body`() {
        val admin = support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val id = requireNotNull(admin.id)
        val seed = support.authenticated("other@example.com")
        val tokens = listOf(
            jwtService.issueChallenge(id, AdminChallengePurpose.TOTP),
            jwtService.issueChallenge(id, AdminChallengePurpose.TOTP_ENROLL),
            seed.token,
            "definitely-not-a-token",
            jwtService.issueChallenge(java.util.UUID.randomUUID(), AdminChallengePurpose.PASSWORD_CHANGE)
        )
        val bodies = tokens.map {
            change(it, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isUnauthorized).andReturn().response.contentAsString
        }.toMutableList()
        bodies += change("", TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isUnauthorized).andReturn().response.contentAsString

        assertEquals(1, bodies.toSet().size)
        assertEquals(0, count("admin_audit_log"))
        assertTrue(passwordService.matches(TEMP_PASSWORD, hashOf(EMAIL)))
        assertEquals(0, failedAttempts(EMAIL))
    }

    @Test
    fun `a valid challenge for a disabled admin is refused and audited as account_disabled`() {
        val admin = support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        jdbcTemplate.update("UPDATE admins SET enabled = false")

        change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isUnauthorized)

        assertEquals(listOf<String?>("account_disabled"), failureDetails())
        assertEquals(admin.id.toString(), jdbcTemplate.queryForObject("SELECT actor_admin_id::text FROM admin_audit_log", String::class.java))
        assertTrue(passwordService.matches(TEMP_PASSWORD, hashOf(EMAIL)))
        assertEquals(0, failedAttempts(EMAIL))
    }

    @Test
    fun `a challenge aged 299 seconds is accepted`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        support.clock.advance(Duration.ofSeconds(299))

        change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk)
    }

    @Test
    fun `a challenge aged exactly 300 seconds is refused`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        support.clock.advance(Duration.ofSeconds(300))

        change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isUnauthorized)

        assertTrue(passwordService.matches(TEMP_PASSWORD, hashOf(EMAIL)))
        assertEquals(0, count("admin_audit_log"))
    }

    @Test
    fun `a challenge used twice succeeds once and is then refused as state_changed`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()

        change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk)
        change(challenge, NEW_PASSWORD, "Another-Passw0rd-2").andExpect(status().isUnauthorized)

        assertEquals(listOf<String?>("state_changed"), failureDetails())
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE outcome = 'SUCCESS'", Int::class.java))
        assertTrue(passwordService.matches(NEW_PASSWORD, hashOf(EMAIL)))
        assertEquals(0, failedAttempts(EMAIL))
    }

    private fun <T> inParallel(vararg calls: () -> T): List<T> {
        val pool = Executors.newFixedThreadPool(calls.size)
        try {
            val ready = CountDownLatch(calls.size)
            val go = CountDownLatch(1)
            val futures = calls.map { call ->
                pool.submit<T> {
                    ready.countDown()
                    go.await()
                    call()
                }
            }
            ready.await()
            go.countDown()
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `two parallel forced submissions with one challenge produce exactly one success`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        val passwords = listOf("Winner-Candidate-One-1", "Winner-Candidate-Two-2")

        val statuses = inParallel(
            { change(challenge, TEMP_PASSWORD, passwords[0]).andReturn().response.status },
            { change(challenge, TEMP_PASSWORD, passwords[1]).andReturn().response.status }
        )

        assertEquals(listOf(200, 401), statuses.sorted())
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE outcome = 'SUCCESS'", Int::class.java))
        val winner = passwords[statuses.indexOf(200)]
        assertTrue(passwordService.matches(winner, hashOf(EMAIL)))
        assertEquals(0, failedAttempts(EMAIL))
        assertEquals(0, count("admin_sessions"))
    }

    @Test
    fun `two parallel self-service changes with one current password produce one 204 and one counted failure`() {
        val seed = support.authenticated()
        val passwords = listOf("Winner-Candidate-One-1", "Winner-Candidate-Two-2")

        val statuses = inParallel(
            { change(null, AdminTestSupport.DEFAULT_PASSWORD, passwords[0], seed.token).andReturn().response.status },
            { change(null, AdminTestSupport.DEFAULT_PASSWORD, passwords[1], seed.token).andReturn().response.status }
        )

        assertEquals(listOf(204, 401), statuses.sorted())
        assertEquals(1, failedAttempts(EMAIL))
        assertTrue(passwordService.matches(passwords[statuses.indexOf(204)], hashOf(EMAIL)))
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE outcome = 'SUCCESS'", Int::class.java))
    }

    @Test
    fun `anonymous and malformed requests are 401 or 400, never 500, and leave no evidence`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)

        change(null, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isUnauthorized)
        val challenge = forcedChallenge()
        change(challenge, " ", NEW_PASSWORD).andExpect(status().isBadRequest)
        change(challenge, TEMP_PASSWORD, null).andExpect(status().isBadRequest)
        change(challenge, null, NEW_PASSWORD).andExpect(status().isBadRequest)
        change(challenge, TEMP_PASSWORD, "a".repeat(1025)).andExpect(status().isBadRequest)
        change(challenge, "a".repeat(1025), NEW_PASSWORD).andExpect(status().isBadRequest)
        mockMvc.perform(
            post("/api/admin/auth/change-password").contentType(MediaType.APPLICATION_JSON).content("{not json")
        ).andExpect(status().isBadRequest)

        assertEquals(0, count("admin_audit_log"))
        assertEquals(0, failedAttempts(EMAIL))
        assertTrue(passwordService.matches(TEMP_PASSWORD, hashOf(EMAIL)))
    }

    @Test
    fun `no response body and no audit column contains a submitted password or the challenge`() {
        support.createAdmin(password = TEMP_PASSWORD, mustChangePassword = true)
        val challenge = forcedChallenge()
        val wrong = "Wrong-Current-Passw0rd"
        val bodies = mutableListOf<String>()
        bodies += change(challenge, wrong, NEW_PASSWORD).andExpect(status().isUnauthorized).andReturn().response.contentAsString
        bodies += change(challenge, TEMP_PASSWORD, "short").andExpect(status().isBadRequest).andReturn().response.contentAsString
        bodies += change(challenge, TEMP_PASSWORD, TEMP_PASSWORD).andExpect(status().isBadRequest).andReturn().response.contentAsString
        bodies += change(challenge, TEMP_PASSWORD, NEW_PASSWORD).andExpect(status().isOk).andReturn().response.contentAsString
        bodies += change(challenge, NEW_PASSWORD, "Yet-Another-Passw0rd").andExpect(status().isUnauthorized).andReturn().response.contentAsString

        val audit = allAuditText()
        assertTrue(audit.isNotBlank())
        listOf(TEMP_PASSWORD, NEW_PASSWORD, wrong, "Yet-Another-Passw0rd", challenge).forEach { secret ->
            assertFalse(audit.contains(secret), "audit must not contain a submitted secret")
            bodies.forEach { assertFalse(it.contains(secret), "a response must not echo a submitted secret") }
        }
    }

    companion object {
        const val EMAIL = "ops@example.com"
        const val TEMP_PASSWORD = "Temporary-Password-1"
        const val NEW_PASSWORD = "Brand-New-Passw0rd!"
    }
}
