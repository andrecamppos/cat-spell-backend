package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminRouteDiscovery
import com.catspell.api.admin.DiscoveredRoute
import com.catspell.api.common.security.JwtAuthenticationFilter
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock

/**
 * D-01 (T-20-42): a token minted before a sanction opens NO user route. Every route is discovered from the live handler
 * mappings (a route added in a later phase is swept without anyone editing this test); the only routes left out are the
 * explicit [PUBLIC] set, which mirrors SecurityConfig's permitAll list for `/api`, and the operator routes, which a user
 * token never reaches. A new public route fails the sweep (it answers 200 or 401, not 403) and forces a conscious change.
 *
 * Every request carries an empty JSON body, so validation or lookup answers before any service mutates anything.
 * Not @Transactional: the gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionRouteSweepIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var handlerMapping: RequestMappingHandlerMapping

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    // ---- discovery ----

    private val allRoutes: List<DiscoveredRoute> by lazy { AdminRouteDiscovery.discover(handlerMapping) }
    private val sweptRoutes: List<DiscoveredRoute> by lazy { allRoutes.filter { !it.isAdmin && it.toString() !in PUBLIC } }

    private data class Outcome(val route: DiscoveredRoute, val status: Int, val code: String?) {
        override fun toString(): String = "$route -> $status${if (code != null) " $code" else ""}"
    }

    private fun build(route: DiscoveredRoute, token: String): MockHttpServletRequestBuilder {
        val builder = request(HttpMethod.valueOf(route.method), route.path).header("Authorization", "Bearer $token")
        if (route.hasBody) builder.contentType(MediaType.APPLICATION_JSON).content("{}")
        return builder
    }

    /** Status and problem `code` of one swept route; an exception that escaped the dispatcher is reported as 599. */
    private fun outcome(route: DiscoveredRoute, token: String): Outcome =
        try {
            val response = mockMvc.perform(build(route, token)).andReturn().response
            val code = try {
                objectMapper.readTree(response.contentAsString)?.get("code")?.asString()
            } catch (_: Exception) {
                null
            }
            Outcome(route, response.status, code)
        } catch (_: Exception) {
            Outcome(route, 599, null)
        }

    private fun sweep(token: String): List<Outcome> = sweptRoutes.map { outcome(it, token) }

    private fun assertEveryRouteRefuses(label: String, token: String, expectedCode: String) {
        val offenders = sweep(token).filter { it.status != 403 || it.code != expectedCode }
        assertTrue(offenders.isEmpty(), "$label: routes that admit or mis-answer a sanctioned token (want 403 $expectedCode): $offenders")
    }

    private fun assertNoAccountCode(label: String, token: String) {
        val offenders = sweep(token).filter { it.code?.startsWith("ACCOUNT_") == true }
        assertTrue(offenders.isEmpty(), "$label: routes that still answer an ACCOUNT_* code: $offenders")
    }

    // ---- (a) sweep integrity ----

    @Test
    fun `the swept set is non-trivial, contains the known user routes and every public entry still exists`() {
        assertTrue(sweptRoutes.size >= 30, "at least thirty swept routes, found ${sweptRoutes.size}: $sweptRoutes")

        val swept = sweptRoutes.map { it.toString() }.toSet()
        val mustSweep = listOf(
            "GET /api/auth/me", "GET /api/profile", "POST /api/discovery/swipe", "GET /api/matches",
            "GET /api/conversations", "POST /api/blocks/{targetUserId}", "POST /api/reports", "POST /api/devices",
            "DELETE /api/devices/{deviceId}"
        )
        val missing = mustSweep.filterNot { it in swept }
        assertTrue(missing.isEmpty(), "known user routes missing from the sweep: $missing")

        val discovered = allRoutes.map { it.toString() }.toSet()
        val stale = PUBLIC.filterNot { it in discovered }
        assertTrue(stale.isEmpty(), "PUBLIC entries that no longer exist as routes (drift): $stale")
        assertTrue(PUBLIC.none { it in swept }, "a public route must not be swept")
        assertEquals(10, PUBLIC.size, "eight public auth routes plus the two waitlist routes")
    }

    // ---- (b) suspension ----

    @Test
    fun `with a pre-suspension token every swept route answers 403 ACCOUNT_SUSPENDED`() {
        val user = support.registerVerifiedUser("sweep-susp@example.com")
        assertNoAccountCode("before the suspension", user.token)

        actions.suspend(user.id)
        assertEveryRouteRefuses("suspension", user.token, "ACCOUNT_SUSPENDED")
    }

    // ---- (c) ban ----

    @Test
    fun `with a pre-ban token every swept route answers 403 ACCOUNT_BANNED`() {
        val user = support.registerVerifiedUser("sweep-ban@example.com")

        actions.ban(user.id)
        assertEveryRouteRefuses("ban", user.token, "ACCOUNT_BANNED")
    }

    // ---- (d) control ----

    @Test
    fun `a healthy verified user never receives an ACCOUNT code on any swept route`() {
        val healthy = support.registerVerifiedUser("sweep-control@example.com")
        val other = support.registerVerifiedUser("sweep-other@example.com")
        actions.ban(other.id)

        assertNoAccountCode("healthy control", healthy.token)
        // The sweep itself is live: the same routes DO answer an ACCOUNT_* code for the sanctioned token.
        assertTrue(sweep(other.token).all { it.code == "ACCOUNT_BANNED" }, "the sanctioned token is refused everywhere")
    }

    // ---- (e) restoration ----

    @Test
    fun `after a lift or an expiry the previously swept token produces no ACCOUNT code on any swept route`() {
        val lifted = support.registerVerifiedUser("sweep-lifted@example.com")
        val expired = support.registerVerifiedUser("sweep-expired@example.com")
        val unbanned = support.registerVerifiedUser("sweep-unbanned@example.com")
        actions.suspend(lifted.id)
        actions.suspend(expired.id)
        actions.ban(unbanned.id)
        assertEveryRouteRefuses("lifted suspension while active", lifted.token, "ACCOUNT_SUSPENDED")
        assertEveryRouteRefuses("expired suspension while active", expired.token, "ACCOUNT_SUSPENDED")
        assertEveryRouteRefuses("lifted ban while active", unbanned.token, "ACCOUNT_BANNED")

        actions.lift(lifted.id)
        actions.expire(expired.id)
        actions.lift(unbanned.id)

        assertNoAccountCode("after a suspension was lifted", lifted.token)
        assertNoAccountCode("after a suspension expired", expired.token)
        assertNoAccountCode("after a ban was lifted", unbanned.token)
    }

    // ---- (f) no exemption ----

    @Test
    fun `the filter exempts no path so the sweep needs no exemption`() {
        assertTrue(JwtAuthenticationFilter.SANCTION_EXEMPT_PATH_PREFIXES.isEmpty(), "an exemption must be a conscious change (D-01)")
    }

    companion object {
        /** The eight public auth routes and the two public waitlist routes: the only user-facing routes a token is not required for. */
        private val PUBLIC: Set<String> = setOf(
            "POST /api/auth/register",
            "POST /api/auth/login",
            "POST /api/auth/refresh",
            "POST /api/auth/forgot-password",
            "POST /api/auth/reset-password",
            "POST /api/auth/verify-email",
            "POST /api/auth/resend-verification",
            "POST /api/auth/confirm-email-change",
            "POST /api/waitlist",
            "GET /api/waitlist/confirm"
        )
    }
}
