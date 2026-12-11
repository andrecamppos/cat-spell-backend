package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.TotpService
import org.apache.commons.codec.binary.Base32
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Duration

/**
 * D-01 / ADM-10 / ADM-12: first-login TOTP enrollment. The first valid code against the pending secret confirms
 * enrollment and completes the login; a wrong code leaves the secret pending; the next login asks for a code.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminTotpEnrollmentIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    private fun login(): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf("email" to "ops@example.com", "password" to AdminTestSupport.DEFAULT_PASSWORD)
                    )
                )
        )

    private fun postTotp(challenge: String, code: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/totp")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("challengeToken" to challenge, "code" to code)))
        )

    private fun json(result: ResultActions): JsonNode =
        objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun count(table: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun decode(base32: String): ByteArray = Base32().decode(base32)

    private fun codeFor(secret: ByteArray): String = totpService.code(secret, totpService.currentStep())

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
    fun `the first valid code confirms enrollment and completes the login`() {
        support.createAdmin()
        val enrol = json(login().andExpect(status().isOk))
        assertEquals("TOTP_ENROLLMENT_REQUIRED", enrol["status"].asText())
        val secret = decode(enrol["totpSecret"].asText())

        val session = json(postTotp(enrol["challengeToken"].asText(), codeFor(secret)).andExpect(status().isOk))

        assertTrue(session["accessToken"].asText().isNotBlank())
        assertEquals(1, count("admin_sessions"))
        val admin = jdbcTemplate.queryForMap("SELECT * FROM admins")
        assertNotNull(admin["totp_confirmed_at"])
        assertEquals(totpService.currentStep(), admin["totp_last_used_step"])
        assertEquals(1, auditCount("ADMIN_TOTP_ENROLLED"))
        assertEquals(1, auditCount("ADMIN_LOGIN_SUCCESS"))
        assertEquals(0, auditCount("ADMIN_TOTP_FAILED"))
    }

    @Test
    fun `the next login asks for a code and the same secret keeps working`() {
        support.createAdmin()
        val enrol = json(login().andExpect(status().isOk))
        val secret = decode(enrol["totpSecret"].asText())
        postTotp(enrol["challengeToken"].asText(), codeFor(secret)).andExpect(status().isOk)

        support.clock.advance(Duration.ofSeconds(30))
        val next = json(login().andExpect(status().isOk))

        assertEquals("TOTP_REQUIRED", next["status"].asText())
        assertTrue(next["totpSecret"] == null || next["totpSecret"].isNull)
        postTotp(next["challengeToken"].asText(), codeFor(secret)).andExpect(status().isOk)
        assertEquals(2, count("admin_sessions"))
        assertEquals(1, auditCount("ADMIN_TOTP_ENROLLED"))
    }

    @Test
    fun `a wrong code leaves the secret pending, counts a failure and a fresh enrollment retires the old secret`() {
        support.createAdmin()
        val first = json(login().andExpect(status().isOk))
        val oldSecret = decode(first["totpSecret"].asText())
        val wrong = (3..40).map { totpService.code(oldSecret, totpService.currentStep() + it) }
            .first { candidate -> (-1..1).none { totpService.code(oldSecret, totpService.currentStep() + it) == candidate } }

        postTotp(first["challengeToken"].asText(), wrong).andExpect(status().isUnauthorized)

        val after = jdbcTemplate.queryForMap("SELECT * FROM admins")
        assertNull(after["totp_confirmed_at"])
        assertEquals(1, after["failed_attempts"])
        assertEquals(0, count("admin_sessions"))
        assertEquals(0, auditCount("ADMIN_TOTP_ENROLLED"))

        val second = json(login().andExpect(status().isOk))
        assertEquals("TOTP_ENROLLMENT_REQUIRED", second["status"].asText())
        assertNotEquals(first["totpSecret"].asText(), second["totpSecret"].asText())

        postTotp(second["challengeToken"].asText(), codeFor(oldSecret)).andExpect(status().isUnauthorized)
        assertEquals(0, count("admin_sessions"))
        assertNull(jdbcTemplate.queryForMap("SELECT * FROM admins")["totp_confirmed_at"])

        val newSecret = decode(second["totpSecret"].asText())
        postTotp(second["challengeToken"].asText(), codeFor(newSecret)).andExpect(status().isOk)
        assertNotNull(jdbcTemplate.queryForMap("SELECT * FROM admins")["totp_confirmed_at"])
    }

    @Test
    fun `the secret and the code never reach an audit column`() {
        support.createAdmin()
        val enrol = json(login().andExpect(status().isOk))
        val secretText = enrol["totpSecret"].asText()
        val secret = decode(secretText)
        val storedEnc = jdbcTemplate.queryForObject("SELECT totp_secret_enc FROM admins", String::class.java)!!
        val code = codeFor(secret)

        val wrong = (3..40).map { totpService.code(secret, totpService.currentStep() + it) }
            .first { candidate -> (-1..1).none { totpService.code(secret, totpService.currentStep() + it) == candidate } }
        postTotp(enrol["challengeToken"].asText(), wrong).andExpect(status().isUnauthorized)
        postTotp(enrol["challengeToken"].asText(), code).andExpect(status().isOk)

        val audit = allAuditText()
        assertTrue(audit.isNotBlank())
        assertTrue(!audit.contains(secretText), "the Base32 secret must not be audited")
        assertTrue(!audit.contains(storedEnc), "the stored ciphertext must not be audited")
        assertTrue(!audit.contains(enrol["challengeToken"].asText()), "the challenge token must not be audited")
    }
}
