package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.AdminPasswordService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Duration

/**
 * D-04 / D-07 / D-08 / ADM-09 / ADM-12: the minimal admin management API under `/api/admin/admins`. Authentication
 * material (live sessions and bearer tokens) is seeded through [AdminTestSupport]; state and audit evidence are read
 * straight from the database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminAccountLifecycleIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var passwordService: AdminPasswordService

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    private fun json(result: ResultActions): JsonNode =
        objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun body(vararg pairs: Pair<String, Any?>): String =
        objectMapper.writeValueAsString(linkedMapOf(*pairs))

    private fun createAdmin(token: String?, requestBody: String): ResultActions {
        val request = post("/api/admin/admins").contentType(MediaType.APPLICATION_JSON).content(requestBody)
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun login(email: String, password: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("email" to email, "password" to password))
        )

    private fun count(table: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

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

    // ---- Task 1: create, audit, forced-change login, list ----

    @Test
    fun `creating an admin returns a summary with the forced-change state and no credential field`() {
        val acting = support.authenticated("acting@example.com")

        val response = createAdmin(
            acting.token,
            body(
                "email" to "  New.Admin@Example.com ",
                "temporaryPassword" to TEMP_PASSWORD,
                "reason" to "onboarding a second operator"
            )
        ).andExpect(status().isCreated)
        val text = response.andReturn().response.contentAsString
        val summary = objectMapper.readTree(text)

        assertEquals("new.admin@example.com", summary["email"].asText())
        assertTrue(summary["enabled"].asBoolean())
        assertTrue(summary["mustChangePassword"].asBoolean())
        assertFalse(summary["totpEnrolled"].asBoolean())
        assertFalse(summary["locked"].asBoolean())
        assertTrue(summary["lockedUntil"].isNull)
        assertEquals(
            setOf("id", "email", "enabled", "mustChangePassword", "totpEnrolled", "locked", "lockedUntil", "createdAt"),
            summary.propertyNames().toSet()
        )
        assertFalse(text.contains(TEMP_PASSWORD))
        assertFalse(text.contains("\$2"))
    }

    @Test
    fun `the created row stores only a BCrypt hash and one audit row records the creation with its reason`() {
        val acting = support.authenticated("acting@example.com")
        val summary = json(
            createAdmin(
                acting.token,
                body(
                    "email" to "New.Admin@Example.com",
                    "temporaryPassword" to TEMP_PASSWORD,
                    "reason" to "onboarding a second operator"
                )
            ).andExpect(status().isCreated)
        )
        val newId = summary["id"].asText()

        val row = jdbcTemplate.queryForMap("SELECT * FROM admins WHERE email = 'new.admin@example.com'")
        assertEquals(newId, row["id"].toString())
        val hash = row["password_hash"] as String
        assertTrue(hash.startsWith("\$2"))
        assertTrue(passwordService.matches(TEMP_PASSWORD, hash))
        assertEquals(true, row["must_change_password"])
        assertNull(row["totp_secret_enc"])
        assertNull(row["totp_confirmed_at"])
        assertEquals(acting.admin.id.toString(), row["created_by_admin_id"].toString())

        assertEquals(1, auditCount("ADMIN_CREATED"))
        val audit = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_CREATED'")
        assertEquals("SUCCESS", audit["outcome"])
        assertEquals(acting.admin.id.toString(), audit["actor_admin_id"].toString())
        assertEquals("ADMIN", audit["target_type"])
        assertEquals(newId, audit["target_id"])
        assertEquals("onboarding a second operator", audit["reason"])
        assertFalse(allAuditText().contains(TEMP_PASSWORD))
    }

    @Test
    fun `the new admin logs in with the temporary password and only reaches the forced password change`() {
        val acting = support.authenticated("acting@example.com")
        createAdmin(
            acting.token,
            body("email" to "new.admin@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "onboarding")
        ).andExpect(status().isCreated)

        val response = json(login("new.admin@example.com", TEMP_PASSWORD).andExpect(status().isOk))

        assertEquals("PASSWORD_CHANGE_REQUIRED", response["status"].asText())
        assertNull(response["accessToken"])
        val sessions = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_sessions s JOIN admins a ON a.id = s.admin_id WHERE a.email = ?",
            Int::class.java,
            "new.admin@example.com"
        )
        assertEquals(0, sessions)
    }

    @Test
    fun `the list is ordered by creation time, exposes summary fields only and needs a bearer token`() {
        val acting = support.authenticated("acting@example.com")
        support.clock.advance(Duration.ofMinutes(1))
        createAdmin(
            acting.token,
            body("email" to "second@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "onboarding")
        ).andExpect(status().isCreated)

        val result = mockMvc.perform(
            get("/api/admin/admins").header("Authorization", support.bearer(acting.token))
        ).andExpect(status().isOk)
        val text = result.andReturn().response.contentAsString
        val list = objectMapper.readTree(text)

        assertEquals(2, list.size())
        assertEquals("acting@example.com", list[0]["email"].asText())
        assertEquals("second@example.com", list[1]["email"].asText())
        assertTrue(list[0]["totpEnrolled"].asBoolean())
        assertTrue(list[1]["mustChangePassword"].asBoolean())
        for (entry in list) {
            assertEquals(
                setOf("id", "email", "enabled", "mustChangePassword", "totpEnrolled", "locked", "lockedUntil", "createdAt"),
                entry.propertyNames().toSet()
            )
        }
        assertFalse(text.contains("\$2"))
        assertFalse(text.contains("password_hash", ignoreCase = true))
        assertNotNull(list[0]["createdAt"])

        mockMvc.perform(get("/api/admin/admins")).andExpect(status().isUnauthorized)
        mockMvc.perform(
            post("/api/admin/admins").contentType(MediaType.APPLICATION_JSON)
                .content(body("email" to "x@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "r"))
        ).andExpect(status().isUnauthorized)
    }

    private companion object {
        const val TEMP_PASSWORD = "Temp-Pass-Phrase-12"
    }
}
