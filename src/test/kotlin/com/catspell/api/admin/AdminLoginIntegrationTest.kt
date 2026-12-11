package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.TotpSecretCipher
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ADM-08 / ADM-10 / ADM-12 / D-13: the password step of the two-step admin login. A correct password yields only a
 * state-derived challenge, every failure is indistinguishable to the caller yet audited, and malformed input is
 * rejected without side effects.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminLoginIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var jwtService: AdminJwtService
    @Autowired lateinit var totpService: TotpService
    @Autowired lateinit var cipher: TotpSecretCipher

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    private fun login(email: String, password: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("email" to email, "password" to password)))
        )

    private fun body(result: ResultActions): JsonNode =
        objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun count(table: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    // ---- Task 1: challenge states ----

    @Test
    fun `correct password with a confirmed totp returns a TOTP challenge and never a session`() {
        val admin = support.createAdmin(totpSecret = totpService.generateSecret())

        val result = login("ops@example.com", AdminTestSupport.DEFAULT_PASSWORD)
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "no-store"))
        val json = body(result)

        assertEquals("TOTP_REQUIRED", json["status"].asText())
        val claims = jwtService.parseChallenge(json["challengeToken"].asText(), setOf(AdminChallengePurpose.TOTP))
        assertEquals(admin.id, claims.adminId)
        assertEquals(AdminChallengePurpose.TOTP, claims.purpose)
        assertTrue(json["otpauthUri"] == null || json["otpauthUri"].isNull)
        assertTrue(json["totpSecret"] == null || json["totpSecret"].isNull)
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, count("admin_refresh_tokens"))
        assertEquals(0, count("admin_audit_log"))
    }

    @Test
    fun `an admin who must change the password gets a PASSWORD_CHANGE challenge`() {
        val admin = support.createAdmin(mustChangePassword = true)

        val json = body(login("ops@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))

        assertEquals("PASSWORD_CHANGE_REQUIRED", json["status"].asText())
        val claims = jwtService.parseChallenge(
            json["challengeToken"].asText(), setOf(AdminChallengePurpose.PASSWORD_CHANGE)
        )
        assertEquals(admin.id, claims.adminId)
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, count("admin_refresh_tokens"))
    }

    @Test
    fun `an admin without a confirmed totp gets an enrollment challenge with a fresh encrypted secret each time`() {
        val admin = support.createAdmin()

        val first = body(login("ops@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))

        assertEquals("TOTP_ENROLLMENT_REQUIRED", first["status"].asText())
        val claims = jwtService.parseChallenge(first["challengeToken"].asText(), setOf(AdminChallengePurpose.TOTP_ENROLL))
        assertEquals(admin.id, claims.adminId)
        assertTrue(first["otpauthUri"].asText().startsWith("otpauth://totp/CatSpell%20Admin:"))
        val secret = first["totpSecret"].asText()
        assertEquals(32, secret.length)

        val stored = jdbcTemplate.queryForMap("SELECT totp_secret_enc, totp_confirmed_at FROM admins")
        assertNull(stored["totp_confirmed_at"])
        val storedEnc = stored["totp_secret_enc"] as String
        assertNotEquals(secret, storedEnc)
        assertEquals(secret, totpService.base32Secret(cipher.decrypt(storedEnc)))

        val second = body(login("ops@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))
        assertNotEquals(secret, second["totpSecret"].asText())
        val storedSecond = jdbcTemplate.queryForObject("SELECT totp_secret_enc FROM admins", String::class.java)!!
        assertEquals(second["totpSecret"].asText(), totpService.base32Secret(cipher.decrypt(storedSecond)))
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, count("admin_refresh_tokens"))
    }

    @Test
    fun `the email is trimmed and lowercased before the lookup`() {
        support.createAdmin(totpSecret = totpService.generateSecret())

        val json = body(login("  Ops@Example.COM ", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))

        assertEquals("TOTP_REQUIRED", json["status"].asText())
        assertNotNull(json["challengeToken"])
    }

    // ---- Plan 19-10: second step helpers ----

    private val userAgent = "AdminLoginTest/1.0"

    private fun challengeFor(email: String = "ops@example.com"): String =
        body(login(email, AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))["challengeToken"].asText()

    private fun postTotp(challenge: String, code: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/totp")
                .contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", userAgent)
                .content(objectMapper.writeValueAsString(mapOf("challengeToken" to challenge, "code" to code)))
        )

    private fun sha256Hex(raw: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

    private fun instantOf(sql: String, vararg args: Any): Instant =
        jdbcTemplate.queryForObject(sql, Timestamp::class.java, *args)!!.toInstant()

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun latestAudit(action: String): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id DESC LIMIT 1", action)

    /** Every row of every admin table rendered as text, for raw-token absence checks. */
    private fun allAdminTablesText(): String =
        listOf("admins", "admin_sessions", "admin_refresh_tokens", "admin_audit_log").joinToString("\n") { table ->
            jdbcTemplate.queryForList("SELECT t::text FROM $table t", String::class.java).joinToString("\n")
        }

    // ---- Task 1: password, then code, then session ----

    @Test
    fun `password then a current code returns a session body with no-store`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        val result = postTotp(challenge, support.totpCode(secret))
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "no-store"))
        val json = body(result)

        assertEquals("Bearer", json["tokenType"].asText())
        assertTrue(json["accessToken"].asText().isNotBlank())
        assertTrue(json["refreshToken"].asText().isNotBlank())
        assertTrue(json["accessTokenExpiresAt"].asText().isNotBlank())
        assertTrue(json["sessionExpiresAt"].asText().isNotBlank())
        assertEquals(1, count("admin_sessions"))
    }

    @Test
    fun `the session expires 8 hours after login and the access token 900 seconds after`() {
        val secret = totpService.generateSecret()
        val admin = support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        val json = body(postTotp(challenge, support.totpCode(secret)).andExpect(status().isOk))

        val claims = jwtService.parseAccess(json["accessToken"].asText())
        assertEquals(admin.id, claims.adminId)
        val session = jdbcTemplate.queryForMap("SELECT * FROM admin_sessions")
        assertEquals(session["id"], claims.sessionId)
        assertEquals(admin.id, session["admin_id"])
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(8)), (session["expires_at"] as java.sql.Timestamp).toInstant())
        assertEquals(ADMIN_TEST_ANCHOR, (session["created_at"] as java.sql.Timestamp).toInstant())
        assertEquals(userAgent, session["user_agent"])
        assertEquals("127.0.0.1", session["ip"])
        assertEquals(ADMIN_TEST_ANCHOR.plusSeconds(900), claims.expiresAt)
        assertEquals(ADMIN_TEST_ANCHOR.plusSeconds(900), Instant.parse(json["accessTokenExpiresAt"].asText()))
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(8)), Instant.parse(json["sessionExpiresAt"].asText()))
    }

    @Test
    fun `the refresh token is stored only as its sha256 hex and the raw value is in no admin table`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        val json = body(postTotp(challenge, support.totpCode(secret)).andExpect(status().isOk))
        val raw = json["refreshToken"].asText()
        val access = json["accessToken"].asText()

        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_refresh_tokens")
        assertEquals(sha256Hex(raw), row["token_hash"])
        assertEquals(1, count("admin_refresh_tokens"))
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(8)), (row["expires_at"] as java.sql.Timestamp).toInstant())
        assertNull(row["used_at"])
        assertEquals(43, raw.length)

        val everything = allAdminTablesText()
        assertTrue(!everything.contains(raw), "the raw refresh token must not be stored anywhere")
        assertTrue(!everything.contains(access), "the access token must not be stored anywhere")
        assertTrue(!everything.contains(challenge), "the challenge token must not be stored anywhere")
    }

    @Test
    fun `the access token authenticates and the success is audited with counters reset`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        repeat(2) { login("ops@example.com", "Wrong-Password-123").andExpect(status().isUnauthorized) }
        assertEquals(2, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
        val challenge = challengeFor()

        val json = body(postTotp(challenge, support.totpCode(secret)).andExpect(status().isOk))

        mockMvc.perform(get("/api/admin/does-not-exist").header("Authorization", support.bearer(json["accessToken"].asText())))
            .andExpect(status().isNotFound)
        assertEquals(1, auditCount("ADMIN_LOGIN_SUCCESS"))
        val row = latestAudit("ADMIN_LOGIN_SUCCESS")
        assertEquals("SESSION", row["target_type"])
        assertEquals(jdbcTemplate.queryForObject("SELECT id FROM admin_sessions", UUID::class.java).toString(), row["target_id"])
        assertEquals("SUCCESS", row["outcome"])
        val admin = jdbcTemplate.queryForMap("SELECT * FROM admins")
        assertEquals(0, admin["failed_attempts"])
        assertNull(admin["failure_window_started_at"])
        assertNull(admin["locked_until"])
    }

    // ---- Task 2: replay, window, lockout interplay and parallel codes ----

    /** A well-formed code that matches none of the three accepted steps for the current clock. */
    private fun wrongCode(secret: ByteArray): String {
        val valid = (-1..1).map { support.totpCode(secret, it) }.toSet()
        return (3..40).map { support.totpCode(secret, it) }.first { it !in valid }
    }

    private fun adminRow(): Map<String, Any?> = jdbcTemplate.queryForMap("SELECT * FROM admins")

    @Test
    fun `a wrong code is a 401 that counts one failure and creates no session`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        postTotp(challenge, wrongCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(1, adminRow()["failed_attempts"])
        assertEquals(1, auditCount("ADMIN_TOTP_FAILED"))
        assertEquals("bad_code", latestAudit("ADMIN_TOTP_FAILED")["details"])
        assertEquals("FAILURE", latestAudit("ADMIN_TOTP_FAILED")["outcome"])
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, count("admin_refresh_tokens"))
        assertEquals(0, auditCount("ADMIN_LOGIN_SUCCESS"))
    }

    @Test
    fun `a used code cannot be replayed, an earlier step is refused and a later step is accepted`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)

        postTotp(challengeFor(), support.totpCode(secret)).andExpect(status().isOk)
        assertEquals(1, count("admin_sessions"))

        postTotp(challengeFor(), support.totpCode(secret)).andExpect(status().isUnauthorized)
        assertEquals("replay", latestAudit("ADMIN_TOTP_FAILED")["details"])
        assertEquals(1, count("admin_sessions"))

        postTotp(challengeFor(), support.totpCode(secret, -1)).andExpect(status().isUnauthorized)
        assertEquals(2, auditCount("ADMIN_TOTP_FAILED"))
        assertEquals(1, count("admin_sessions"))
        assertEquals(2, adminRow()["failed_attempts"])

        postTotp(challengeFor(), support.totpCode(secret, 1)).andExpect(status().isOk)
        assertEquals(2, count("admin_sessions"))
        assertEquals(2, count("admin_refresh_tokens"))
        assertEquals(0, adminRow()["failed_attempts"])
    }

    @Test
    fun `the accepted window is exactly one step either side`() {
        val accepted = listOf(-1, 0, 1)
        val rejected = listOf(-2, 2)
        val cases = accepted.map { it to true } + rejected.map { it to false }
        for ((offset, ok) in cases) {
            val email = "window${offset + 5}@example.com"
            val secret = totpService.generateSecret()
            support.createAdmin(email = email, totpSecret = secret)
            val challenge = challengeFor(email)
            val response = postTotp(challenge, support.totpCode(secret, offset))
            response.andExpect(status().`is`(if (ok) 200 else 401))
        }
        assertEquals(3, count("admin_sessions"))
        assertEquals(2, auditCount("ADMIN_TOTP_FAILED"))
    }

    @Test
    fun `password and code failures share one lockout counter and a locked account cannot finish the second step`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        repeat(3) { login("ops@example.com", "Wrong-Password-123").andExpect(status().isUnauthorized) }
        postTotp(challenge, wrongCode(secret)).andExpect(status().isUnauthorized)
        assertEquals(4, adminRow()["failed_attempts"])
        assertNull(adminRow()["locked_until"])
        postTotp(challenge, wrongCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(5, adminRow()["failed_attempts"])
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofMinutes(30)), instantOf("SELECT locked_until FROM admins"))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))

        postTotp(challenge, support.totpCode(secret)).andExpect(status().isUnauthorized)
        assertEquals(0, count("admin_sessions"))
        assertTrue((latestAudit("ADMIN_TOTP_FAILED")["details"] as String).startsWith("locked_until="))
        assertEquals(5, adminRow()["failed_attempts"])

        support.clock.advance(Duration.ofMinutes(30))
        val fresh = challengeFor()
        postTotp(fresh, support.totpCode(secret)).andExpect(status().isOk)
        assertEquals(1, count("admin_sessions"))
        assertEquals(0, adminRow()["failed_attempts"])
        assertNull(adminRow()["locked_until"])
        assertNull(adminRow()["failure_window_started_at"])
    }

    @Test
    fun `two parallel requests with the same code and challenge yield one session and one failure`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()
        val code = support.totpCode(secret)

        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val futures = (1..2).map {
                pool.submit<Int> {
                    ready.countDown()
                    start.await()
                    postTotp(challenge, code).andReturn().response.status
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val statuses = futures.map { it.get(60, TimeUnit.SECONDS) }.sorted()
            assertEquals(listOf(200, 401), statuses)
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, count("admin_sessions"))
        assertEquals(1, count("admin_refresh_tokens"))
        assertEquals(1, auditCount("ADMIN_LOGIN_SUCCESS"))
        assertEquals(1, auditCount("ADMIN_TOTP_FAILED"))
        assertEquals("replay", latestAudit("ADMIN_TOTP_FAILED")["details"])
        assertEquals(1, adminRow()["failed_attempts"])
    }

    @Test
    fun `a completed second step resets earlier failures and clears the window start`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()
        postTotp(challenge, wrongCode(secret)).andExpect(status().isUnauthorized)
        postTotp(challenge, wrongCode(secret)).andExpect(status().isUnauthorized)
        assertEquals(2, adminRow()["failed_attempts"])
        assertNotNull(adminRow()["failure_window_started_at"])

        postTotp(challenge, support.totpCode(secret)).andExpect(status().isOk)

        assertEquals(0, adminRow()["failed_attempts"])
        assertNull(adminRow()["failure_window_started_at"])
        assertNull(adminRow()["locked_until"])
    }

    // ---- Task 3: challenge misuse and request validation ----

    @Test
    fun `a challenge 299 seconds old is accepted and one exactly 300 seconds old is refused with no audit row`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)

        val accepted = challengeFor()
        support.clock.advance(Duration.ofSeconds(299))
        postTotp(accepted, support.totpCode(secret)).andExpect(status().isOk)

        support.resetClock()
        jdbcTemplate.update("UPDATE admins SET totp_last_used_step = NULL")
        val expired = challengeFor()
        support.clock.advance(Duration.ofSeconds(300))
        postTotp(expired, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(1, count("admin_sessions"))
        assertEquals(0, auditCount("ADMIN_TOTP_FAILED"))
    }

    @Test
    fun `a password change challenge cannot be used for the second step`() {
        val secret = totpService.generateSecret()
        val admin = support.createAdmin(totpSecret = secret)
        val forged = jwtService.issueChallenge(requireNotNull(admin.id), AdminChallengePurpose.PASSWORD_CHANGE)

        postTotp(forged, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_sessions"))
        assertEquals(0, auditCount("ADMIN_TOTP_FAILED"))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
    }

    @Test
    fun `a challenge for an admin disabled after issue is refused without touching the counters`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()
        jdbcTemplate.update("UPDATE admins SET enabled = false")

        postTotp(challenge, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_sessions"))
        assertEquals("account_disabled", latestAudit("ADMIN_TOTP_FAILED")["details"])
        assertEquals(0, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
    }

    @Test
    fun `a challenge issued before the totp was reset is refused as a state change`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()
        jdbcTemplate.update("UPDATE admins SET totp_secret_enc = NULL, totp_confirmed_at = NULL, totp_last_used_step = NULL")

        postTotp(challenge, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_sessions"))
        assertEquals("state_changed", latestAudit("ADMIN_TOTP_FAILED")["details"])
        assertEquals(0, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
    }

    @Test
    fun `an enrollment challenge is refused once the totp is confirmed`() {
        val secret = totpService.generateSecret()
        val admin = support.createAdmin(totpSecret = secret)
        val forged = jwtService.issueChallenge(requireNotNull(admin.id), AdminChallengePurpose.TOTP_ENROLL)

        postTotp(forged, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_sessions"))
        assertEquals("state_changed", latestAudit("ADMIN_TOTP_FAILED")["details"])
    }

    @Test
    fun `a challenge for an admin who must change the password is refused`() {
        val secret = totpService.generateSecret()
        val admin = support.createAdmin(mustChangePassword = true, totpSecret = secret)
        val forged = jwtService.issueChallenge(requireNotNull(admin.id), AdminChallengePurpose.TOTP)

        postTotp(forged, support.totpCode(secret)).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_sessions"))
        assertEquals("password_change_pending", latestAudit("ADMIN_TOTP_FAILED")["details"])
    }

    @Test
    fun `a random string and an access token used as the challenge are refused with no audit row`() {
        val seed = support.authenticated()
        val code = support.totpCode(seed.totpSecret)

        postTotp("not-a-token", code).andExpect(status().isUnauthorized)
        postTotp(seed.token, code).andExpect(status().isUnauthorized)

        assertEquals(0, count("admin_audit_log"))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
    }

    @Test
    fun `malformed codes and a missing challenge are a side effect free 400`() {
        val secret = totpService.generateSecret()
        support.createAdmin(totpSecret = secret)
        val challenge = challengeFor()

        listOf("12345", "1234567", " 123456", "12345a", "١٢٣٤٥٦", "")
            .forEach { postTotp(challenge, it).andExpect(status().isBadRequest) }
        mockMvc.perform(
            post("/api/admin/auth/totp").contentType(MediaType.APPLICATION_JSON).content("""{"code":"123456"}""")
        ).andExpect(status().isBadRequest)
        mockMvc.perform(
            post("/api/admin/auth/totp").contentType(MediaType.APPLICATION_JSON)
                .content("""{"challengeToken":"${challenge}"}""")
        ).andExpect(status().isBadRequest)

        assertEquals(0, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
        assertEquals(0, count("admin_audit_log"))
        assertEquals(0, count("admin_sessions"))
    }

    // ---- Task 3: enumeration safety, failure evidence and input edges ----

    private fun rawLogin(content: String): ResultActions =
        mockMvc.perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON).content(content))

    private fun failedRowCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = 'ADMIN_LOGIN_FAILED'", Int::class.java)!!

    private fun latestFailedRow(): Map<String, Any?> =
        jdbcTemplate.queryForMap(
            "SELECT * FROM admin_audit_log WHERE action = 'ADMIN_LOGIN_FAILED' ORDER BY id DESC LIMIT 1"
        )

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

    @Test
    fun `five different failure causes give byte identical responses and one audit row each`() {
        val known = support.createAdmin(email = "known@example.com", totpSecret = totpService.generateSecret())
        support.createAdmin(email = "disabled@example.com", enabled = false, totpSecret = totpService.generateSecret())
        val locked = support.createAdmin(email = "locked@example.com", totpSecret = totpService.generateSecret())
        repeat(5) { login("locked@example.com", "Wrong-Password-123").andExpect(status().isUnauthorized) }
        assertEquals(5, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins WHERE email = 'locked@example.com'", Int::class.java))

        data class Case(val email: String, val password: String, val actor: Any?, val details: (String?) -> Boolean)

        val cases = listOf(
            Case("ghost@example.com", "Wrong-Password-123", null) { it == "unknown_account" },
            Case("known@example.com", "Wrong-Password-123", known.id) { it == "bad_password" },
            Case("known@example.com", "x".repeat(100), known.id) { it == "bad_password" },
            Case("disabled@example.com", AdminTestSupport.DEFAULT_PASSWORD, jdbcActor("disabled@example.com")) { it == "account_disabled" },
            Case("locked@example.com", AdminTestSupport.DEFAULT_PASSWORD, locked.id) { it?.startsWith("locked_until=") == true }
        )

        val bodies = cases.map { case ->
            val before = failedRowCount()
            val response = login(case.email, case.password).andReturn().response

            assertEquals(401, response.status, "status for ${case.email}")
            assertEquals(before + 1, failedRowCount(), "exactly one failure row for ${case.email}")
            val row = latestFailedRow()
            assertEquals("FAILURE", row["outcome"])
            assertEquals(case.email, row["attempted_email"])
            assertEquals(case.actor, row["actor_admin_id"])
            assertTrue(case.details(row["details"] as String?), "details were ${row["details"]} for ${case.email}")
            response.contentAsString
        }

        assertEquals(1, bodies.toSet().size, "all five failure bodies must be byte identical: $bodies")
        assertTrue(bodies.first().contains("Not authorized"))
    }

    private fun jdbcActor(email: String): Any? =
        jdbcTemplate.queryForObject("SELECT id FROM admins WHERE email = ?", java.util.UUID::class.java, email)

    @Test
    fun `the counter increment and the audit row are committed although the answer is 401`() {
        support.createAdmin(totpSecret = totpService.generateSecret())

        login("ops@example.com", "Wrong-Password-123").andExpect(status().isUnauthorized)

        assertEquals(1, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
        assertEquals(1, failedRowCount())
    }

    @Test
    fun `a 73 byte password is a 401 and one failure while oversized and malformed input is a side effect free 400`() {
        support.createAdmin(totpSecret = totpService.generateSecret())

        login("ops@example.com", "a".repeat(73)).andExpect(status().isUnauthorized)
        assertEquals(1, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
        assertEquals(1, failedRowCount())

        login("ops@example.com", "a".repeat(1025)).andExpect(status().isBadRequest)
        login("   ", "Wrong-Password-123").andExpect(status().isBadRequest)
        rawLogin("""{"email":"ops@example.com"}""").andExpect(status().isBadRequest)
        rawLogin("""{"password":"Wrong-Password-123"}""").andExpect(status().isBadRequest)
        rawLogin("{not json").andExpect(status().isBadRequest)
        rawLogin("").andExpect(status().isBadRequest)

        assertEquals(1, jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins", Int::class.java))
        assertEquals(1, count("admin_audit_log"))
    }

    @Test
    fun `an email of exactly 255 characters fails with 401 and a 256 character email is a validation 400`() {
        val email255 = "a".repeat(243) + "@example.com"
        assertEquals(255, email255.length)

        login(email255, "Wrong-Password-123").andExpect(status().isUnauthorized)

        val stored = jdbcTemplate.queryForObject("SELECT attempted_email FROM admin_audit_log", String::class.java)!!
        assertEquals(255, stored.length)

        login("a".repeat(244) + "@example.com", "Wrong-Password-123").andExpect(status().isBadRequest)
        assertEquals(1, count("admin_audit_log"))
    }

    @Test
    fun `the submitted password never appears in a response or an audit row`() {
        support.createAdmin(email = "known@example.com", totpSecret = totpService.generateSecret())
        val probe = "Probe-Secret-Pw-8841-ZZ"

        val responses = listOf(
            login("ghost@example.com", probe),
            login("known@example.com", probe),
            login("known@example.com", probe.repeat(5))
        ).map { it.andReturn().response.contentAsString }

        responses.forEach { assertTrue(!it.contains(probe)) }
        assertTrue(count("admin_audit_log") >= 3)
        assertTrue(!allAuditText().contains(probe), "the password must never reach an audit column")
    }
}
