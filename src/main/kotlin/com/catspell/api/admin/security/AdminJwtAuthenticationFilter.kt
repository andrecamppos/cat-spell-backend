package com.catspell.api.admin.security

import com.catspell.api.admin.session.AdminSessionRepository
import com.catspell.api.common.exception.AdminAuthException
import com.catspell.api.common.security.RequestPaths
import com.catspell.api.common.security.writeUnauthorized
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock

/**
 * Authenticates an operator request from its admin access token plus a live admin-and-session lookup on EVERY request
 * (D-05: no cache), so a disabled, revoked, expired or deleted admin fails on the very next request even though the
 * access token itself has not expired.
 *
 * It is deliberately not a Spring component: Boot would register any `Filter` bean on every path, outside the admin chain.
 * The instance is created inside `AdminSecurityConfig` and only ever runs in that chain.
 *
 * On the public auth paths ([PUBLIC_AUTH_PATHS]) a missing, stale or garbage token is ignored (treated as no
 * credentials) so a stale panel token cannot lock an operator out of login; the controllers behind those paths
 * authenticate from their own challenge, password or refresh credential. Everywhere else an invalid token is a 401.
 */
class AdminJwtAuthenticationFilter(
    private val jwtService: AdminJwtService,
    private val sessions: AdminSessionRepository,
    private val clock: Clock
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val header = request.getHeader("Authorization")
        if (header == null || !header.startsWith("Bearer ")) {
            filterChain.doFilter(request, response)
            return
        }

        val principal = try {
            val claims = jwtService.parseAccess(header.substring(7))
            val email = sessions.findLiveAdminEmail(claims.adminId, claims.sessionId, clock.instant())
                ?: throw AdminAuthException()
            AdminPrincipal(claims.adminId, email, claims.sessionId)
        } catch (_: Exception) {
            null
        }

        if (principal == null) {
            if (RequestPaths.normalized(request) in PUBLIC_AUTH_PATHS) {
                filterChain.doFilter(request, response)
            } else {
                writeUnauthorized(response, "Not authorized")
            }
            return
        }

        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(
            principal, null, listOf(SimpleGrantedAuthority("ROLE_ADMIN"))
        )
        filterChain.doFilter(request, response)
    }

    companion object {
        val PUBLIC_AUTH_PATHS: List<String> = listOf(
            "/api/admin/auth/login",
            "/api/admin/auth/totp",
            "/api/admin/auth/refresh",
            "/api/admin/auth/change-password"
        )
    }
}
