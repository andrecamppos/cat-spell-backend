package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.TotpService
import org.apache.commons.codec.binary.Base32
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
import java.time.Instant
import java.util.UUID

/**
 * Tracer for Phase 19 (success criteria 1 to 5): one operator is onboarded end to end through the real security chain,
 * filters, services, repositories and audit table, and the whole trail is read back through the audit list. No
 * production component is mocked; the only seeded rows are admin A and its session.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminOnboardingFlowIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    // ---- helpers ----

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun postJson(path: String, body: Map<String, Any?>, token: String? = null): ResultActions {
        val request = post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun auditList(token: String): JsonNode =
        json(mockMvc.perform(get("/api/admin/audit?limit=100").header("Authorization", support.bearer(token))).andExpect(status().isOk))["items"]

    private fun sessionsOf(adminId: Any?): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_sessions WHERE admin_id = ?", Int::class.java, adminId)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun codeFor(secret: ByteArray): String = totpService.code(secret, totpService.currentStep())

    /** Admin A creates admin B; returns B's id. */
    private fun createB(a: AdminSeed): String {
        val created = json(
            postJson(
                "/api/admin/admins",
                mapOf("email" to B_EMAIL, "temporaryPassword" to TEMP_PASSWORD, "reason" to CREATE_REASON),
                a.token
            ).andExpect(status().isCreated)
        )
        return created["id"].asText()
    }

    private fun bLogin(password: String): ResultActions =
        postJson("/api/admin/auth/login", mapOf("email" to B_EMAIL, "password" to password))

    // ---- Test 1: the single path ----

    @Test
    fun `an operator is onboarded end to end and the whole trail reads back through the audit list`() {
        val a = support.authenticated("admin-a@example.com")
        val aId = a.admin.id.toString()
        val bId = createB(a)

        // password step with the temporary password: a challenge, never a session
        val first = json(bLogin(TEMP_PASSWORD).andExpect(status().isOk))
        assertEquals("PASSWORD_CHANGE_REQUIRED", first["status"].asText())
        assertNull(first["accessToken"])

        // forced change: next challenge is the enrollment, with a Base32 secret
        val enrol = json(
            postJson(
                "/api/admin/auth/change-password",
                mapOf("challengeToken" to first["challengeToken"].asText(), "currentPassword" to TEMP_PASSWORD, "newPassword" to NEW_PASSWORD)
            ).andExpect(status().isOk)
        )
        assertEquals("TOTP_ENROLLMENT_REQUIRED", enrol["status"].asText())
        val secret = Base32().decode(enrol["totpSecret"].asText())
        assertTrue(secret.isNotEmpty())

        // the accepted code is the only thing that creates a session
        assertEquals(0, sessionsOf(UUID.fromString(bId)))
        val session = json(
            postJson("/api/admin/auth/totp", mapOf("challengeToken" to enrol["challengeToken"].asText(), "code" to codeFor(secret)))
                .andExpect(status().isOk)
        )
        val access = session["accessToken"].asText()
        val refresh1 = session["refreshToken"].asText()
        assertTrue(access.isNotBlank() && refresh1.isNotBlank())
        assertEquals(Instant.parse(session["sessionExpiresAt"].asText()), support.clock.instant().plus(Duration.ofHours(8)))
        assertEquals(1, sessionsOf(UUID.fromString(bId)))

        // the new operator issues an invite with a reason
        val invite = json(
            postJson("/api/admin/invites", mapOf("reason" to INVITE_REASON), access).andExpect(status().isCreated)
        )
        assertTrue(invite["code"].asText().isNotBlank())

        // the audit list shows the whole trail, newest first, ordered by id
        val items = auditList(access)
        assertEquals(
            listOf("INVITE_ISSUED", "ADMIN_LOGIN_SUCCESS", "ADMIN_TOTP_ENROLLED", "ADMIN_PASSWORD_CHANGED", "ADMIN_CREATED"),
            items.toList().map { it["action"].asText() }
        )
        val ids: List<Long> = items.toList().map { it["id"].longValue() }
        assertEquals(ids.sortedDescending(), ids)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(items.toList().all { it["outcome"].asText() == "SUCCESS" })

        val (inviteRow, loginRow, enrolledRow, changedRow, createdRow) = items.toList()
        assertEquals(bId, inviteRow["actorAdminId"].asText())
        assertEquals("INVITE", inviteRow["targetType"].asText())
        assertEquals(INVITE_REASON, inviteRow["reason"].asText())
        assertFalse(inviteRow["targetId"].asText().contains(invite["code"].asText()))

        assertEquals(bId, loginRow["actorAdminId"].asText())
        assertEquals("SESSION", loginRow["targetType"].asText())

        assertEquals(bId, enrolledRow["actorAdminId"].asText())
        assertEquals(bId, enrolledRow["targetId"].asText())

        assertEquals(bId, changedRow["actorAdminId"].asText())
        assertEquals(bId, changedRow["targetId"].asText())

        assertEquals(aId, createdRow["actorAdminId"].asText())
        assertEquals("ADMIN", createdRow["targetType"].asText())
        assertEquals(bId, createdRow["targetId"].asText())
        assertEquals(CREATE_REASON, createdRow["reason"].asText())

        // refresh once: a new pair on the same session
        val refreshed = json(
            postJson("/api/admin/auth/refresh", mapOf("refreshToken" to refresh1)).andExpect(status().isOk)
        )
        val access2 = refreshed["accessToken"].asText()
        val refresh2 = refreshed["refreshToken"].asText()
        assertNotEquals(refresh1, refresh2)
        assertEquals(session["sessionExpiresAt"].asText(), refreshed["sessionExpiresAt"].asText())
        mockMvc.perform(get("/api/admin/audit").header("Authorization", support.bearer(access2))).andExpect(status().isOk)

        // logout, then every credential of that session is dead
        mockMvc.perform(post("/api/admin/auth/logout").header("Authorization", support.bearer(access2)))
            .andExpect(status().isNoContent)
        postJson("/api/admin/auth/refresh", mapOf("refreshToken" to refresh2)).andExpect(status().isUnauthorized)
        postJson("/api/admin/auth/refresh", mapOf("refreshToken" to refresh1)).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/admin/audit").header("Authorization", support.bearer(access))).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/admin/audit").header("Authorization", support.bearer(access2))).andExpect(status().isUnauthorized)

        // admin A still reads the trail and sees the logout as the newest row
        val afterLogout = auditList(a.token)
        assertEquals("ADMIN_LOGOUT", afterLogout[0]["action"].asText())
        assertEquals(bId, afterLogout[0]["actorAdminId"].asText())
        assertEquals(6, afterLogout.size())
    }

    // ---- Test 2: no shortcuts ----

    @Test
    fun `at no stage of the flow does a shortcut yield a session`() {
        val a = support.authenticated("admin-a@example.com")
        val bId = UUID.fromString(createB(a))

        // a correct password alone is not a session, and no enrollment secret exists before the forced change
        val first = json(bLogin(TEMP_PASSWORD).andExpect(status().isOk))
        assertEquals("PASSWORD_CHANGE_REQUIRED", first["status"].asText())
        assertNull(first["accessToken"])
        assertTrue(first["totpSecret"] == null || first["totpSecret"].isNull)
        assertNull(jdbcTemplate.queryForMap("SELECT totp_secret_enc FROM admins WHERE id = ?", bId)["totp_secret_enc"])
        assertEquals(0, sessionsOf(bId))

        // the password-change challenge cannot be spent on the code step, whatever the code
        val challenge = first["challengeToken"].asText()
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to challenge, "code" to "123456")).andExpect(status().isUnauthorized)
        assertEquals(0, sessionsOf(bId))

        // nor can it be used as a bearer token
        mockMvc.perform(get("/api/admin/audit").header("Authorization", support.bearer(challenge))).andExpect(status().isUnauthorized)

        val enrol = json(
            postJson(
                "/api/admin/auth/change-password",
                mapOf("challengeToken" to challenge, "currentPassword" to TEMP_PASSWORD, "newPassword" to NEW_PASSWORD)
            ).andExpect(status().isOk)
        )
        val secret = Base32().decode(enrol["totpSecret"].asText())
        val enrolChallenge = enrol["challengeToken"].asText()

        // the used password-change challenge is not an enrollment challenge, and neither is a bearer
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to challenge, "code" to codeFor(secret))).andExpect(status().isUnauthorized)
        assertEquals(0, sessionsOf(bId))

        // a wrong code on the enrollment challenge yields nothing either
        val wrong = (3..40).map { totpService.code(secret, totpService.currentStep() + it) }
            .first { candidate -> (-1..1).none { totpService.code(secret, totpService.currentStep() + it) == candidate } }
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to enrolChallenge, "code" to wrong)).andExpect(status().isUnauthorized)
        assertEquals(0, sessionsOf(bId))

        // the accepted code creates the session
        val accepted = codeFor(secret)
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to enrolChallenge, "code" to accepted)).andExpect(status().isOk)
        assertEquals(1, sessionsOf(bId))

        // a replay of the accepted code in the same step, on a fresh valid challenge, yields no further session
        val second = json(bLogin(NEW_PASSWORD).andExpect(status().isOk))
        assertEquals("TOTP_REQUIRED", second["status"].asText())
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to second["challengeToken"].asText(), "code" to accepted))
            .andExpect(status().isUnauthorized)
        assertEquals(1, sessionsOf(bId))
        assertEquals(1, auditCount("ADMIN_LOGIN_SUCCESS"))
        assertTrue(auditCount("ADMIN_TOTP_FAILED") >= 2)
    }

    companion object {
        const val B_EMAIL = "operator-b@example.com"
        const val TEMP_PASSWORD = "Temporary-Pass-Phrase-1"
        const val NEW_PASSWORD = "Brand-New-Passphrase-77"
        const val CREATE_REASON = "onboarding a second operator"
        const val INVITE_REASON = "seeding the first invite after onboarding"
    }
}
