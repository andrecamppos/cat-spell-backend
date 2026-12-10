package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpService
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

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

    companion object {
        const val EMAIL = "ops@example.com"
        const val TEMP_PASSWORD = "Temporary-Password-1"
        const val NEW_PASSWORD = "Brand-New-Passw0rd!"
    }
}
