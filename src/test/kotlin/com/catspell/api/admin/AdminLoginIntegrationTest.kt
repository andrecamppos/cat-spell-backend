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
}
