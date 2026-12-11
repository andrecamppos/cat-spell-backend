package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.session.AdminRefreshToken
import com.catspell.api.admin.session.AdminRefreshTokenRepository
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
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
    @Autowired lateinit var refreshTokenRepository: AdminRefreshTokenRepository
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val tx by lazy { TransactionTemplate(transactionManager) }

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

    // ---- Task 2: reuse, concurrency, cap and state changes ----

    private fun latestAudit(action: String): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id DESC LIMIT 1", action)

    private fun sessionRow(id: UUID): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_sessions WHERE id = ?", id)

    private fun responseBody(result: ResultActions): String = result.andReturn().response.contentAsString

    /** A refresh that must answer the generic 401 and leave the refresh-token table untouched by inserts. */
    private fun assertRefused(token: String) {
        val rowsBefore = count("admin_refresh_tokens")
        refresh(token).andExpect(status().isUnauthorized)
        assertEquals(rowsBefore, count("admin_refresh_tokens"), "a refused refresh must not create a token row")
    }

    @Test
    fun `reusing a rotated token revokes the session and writes exactly one reuse row`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val rotated = json(refresh(s.refreshToken).andExpect(status().isOk))
        val newRefresh = rotated["refreshToken"].asText()
        val newAccess = rotated["accessToken"].asText()

        support.clock.advance(Duration.ofSeconds(10))
        refresh(s.refreshToken).andExpect(status().isUnauthorized)

        val session = sessionRow(s.sessionId)
        assertEquals(support.clock.instant(), instantOf(session["revoked_at"]))
        assertEquals("REFRESH_REUSE", session["revoked_reason"])
        assertEquals(1, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
        val row = latestAudit("ADMIN_REFRESH_REUSE_DETECTED")
        assertEquals("FAILURE", row["outcome"])
        assertEquals(admin.id, row["actor_admin_id"])
        assertEquals("SESSION", row["target_type"])
        assertEquals(s.sessionId.toString(), row["target_id"])
        assertNull(row["reason"])
        val details = row["details"] as String?
        assertTrue(details == null || (!details.contains(s.refreshToken) && !details.contains(newRefresh)))

        assertRefused(newRefresh)
        operatorGet(newAccess).andExpect(status().isUnauthorized)
        operatorGet(s.accessToken).andExpect(status().isUnauthorized)

        refresh(s.refreshToken).andExpect(status().isUnauthorized)
        refresh(s.refreshToken).andExpect(status().isUnauthorized)
        assertEquals(1, auditCount("ADMIN_REFRESH_REUSE_DETECTED"), "a replay of an already revoked session writes no further row")
    }

    @Test
    fun `reuse on one session leaves the same admin's other session fully usable`() {
        val (admin, secret) = seedAdmin()
        val s1 = login(admin, secret)
        val s2 = login(admin, secret)
        assertNotEquals(s1.sessionId, s2.sessionId)
        json(refresh(s1.refreshToken).andExpect(status().isOk))

        refresh(s1.refreshToken).andExpect(status().isUnauthorized)

        assertNotNull(sessionRow(s1.sessionId)["revoked_at"])
        assertNull(sessionRow(s2.sessionId)["revoked_at"])
        operatorGet(s2.accessToken).andExpect(status().isNotFound)
        val rotated = json(refresh(s2.refreshToken).andExpect(status().isOk))
        operatorGet(rotated["accessToken"].asText()).andExpect(status().isNotFound)
        assertEquals(1, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
    }

    @Test
    fun `two simultaneous refreshes with one token give one 200 and one 401 and end with the session revoked`() {
        val (admin, secret) = seedAdmin()
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(10) { round ->
                val s = login(admin, secret)
                val start = CountDownLatch(1)
                val futures = (1..2).map {
                    pool.submit<Pair<Int, String>> {
                        start.await()
                        val response = refresh(s.refreshToken).andReturn().response
                        response.status to response.contentAsString
                    }
                }
                start.countDown()
                val results = futures.map { it.get(60, TimeUnit.SECONDS) }

                assertEquals(listOf(200, 401), results.map { it.first }.sorted(), "round $round must have exactly one winner")
                val winner = objectMapper.readTree(results.single { it.first == 200 }.second)
                val session = sessionRow(s.sessionId)
                assertNotNull(session["revoked_at"], "the loser is treated as reuse so the session ends revoked")
                assertEquals("REFRESH_REUSE", session["revoked_reason"])
                assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'ADMIN_REFRESH_REUSE_DETECTED' AND target_id = ?",
                        Int::class.java, s.sessionId.toString()
                    )
                )
                refresh(winner["refreshToken"].asText()).andExpect(status().isUnauthorized)
                operatorGet(winner["accessToken"].asText()).andExpect(status().isUnauthorized)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a refresh one second before the session expiry succeeds and is capped at the expiry`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(8)), s.sessionExpiresAt)
        support.clock.set(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(8)).minusSeconds(1))

        val body = json(refresh(s.refreshToken).andExpect(status().isOk))

        assertEquals(s.sessionExpiresAt, Instant.parse(body["accessTokenExpiresAt"].asText()))
        assertEquals(s.sessionExpiresAt, instantOf(tokenRow(body["refreshToken"].asText())["expires_at"]))

        support.clock.set(s.sessionExpiresAt)
        refresh(body["refreshToken"].asText()).andExpect(status().isUnauthorized)
        assertEquals(0, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
        assertNull(sessionRow(s.sessionId)["revoked_at"], "a strictly expired refresh does not revoke the session")
    }

    @Test
    fun `the access expiry is the smaller of now plus 15 minutes and the session expiry`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)

        support.clock.set(ADMIN_TEST_ANCHOR.plus(Duration.ofMinutes(14)))
        val early = json(refresh(s.refreshToken).andExpect(status().isOk))
        assertEquals(support.clock.instant().plusSeconds(900), Instant.parse(early["accessTokenExpiresAt"].asText()))

        support.clock.set(ADMIN_TEST_ANCHOR.plus(Duration.ofHours(7)).plus(Duration.ofMinutes(45)))
        val late = json(refresh(early["refreshToken"].asText()).andExpect(status().isOk))
        assertEquals(s.sessionExpiresAt, Instant.parse(late["accessTokenExpiresAt"].asText()))
        assertEquals(s.sessionExpiresAt, instantOf(tokenRow(late["refreshToken"].asText())["expires_at"]))
    }

    @Test
    fun `refreshing every 14 minutes never extends past 8 hours and the crossing refresh is refused`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val cap = s.sessionExpiresAt
        var token = s.refreshToken
        var minutes = 0L

        while (true) {
            minutes += 14
            support.clock.set(ADMIN_TEST_ANCHOR.plus(Duration.ofMinutes(minutes)))
            if (!support.clock.instant().isBefore(cap)) break
            val body = json(refresh(token).andExpect(status().isOk))
            assertTrue(!Instant.parse(body["accessTokenExpiresAt"].asText()).isAfter(cap))
            token = body["refreshToken"].asText()
            assertEquals(cap, instantOf(tokenRow(token)["expires_at"]))
        }

        assertTrue(minutes > 8 * 60)
        refresh(token).andExpect(status().isUnauthorized)
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_refresh_tokens WHERE expires_at > ?", Int::class.java, Timestamp.from(cap)))
    }

    private fun adminPost(path: String, bearerToken: String, body: Map<String, String>): ResultActions =
        mockMvc.perform(
            post(path).contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", support.bearer(bearerToken))
                .content(objectMapper.writeValueAsString(body))
        )

    @Test
    fun `disabling the admin ends refresh and re-enabling does not resurrect the token`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val boss = support.authenticated("boss@example.com")

        adminPost("/api/admin/admins/${admin.id}/disable", boss.token, mapOf("reason" to "left the team")).andExpect(status().isOk)
        assertRefused(s.refreshToken)
        adminPost("/api/admin/admins/${admin.id}/enable", boss.token, mapOf("reason" to "came back")).andExpect(status().isOk)
        assertRefused(s.refreshToken)
        operatorGet(s.accessToken).andExpect(status().isUnauthorized)
    }

    @Test
    fun `a self-service password change ends refresh`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)

        adminPost(
            "/api/admin/auth/change-password", s.accessToken,
            mapOf("currentPassword" to AdminTestSupport.DEFAULT_PASSWORD, "newPassword" to "Brand-New-Passw0rd!")
        ).andExpect(status().isNoContent)

        assertRefused(s.refreshToken)
    }

    @Test
    fun `another admin resetting the TOTP ends refresh`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val boss = support.authenticated("boss@example.com")

        adminPost("/api/admin/admins/${admin.id}/reset-totp", boss.token, mapOf("reason" to "lost phone")).andExpect(status().isOk)

        assertRefused(s.refreshToken)
    }

    @Test
    fun `another admin resetting the password ends refresh`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val boss = support.authenticated("boss@example.com")

        adminPost(
            "/api/admin/admins/${admin.id}/reset-password", boss.token,
            mapOf("temporaryPassword" to "Temporary-Password-1", "reason" to "forgot it")
        ).andExpect(status().isOk)

        assertRefused(s.refreshToken)
    }

    @Test
    fun `a session revoked directly ends refresh`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = ?, revoked_reason = 'TEST' WHERE id = ?", Timestamp.from(support.clock.instant()), s.sessionId)

        assertRefused(s.refreshToken)
        assertEquals(0, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
    }

    @Test
    fun `every refusal answers the same body and only reuse leaves evidence`() {
        val (admin, secret) = seedAdmin()
        val used = login(admin, secret)
        json(refresh(used.refreshToken).andExpect(status().isOk))
        val revoked = login(admin, secret)
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = ?, revoked_reason = 'TEST' WHERE id = ?", Timestamp.from(support.clock.instant()), revoked.sessionId)
        val expired = login(admin, secret)
        val auditBefore = count("admin_audit_log")

        val unknown = responseBody(refresh("A".repeat(43)).andExpect(status().isUnauthorized))
        val malformed = responseBody(refresh("not a token!!").andExpect(status().isUnauthorized))
        val exactlyMax = responseBody(refresh("x".repeat(256)).andExpect(status().isUnauthorized))
        support.clock.set(expired.sessionExpiresAt.plusSeconds(1))
        val pastExpiry = responseBody(refresh(expired.refreshToken).andExpect(status().isUnauthorized))
        assertEquals(auditBefore, count("admin_audit_log"), "unknown and expired tokens name no account so write no row")

        val revokedSession = responseBody(refresh(revoked.refreshToken).andExpect(status().isUnauthorized))
        val reused = responseBody(refresh(used.refreshToken).andExpect(status().isUnauthorized))

        assertEquals(1, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
        val bodies = listOf(unknown, malformed, exactlyMax, pastExpiry, revokedSession, reused)
        assertEquals(1, bodies.toSet().size, "all refusals must be byte-identical: $bodies")
        assertTrue(unknown.contains("Not authorized"))
    }

    @Test
    fun `claim consumes a token once and rejects it at exactly its expiry`() {
        val admin = support.createAdmin()
        val session = support.createSession(admin)
        val sessionId = requireNotNull(session.id)
        val now = support.clock.instant()
        fun token(hash: String, expiresAt: Instant) = refreshTokenRepository.saveAndFlush(
            AdminRefreshToken(sessionId = sessionId, tokenHash = hash, createdAt = now, expiresAt = expiresAt)
        )
        token("a".repeat(64), now.plusSeconds(60))
        token("b".repeat(64), now)
        token("c".repeat(64), now.plusMillis(1))

        assertEquals(1, tx.execute { refreshTokenRepository.claim("a".repeat(64), now) })
        assertEquals(now, instantOf(jdbcTemplate.queryForMap("SELECT used_at FROM admin_refresh_tokens WHERE token_hash = ?", "a".repeat(64))["used_at"]))
        assertEquals(0, tx.execute { refreshTokenRepository.claim("a".repeat(64), now) })
        assertEquals(0, tx.execute { refreshTokenRepository.claim("b".repeat(64), now) }, "expires_at equal to now is expired")
        assertEquals(1, tx.execute { refreshTokenRepository.claim("c".repeat(64), now) }, "one millisecond of life is enough")
        assertEquals(0, tx.execute { refreshTokenRepository.claim("d".repeat(64), now) })

        assertNotNull(refreshTokenRepository.findByTokenHash("a".repeat(64)))
        assertNull(refreshTokenRepository.findByTokenHash("d".repeat(64)))
    }

    // ---- Task 3: logout, validation and the evidence sweep ----

    private fun logout(accessToken: String?): ResultActions {
        val request = post("/api/admin/auth/logout")
        if (accessToken != null) request.header("Authorization", support.bearer(accessToken))
        return mockMvc.perform(request)
    }

    @Test
    fun `logout revokes the current session audits once and kills both tokens at once`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)

        logout(s.accessToken).andExpect(status().isNoContent)

        val session = sessionRow(s.sessionId)
        assertEquals(support.clock.instant(), instantOf(session["revoked_at"]))
        assertEquals("LOGOUT", session["revoked_reason"])
        assertEquals(1, auditCount("ADMIN_LOGOUT"))
        val row = latestAudit("ADMIN_LOGOUT")
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(admin.id, row["actor_admin_id"])
        assertEquals("SESSION", row["target_type"])
        assertEquals(s.sessionId.toString(), row["target_id"])
        assertNull(row["reason"])
        operatorGet(s.accessToken).andExpect(status().isUnauthorized)
        assertRefused(s.refreshToken)
        assertEquals(0, auditCount("ADMIN_REFRESH_REUSE_DETECTED"), "refusing a logged-out session is not reuse")
    }

    @Test
    fun `a second logout and a logout without a usable token are 401 and write no row`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        logout(s.accessToken).andExpect(status().isNoContent)
        val before = count("admin_audit_log")

        logout(s.accessToken).andExpect(status().isUnauthorized)
        logout(null).andExpect(status().isUnauthorized)
        val challenge = json(
            mockMvc.perform(
                post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("email" to admin.email, "password" to AdminTestSupport.DEFAULT_PASSWORD)))
            ).andExpect(status().isOk)
        )["challengeToken"].asText()
        logout(challenge).andExpect(status().isUnauthorized)
        logout("not-a-jwt").andExpect(status().isUnauthorized)

        assertEquals(before, count("admin_audit_log"))
        assertEquals(1, auditCount("ADMIN_LOGOUT"))
    }

    @Test
    fun `logging out one session leaves the same admin's other session usable`() {
        val (admin, secret) = seedAdmin()
        val s1 = login(admin, secret)
        val s2 = login(admin, secret)

        logout(s1.accessToken).andExpect(status().isNoContent)

        assertNull(sessionRow(s2.sessionId)["revoked_at"])
        operatorGet(s2.accessToken).andExpect(status().isNotFound)
        val rotated = json(refresh(s2.refreshToken).andExpect(status().isOk))
        assertTrue(rotated["refreshToken"].asText().isNotBlank())
        assertRefused(s1.refreshToken)
    }

    @Test
    fun `refresh validation answers 400 without any database change`() {
        val (admin, secret) = seedAdmin()
        login(admin, secret)
        val sessions = count("admin_sessions")
        val tokens = count("admin_refresh_tokens")
        val audit = count("admin_audit_log")

        refresh(null).andExpect(status().isBadRequest)
        mockMvc.perform(post("/api/admin/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("""{"other":"x"}"""))
            .andExpect(status().isBadRequest)
        mockMvc.perform(post("/api/admin/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("""{"refreshToken":null}"""))
            .andExpect(status().isBadRequest)
        refresh("").andExpect(status().isBadRequest)
        refresh("   ").andExpect(status().isBadRequest)
        refresh("x".repeat(257)).andExpect(status().isBadRequest)
        mockMvc.perform(post("/api/admin/auth/refresh").contentType(MediaType.APPLICATION_JSON).content("{not json"))
            .andExpect(status().isBadRequest)
        mockMvc.perform(post("/api/admin/auth/refresh").contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest)

        assertEquals(sessions, count("admin_sessions"))
        assertEquals(tokens, count("admin_refresh_tokens"))
        assertEquals(audit, count("admin_audit_log"))
        refresh("x".repeat(256)).andExpect(status().isUnauthorized)
    }

    @Test
    fun `no token or code from login refresh reuse and logout is stored in any admin column`() {
        val (admin, secret) = seedAdmin()
        val s = login(admin, secret)
        val secrets = mutableListOf(s.accessToken, s.refreshToken)
        val totpCodes = mutableListOf(support.totpCode(secret))

        val first = json(refresh(s.refreshToken).andExpect(status().isOk))
        secrets += listOf(first["accessToken"].asText(), first["refreshToken"].asText())
        refresh(s.refreshToken).andExpect(status().isUnauthorized)

        val s2 = login(admin, secret)
        secrets += listOf(s2.accessToken, s2.refreshToken)
        totpCodes += support.totpCode(secret)
        val second = json(refresh(s2.refreshToken).andExpect(status().isOk))
        secrets += listOf(second["accessToken"].asText(), second["refreshToken"].asText())
        logout(second["accessToken"].asText()).andExpect(status().isNoContent)

        val challenge = json(
            mockMvc.perform(
                post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(mapOf("email" to admin.email, "password" to AdminTestSupport.DEFAULT_PASSWORD)))
            ).andExpect(status().isOk)
        )["challengeToken"].asText()
        secrets += challenge

        val everything = allAdminTablesText()
        secrets.forEach { assertTrue(!everything.contains(it), "a credential leaked into the admin tables") }
        // The refresh tokens live only as hashes, so the hash of each must be present exactly where expected.
        assertTrue(everything.contains(sha256Hex(s.refreshToken)))
        totpCodes.forEach { code ->
            val columns = jdbcTemplate.queryForList("SELECT action, details, reason FROM admin_audit_log")
                .flatMap { it.values }.filterIsInstance<String>()
            assertTrue(columns.none { it.contains(code) }, "a TOTP code must not appear in audit text")
        }
        assertEquals(2, auditCount("ADMIN_LOGIN_SUCCESS"))
        assertEquals(1, auditCount("ADMIN_REFRESH_REUSE_DETECTED"))
        assertEquals(1, auditCount("ADMIN_LOGOUT"))
    }
}
