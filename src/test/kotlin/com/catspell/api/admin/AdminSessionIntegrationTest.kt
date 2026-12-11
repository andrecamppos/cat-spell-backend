package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.auth.TotpService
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

/**
 * ADM-09 / ADM-12 / D-05 / D-08 / D-14: refresh with rotation, reuse detection, the 8-hour cap and logout, driven
 * through real two-step logins so every token under test was issued by the production code.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminSessionIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService

    private var loginsThisTest = 0

    @BeforeEach
    fun setUp() {
        support.resetClock()
        loginsThisTest = 0
    }

    // ---- helpers ----

    /** A completed two-step login: its tokens, the admin and the TOTP secret that produced them. */
    private data class Session(
        val admin: Admin,
        val secret: ByteArray,
        val accessToken: String,
        val refreshToken: String,
        val sessionExpiresAt: Instant,
        val sessionId: UUID
    )

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun sha256Hex(raw: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

    private fun instantOf(value: Any?): Instant? = (value as Timestamp?)?.toInstant()

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun seedAdmin(email: String = "ops@example.com"): Pair<Admin, ByteArray> {
        val secret = totpService.generateSecret()
        return support.createAdmin(email = email, totpSecret = secret) to secret
    }

    /** Real password step then real code step. The clock advances 30 seconds between logins so a code is never replayed. */
    private fun login(admin: Admin, secret: ByteArray): Session {
        if (loginsThisTest++ > 0) support.clock.advance(Duration.ofSeconds(30))
        val challenge = json(
            mockMvc.perform(
                post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("email" to admin.email, "password" to AdminTestSupport.DEFAULT_PASSWORD)))
            ).andExpect(status().isOk)
        )["challengeToken"].asText()
        val body = json(
            mockMvc.perform(
                post("/api/admin/auth/totp").contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("challengeToken" to challenge, "code" to support.totpCode(secret))))
            ).andExpect(status().isOk)
        )
        val access = body["accessToken"].asText()
        val sessionId = jdbcTemplate.queryForObject(
            "SELECT id FROM admin_sessions WHERE admin_id = ? ORDER BY created_at DESC, id LIMIT 1", UUID::class.java, admin.id
        )!!
        return Session(admin, secret, access, body["refreshToken"].asText(), Instant.parse(body["sessionExpiresAt"].asText()), sessionId)
    }

    private fun refresh(token: String?): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(if (token == null) emptyMap<String, String>() else mapOf("refreshToken" to token)))
        )

    private fun operatorGet(accessToken: String): ResultActions =
        mockMvc.perform(get("/api/admin/does-not-exist").header("Authorization", support.bearer(accessToken)))

    private fun tokenRow(raw: String): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_refresh_tokens WHERE token_hash = ?", sha256Hex(raw))

    private fun allAdminTablesText(): String =
        listOf("admins", "admin_sessions", "admin_refresh_tokens", "admin_audit_log").joinToString("\n") { table ->
            jdbcTemplate.queryForList("SELECT t::text FROM $table t", String::class.java).joinToString("\n")
        }

    // ---- Task 1: rotation ----

    @Test
    fun `refresh rotates the token and returns a new pair with the original session expiry`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)

        val body = json(
            refresh(s.refreshToken).andExpect(status().isOk).andExpect(header().string("Cache-Control", "no-store"))
        )

        assertEquals("Bearer", body["tokenType"].asText())
        assertTrue(body["accessToken"].asText().isNotBlank())
        val newRefresh = body["refreshToken"].asText()
        assertNotEquals(s.refreshToken, newRefresh)
        assertEquals(43, newRefresh.length)
        assertEquals(s.sessionExpiresAt, Instant.parse(body["sessionExpiresAt"].asText()))
        assertEquals(support.clock.instant().plusSeconds(900), Instant.parse(body["accessTokenExpiresAt"].asText()))
    }

    @Test
    fun `refresh consumes the presented row and stores the new token hashed on the unchanged session`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val sessionBefore = jdbcTemplate.queryForMap("SELECT * FROM admin_sessions")

        val body = json(refresh(s.refreshToken).andExpect(status().isOk))
        val newRefresh = body["refreshToken"].asText()
        val newAccess = body["accessToken"].asText()

        val old = tokenRow(s.refreshToken)
        assertEquals(support.clock.instant(), instantOf(old["used_at"]))
        val fresh = tokenRow(newRefresh)
        assertEquals(sha256Hex(newRefresh), fresh["token_hash"])
        assertNull(fresh["used_at"])
        assertEquals(old["session_id"], fresh["session_id"])
        assertEquals(s.sessionExpiresAt, instantOf(fresh["expires_at"]))
        assertEquals(2, count("admin_refresh_tokens"))
        assertEquals(1, count("admin_sessions"))
        assertEquals(instantOf(sessionBefore["expires_at"]), instantOf(jdbcTemplate.queryForMap("SELECT * FROM admin_sessions")["expires_at"]))
        val everything = allAdminTablesText()
        assertTrue(!everything.contains(newRefresh), "the raw refresh token must not be stored")
        assertTrue(!everything.contains(newAccess), "the access token must not be stored")
        assertTrue(!everything.contains(s.refreshToken), "the consumed refresh token must not be stored")
    }

    @Test
    fun `the access token from a refresh reaches the operator routes and a successful refresh is not audited`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)

        val body = json(refresh(s.refreshToken).andExpect(status().isOk))

        operatorGet(body["accessToken"].asText()).andExpect(status().isNotFound)
        assertEquals(1, count("admin_audit_log"))
        assertEquals(1, auditCount("ADMIN_LOGIN_SUCCESS"))
    }

    @Test
    fun `three refreshes in a row each return a fresh pair and mark each consumed token used`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val chain = mutableListOf(s.refreshToken)

        repeat(3) {
            support.clock.advance(Duration.ofMinutes(1))
            val body = json(refresh(chain.last()).andExpect(status().isOk))
            chain += body["refreshToken"].asText()
        }

        assertEquals(4, chain.toSet().size)
        chain.dropLast(1).forEach { assertNotNull(tokenRow(it)["used_at"]) }
        assertNull(tokenRow(chain.last())["used_at"])
        assertEquals(4, count("admin_refresh_tokens"))
    }
}
