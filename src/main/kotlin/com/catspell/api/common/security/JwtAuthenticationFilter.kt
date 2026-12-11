package com.catspell.api.common.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
class JwtAuthenticationFilter(
    private val jwtService: JwtService
) : OncePerRequestFilter() {

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        // The same normalized path the rate limiter uses (D-16), so MockMvc and Tomcat take the same decision.
        val path = RequestPaths.normalized(request)
        return path.startsWith("/api/auth/register") ||
                path.startsWith("/api/auth/login") ||
                path.startsWith("/api/auth/refresh") ||
                path.startsWith("/api/auth/forgot-password") ||
                path.startsWith("/api/auth/reset-password") ||
                path.startsWith("/api/auth/verify-email") ||
                path.startsWith("/api/auth/resend-verification") ||
                path.startsWith("/api/auth/confirm-email-change") ||
                // Public waitlist join + confirm (Phase 17): a stale Bearer header from the landing page must not 401.
                // Exact matches (IN-06), so a look-alike such as /api/waitlistX still has its Bearer validated.
                path == "/api/waitlist" ||
                path == "/api/waitlist/confirm" ||
                // Operator paths are authenticated by the admin chain with its own key and filter. This
                // servlet-registered copy runs on every path, so it must keep skipping them: an operator token is not
                // a user token and a stale Bearer header must not answer 401 here.
                path == "/api/admin" ||
                path.startsWith("/api/admin/") ||
                path.startsWith("/v3/api-docs")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val authHeader = request.getHeader("Authorization")

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response)
            return
        }

        val token = authHeader.substring(7)

        try {
            val claims = jwtService.validateToken(token)
            val userId = claims.subject
            val email = claims["email"] as? String

            val authentication = UsernamePasswordAuthenticationToken(
                userId, null, emptyList()
            )
            SecurityContextHolder.getContext().authentication = authentication
        } catch (e: Exception) {
            writeUnauthorized(response, "Invalid or expired token")
            return
        }

        filterChain.doFilter(request, response)
    }
}
