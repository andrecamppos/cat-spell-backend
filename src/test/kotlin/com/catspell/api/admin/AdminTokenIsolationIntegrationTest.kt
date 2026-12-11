package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtAuthenticationFilter
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.common.security.JwtService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.time.Duration
import java.util.UUID

/**
 * ADM-01 (both directions), ADM-11 (the legacy header is dead whatever the configuration) and D-13: every route is
 * discovered from the live handler mappings and swept with every kind of credential that must not work.
 *
 * Every request uses an empty JSON body, so validation answers 400 before any service runs and the sweep itself
 * mutates nothing. The legacy property is deliberately set to a valid-looking value for the whole class.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
@TestPropertySource(properties = ["app.invite.admin-token=$LEGACY_VALUE"])
class AdminTokenIsolationIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var adminJwtService: AdminJwtService
    @Autowired lateinit var userJwtService: JwtService
    @Autowired lateinit var environment: Environment

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var handlerMapping: RequestMappingHandlerMapping

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    // ---- discovery ----

    private val allRoutes: List<DiscoveredRoute> by lazy { AdminRouteDiscovery.discover(handlerMapping) }
    private val adminRoutes: List<DiscoveredRoute> by lazy { allRoutes.filter { it.isAdmin } }
    private val publicRoutes: List<DiscoveredRoute> by lazy { adminRoutes.filter { it.method == "POST" && it.pattern in PUBLIC_PATHS } }
    private val protectedRoutes: List<DiscoveredRoute> by lazy { adminRoutes - publicRoutes.toSet() }
    private val userRoutes: List<DiscoveredRoute> by lazy { allRoutes.filter { !it.isAdmin } }

    // ---- requests and credentials ----

    private fun build(route: DiscoveredRoute, headers: Map<String, String>): MockHttpServletRequestBuilder {
        val builder = request(HttpMethod.valueOf(route.method), route.path)
        if (route.hasBody) builder.contentType(MediaType.APPLICATION_JSON).content("{}")
        headers.forEach { (name, value) -> builder.header(name, value) }
        return builder
    }

    /** The status, or 599 when the request escaped as an unhandled exception (which is never an acceptable answer). */
    private fun statusOf(builder: MockHttpServletRequestBuilder): Int =
        try {
            mockMvc.perform(builder).andReturn().response.status
        } catch (_: Exception) {
            599
        }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    /** A credential that must never open an operator route, with optional clock handling around its requests. */
    private class Credential(
        val name: String,
        val headers: Map<String, String>,
        val before: () -> Unit = {},
        val after: () -> Unit = {}
    )

    private fun credentials(): List<Credential> {
        val list = mutableListOf<Credential>()
        list += Credential("no credentials", emptyMap())
        list += Credential("random bearer string", bearer("not-a-token-" + UUID.randomUUID()))
        list += Credential("app-user JWT", bearer(userJwtService.generateAccessToken(UUID.randomUUID(), "user@example.com")))

        val challengeAdmin = support.authenticated("challenge@example.com")
        AdminChallengePurpose.entries.forEach { purpose ->
            list += Credential(
                "admin challenge token ($purpose)",
                bearer(adminJwtService.issueChallenge(requireNotNull(challengeAdmin.admin.id), purpose))
            )
        }

        val revoked = support.authenticated("revoked@example.com")
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ?", revoked.session.id)
        list += Credential("admin token of a revoked session", bearer(revoked.token))

        val disabled = support.authenticated("disabled@example.com")
        jdbcTemplate.update("UPDATE admins SET enabled = false WHERE id = ?", disabled.admin.id)
        list += Credential("admin token of a disabled admin", bearer(disabled.token))

        val tampered = support.authenticated("tampered@example.com")
        list += Credential("admin token with an altered signature", bearer(withAlteredSignature(tampered.token)))

        list += Credential("legacy shared-secret header", mapOf(LEGACY_HEADER to LEGACY_VALUE))

        // Last: its before-hook moves the shared clock past the 15-minute access lifetime (the session itself is 8 hours).
        val expired = support.authenticated("expired@example.com")
        list += Credential(
            "admin access token past its own expiry",
            bearer(expired.token),
            before = { support.clock.advance(Duration.ofMinutes(16)) },
            after = { support.resetClock() }
        )
        return list
    }

    /** Replaces one character inside the signature segment with a different one, so the signature cannot verify. */
    private fun withAlteredSignature(token: String): String {
        val cut = token.lastIndexOf('.') + 1
        val replacement = if (token[cut] == 'A') 'B' else 'A'
        return token.substring(0, cut) + replacement + token.substring(cut + 1)
    }

    private fun stateSnapshot(): String =
        listOf("admins", "admin_sessions", "admin_refresh_tokens").joinToString("\n") { table ->
            jdbcTemplate.queryForList("SELECT t::text FROM $table t ORDER BY 1", String::class.java).joinToString("\n")
        }

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    // ---- Test 3: sweep integrity ----

    @Test
    fun `the discovered admin route set contains the sixteen shipped routes and exactly four public auth routes`() {
        val shipped = listOf(
            "POST /api/admin/auth/login", "POST /api/admin/auth/totp", "POST /api/admin/auth/refresh",
            "POST /api/admin/auth/logout", "POST /api/admin/auth/change-password",
            "POST /api/admin/invites",
            "GET /api/admin/waitlist", "POST /api/admin/waitlist/{id}/invite",
            "GET /api/admin/admins", "POST /api/admin/admins",
            "POST /api/admin/admins/{id}/disable", "POST /api/admin/admins/{id}/enable",
            "POST /api/admin/admins/{id}/reset-totp", "POST /api/admin/admins/{id}/reset-password",
            "POST /api/admin/admins/{id}/unlock",
            "GET /api/admin/audit"
        )
        val discovered = adminRoutes.map { it.toString() }.toSet()
        val missing = shipped.filterNot { it in discovered }
        assertTrue(missing.isEmpty(), "shipped admin routes missing from the handler mappings: $missing (discovered: $discovered)")
        assertTrue(adminRoutes.size >= 16, "expected at least 16 admin routes, discovered ${adminRoutes.size}")

        assertEquals(
            setOf("POST /api/admin/auth/login", "POST /api/admin/auth/totp", "POST /api/admin/auth/refresh", "POST /api/admin/auth/change-password"),
            publicRoutes.map { it.toString() }.toSet()
        )
        assertEquals(PUBLIC_PATHS.toSet(), AdminJwtAuthenticationFilter.PUBLIC_AUTH_PATHS.toSet(), "the filter's public list drifted from the sweep")
        assertEquals(adminRoutes.size - 4, protectedRoutes.size)
        assertTrue(userRoutes.size >= 10, "expected the user API to be discovered too, found ${userRoutes.size}")
    }

    // ---- Test 4: positive control ----

    @Test
    fun `every protected admin route is reachable with a valid admin token so the 401 sweep is caused by the token`() {
        val admin = support.createAdmin("control@example.com", totpSecret = ByteArray(20) { 1 })
        protectedRoutes.forEach { route ->
            // A fresh session per route: logout revokes its own session, and nothing here depends on another route.
            val session = support.createSession(admin)
            val token = support.accessToken(admin, session)
            val status = statusOf(build(route, bearer(token)))
            assertFalse(status == 401 || status == 403 || status == 599, "$route was not reachable with a valid admin token (status $status)")
        }
    }

    // ---- Test 5: direction one over every protected route ----

    @Test
    fun `no credential of the wrong kind opens any protected admin route`() {
        val creds = credentials()
        val before = stateSnapshot()

        creds.forEach { cred ->
            cred.before()
            try {
                protectedRoutes.forEach { route ->
                    val status = statusOf(build(route, cred.headers))
                    assertEquals(401, status, "$route with [${cred.name}] must be 401")
                }
            } finally {
                cred.after()
            }
        }

        assertEquals(before, stateSnapshot(), "the sweep must not change any admin, session or refresh row")
        assertEquals(0, count("admin_audit_log"), "refused requests on protected routes must write no audit row")
    }

    // ---- Test 6: public auth routes ----

    /** A well-formed but wrong body for each public route, so the controller logic (not just validation) is reached. */
    private fun wellFormedBody(route: DiscoveredRoute): String = when (route.pattern) {
        "/api/admin/auth/login" -> """{"email":"nobody@example.com","password":"Wrong-Password-12345"}"""
        "/api/admin/auth/totp" -> """{"challengeToken":"garbage","code":"123456"}"""
        "/api/admin/auth/refresh" -> """{"refreshToken":"garbage"}"""
        else -> """{"currentPassword":"Wrong-Password-12345","newPassword":"Another-Wrong-Password-1"}"""
    }

    @Test
    fun `the four public auth routes never treat a wrong credential as authorization`() {
        val creds = credentials()
        val admins = stateSnapshot()
        val sessions = count("admin_sessions")
        val refreshTokens = count("admin_refresh_tokens")

        creds.forEach { cred ->
            cred.before()
            try {
                publicRoutes.forEach { route ->
                    val empty = statusOf(build(route, cred.headers))
                    assertTrue(empty == 400 || empty == 401, "$route with [${cred.name}] and an empty body answered $empty, expected 400 or 401")

                    val formed = build(route, cred.headers).content(wellFormedBody(route))
                    val status = statusOf(formed)
                    assertEquals(401, status, "$route with [${cred.name}] and a well-formed wrong body must be 401")
                }
            } finally {
                cred.after()
            }
        }

        assertEquals(admins, stateSnapshot(), "no admin, session or refresh row may change")
        assertEquals(sessions, count("admin_sessions"))
        assertEquals(refreshTokens, count("admin_refresh_tokens"))
    }

    // ---- Test 7: direction two ----

    @Test
    fun `an admin access token changes nothing on any user route`() {
        val seed = support.authenticated("direction-two@example.com")
        var refusedWithoutCredentials = 0

        userRoutes.forEach { route ->
            val anonymous = statusOf(build(route, emptyMap()))
            val withAdminToken = statusOf(build(route, bearer(seed.token)))

            if (anonymous == 401) {
                refusedWithoutCredentials++
                assertEquals(401, withAdminToken, "$route is 401 without credentials, so the admin token must also get 401 (got $withAdminToken)")
            }
            if (anonymous !in 200..299) {
                assertFalse(withAdminToken in 200..299, "$route refused the anonymous request ($anonymous) but answered $withAdminToken to the admin token")
            }
            assertFalse(withAdminToken == 599, "$route escaped as an unhandled exception with the admin token")
        }

        assertTrue(refusedWithoutCredentials >= 5, "the control is vacuous: only $refusedWithoutCredentials user routes refused anonymous callers")
        assertEquals(1, count("admins"))
    }

    // ---- Test 8: the legacy property is set and still grants nothing ----

    @Test
    fun `with the retired operator property set the legacy header grants nothing anywhere`() {
        assertEquals(LEGACY_VALUE, environment.getProperty("app.invite.admin-token"), "the sweep must run with the old property set")
        assertEquals(40, LEGACY_VALUE.length)
        val adminsBefore = stateSnapshot()
        val sessionsBefore = count("admin_sessions")
        val headers = mapOf(LEGACY_HEADER to LEGACY_VALUE)

        protectedRoutes.forEach { route ->
            assertEquals(401, statusOf(build(route, headers)), "$route with the legacy header ($LEGACY_VALUE) must be 401")
        }
        publicRoutes.forEach { route ->
            val status = statusOf(build(route, headers))
            assertTrue(status == 400 || status == 401, "$route with the legacy header answered $status, expected 400 or 401")
            assertEquals(401, statusOf(build(route, headers).content(wellFormedBody(route))), "$route with the legacy header and a wrong body must be 401")
        }

        assertEquals(adminsBefore, stateSnapshot())
        assertEquals(sessionsBefore, count("admin_sessions"))
    }

    private companion object {
        const val LEGACY_HEADER = "X-Admin-Token"
        val PUBLIC_PATHS = listOf(
            "/api/admin/auth/login",
            "/api/admin/auth/totp",
            "/api/admin/auth/refresh",
            "/api/admin/auth/change-password"
        )
    }
}

/** 40 characters, in the shape of a real operator secret; the value is irrelevant because nothing reads it any more. */
private const val LEGACY_VALUE = "0123456789abcdef0123456789abcdef01234567"
