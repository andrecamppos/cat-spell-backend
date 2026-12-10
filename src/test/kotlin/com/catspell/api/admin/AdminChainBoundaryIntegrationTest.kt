package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtAuthenticationFilter
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.common.security.JwtAuthenticationFilter
import com.catspell.api.common.security.JwtService
import jakarta.servlet.Filter
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.ApplicationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.web.FilterChainProxy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.util.UUID

/**
 * ADM-01 / ADM-09 / D-05: the order-1 admin chain, its inline JWT filter and the fail-closed user chain, exercised
 * through the real filter chain with MockMvc.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminChainBoundaryIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var adminJwtService: AdminJwtService
    @Autowired lateinit var userJwtService: JwtService
    @Autowired lateinit var filterChainProxy: FilterChainProxy
    @Autowired lateinit var applicationContext: ApplicationContext

    @BeforeEach
    fun resetTestClock() = support.resetClock()

    private val unknownRoute = "/api/admin/does-not-exist"

    @Test
    fun `live admin token on an unknown admin route is authenticated and gets 404`() {
        val seed = support.authenticated()
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(seed.token)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `missing garbage app-user and challenge credentials all get 401 on an admin route`() {
        val seed = support.authenticated()
        val userToken = userJwtService.generateAccessToken(UUID.randomUUID(), "user@example.com")
        val challenge = adminJwtService.issueChallenge(requireNotNull(seed.admin.id), AdminChallengePurpose.TOTP)

        mockMvc.perform(get(unknownRoute)).andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(userToken)))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(challenge)))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `admin token on an authenticated user route gets 401`() {
        val seed = support.authenticated()
        mockMvc.perform(get("/api/profile").header(HttpHeaders.AUTHORIZATION, support.bearer(seed.token)))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `legacy shared-secret header alone gets 401 on an admin route`() {
        mockMvc.perform(get(unknownRoute).header("X-Admin-Token", "legacy-secret-value"))
            .andExpect(status().isUnauthorized)
    }

    // D-05 immediate-effect matrix: the same unexpired token flips from 404 to 401 on the very next request.

    private fun probe(token: String): ResultActions =
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(token)))

    @Test
    fun `disabling the admin makes the very next request 401`() {
        val seed = support.authenticated()
        probe(seed.token).andExpect(status().isNotFound)

        jdbcTemplate.update("UPDATE admins SET enabled = false WHERE id = ?", seed.admin.id)

        probe(seed.token).andExpect(status().isUnauthorized)
    }

    @Test
    fun `revoking the session deleting it or deleting the admin makes the next request 401`() {
        val revoked = support.authenticated("revoked@example.com")
        probe(revoked.token).andExpect(status().isNotFound)
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ?", revoked.session.id)
        probe(revoked.token).andExpect(status().isUnauthorized)

        val sessionDeleted = support.authenticated("session-deleted@example.com")
        probe(sessionDeleted.token).andExpect(status().isNotFound)
        jdbcTemplate.update("DELETE FROM admin_sessions WHERE id = ?", sessionDeleted.session.id)
        probe(sessionDeleted.token).andExpect(status().isUnauthorized)

        val adminDeleted = support.authenticated("admin-deleted@example.com")
        probe(adminDeleted.token).andExpect(status().isNotFound)
        jdbcTemplate.update("DELETE FROM admins WHERE id = ?", adminDeleted.admin.id)
        probe(adminDeleted.token).andExpect(status().isUnauthorized)
    }

    @Test
    fun `session expiry is strict and an expired access token is rejected even with a live session`() {
        // Session ends 10 minutes after the anchor, so the access token exp is capped to the same whole second.
        val admin = support.createAdmin()
        val session = support.createSession(admin, expiresAt = support.clock.instant().plus(Duration.ofMinutes(10)))
        val token = support.accessToken(admin, session)

        support.clock.set(session.expiresAt.minusMillis(1))
        probe(token).andExpect(status().isNotFound)

        support.clock.set(session.expiresAt)
        probe(token).andExpect(status().isUnauthorized)

        // Access token own exp: a long session, but 15 minutes later the 15-minute token is dead.
        support.resetClock()
        val longSeed = support.authenticated("long@example.com")
        support.clock.advance(Duration.ofMinutes(15))
        probe(longSeed.token).andExpect(status().isUnauthorized)
    }

    // Wiring: the admin filter lives in the admin chain only, and is never a bean or a servlet registration.

    private fun filtersFor(path: String): List<Filter> {
        val request = MockHttpServletRequest("GET", path).apply { servletPath = path }
        return filterChainProxy.filterChains.first { it.matches(request) }.filters
    }

    @Test
    fun `admin filter is in the admin chain only and the user filter is in the user chain only`() {
        val adminChain = filtersFor("/api/admin/x")
        assertTrue(adminChain.any { it is AdminJwtAuthenticationFilter })
        assertFalse(adminChain.any { it is JwtAuthenticationFilter })

        val userChain = filtersFor("/api/profile")
        assertTrue(userChain.any { it is JwtAuthenticationFilter })
        assertFalse(userChain.any { it is AdminJwtAuthenticationFilter })
    }

    @Test
    fun `admin jwt filter is neither a bean nor a servlet filter registration`() {
        assertTrue(applicationContext.getBeansOfType(AdminJwtAuthenticationFilter::class.java).isEmpty())
        val filterBeans = applicationContext.getBeansOfType(Filter::class.java).values
        assertFalse(filterBeans.any { it is AdminJwtAuthenticationFilter })
        val registrations = applicationContext.getBeansOfType(FilterRegistrationBean::class.java).values
        assertFalse(registrations.any { it.filter is AdminJwtAuthenticationFilter })
    }
}
