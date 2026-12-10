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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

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
