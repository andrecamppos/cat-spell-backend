package com.catspell.api.admin

import com.catspell.api.admin.security.AdminJwtAuthenticationFilter
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.admin.session.AdminSessionRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import java.time.Duration
import java.util.Base64
import java.util.UUID

/** Plain unit test of the per-request filter: public-path leniency, strict-path rejection and the live lookup. */
class AdminJwtAuthenticationFilterTest {

    private val clock = MutableClock(ADMIN_TEST_ANCHOR)
    private val jwtService = AdminJwtService(
        Base64.getEncoder().encodeToString(ByteArray(64) { 11 }),
        Base64.getEncoder().encodeToString(ByteArray(64) { 13 }),
        clock
    )
    private val sessions = mockk<AdminSessionRepository>()
    private val filter = AdminJwtAuthenticationFilter(jwtService, sessions, clock)

    private val adminId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        clock.reset()
        SecurityContextHolder.clearContext()
    }

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    private fun request(path: String, bearer: String?) =
        MockHttpServletRequest("POST", path).apply {
            servletPath = path
            if (bearer != null) addHeader("Authorization", "Bearer $bearer")
        }

    private fun validToken() = jwtService.issueAccess(adminId, sessionId, clock.instant().plus(Duration.ofHours(8))).token

    @Test
    fun `public auth path with a garbage bearer continues the chain unauthenticated and writes nothing`() {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request("/api/admin/auth/login", "garbage"), response, chain)

        assertNotNull(chain.request, "the chain must continue")
        assertNull(SecurityContextHolder.getContext().authentication)
        assertEquals(200, response.status)
        assertEquals("", response.contentAsString)
    }

    @Test
    fun `non-public path with a garbage bearer writes 401 and never calls the chain`() {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request("/api/admin/reports", "garbage"), response, chain)

        assertNull(chain.request, "the chain must not continue")
        assertEquals(401, response.status)
        assertNull(SecurityContextHolder.getContext().authentication)
    }

    @Test
    fun `valid token with a dead session writes 401`() {
        every { sessions.findLiveAdminEmail(adminId, sessionId, clock.instant()) } returns null
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request("/api/admin/reports", validToken()), response, chain)

        assertNull(chain.request)
        assertEquals(401, response.status)
        assertNull(SecurityContextHolder.getContext().authentication)
    }

    @Test
    fun `valid token with a live session sets an admin principal with ROLE_ADMIN and continues`() {
        every { sessions.findLiveAdminEmail(adminId, sessionId, clock.instant()) } returns "ops@example.com"
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request("/api/admin/reports", validToken()), response, chain)

        assertNotNull(chain.request, "the chain must continue")
        val authentication = SecurityContextHolder.getContext().authentication
        assertNotNull(authentication)
        assertEquals(AdminPrincipal(adminId, "ops@example.com", sessionId), authentication!!.principal)
        assertTrue(authentication.authorities.any { it.authority == "ROLE_ADMIN" })
        assertEquals(200, response.status)
    }
}
