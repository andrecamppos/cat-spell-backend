package com.catspell.api.common.security

import com.catspell.api.moderation.service.AccountAccessGate
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

@Component
class JwtAuthenticationFilter(
    private val jwtService: JwtService,
    private val accountAccessGate: AccountAccessGate
) : OncePerRequestFilter() {

    companion object {
        /**
         * Path prefixes a sanctioned user may still call with a valid access token (D-01). Empty on purpose: no user
         * logout endpoint exists (A4), so nothing is exempt, and DELETE /api/devices/{deviceId} stays gated. This is the
         * single place to add one if a logout route ships; SanctionAccessTokenIntegrationTest asserts it is empty so an
         * exemption is always a conscious change.
         */
        internal val SANCTION_EXEMPT_PATH_PREFIXES: List<String> = emptyList()
    }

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
                // a user token and a stale Bearer header must not answer 401 here. The metrics actuator endpoint is
                // claimed by the same admin chain (D-13), so an operator token is not a user token there either.
                path == "/api/admin" ||
                path.startsWith("/api/admin/") ||
                path == "/actuator/metrics" ||
                path.startsWith("/actuator/metrics/") ||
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

        // Only token failures map to 401. The subject must parse as a UUID (every minted token carries one).
        val subject: String
        val userId: UUID
        try {
            subject = jwtService.validateToken(token).subject
            userId = UUID.fromString(subject)
        } catch (e: Exception) {
            writeUnauthorized(response, "Invalid or expired token")
            return
        }

        // The sanction lookup sits OUTSIDE the try block above: a gate or database failure must never be reported as an
        // invalid token (401 makes the app drop its session and loop). A sanctioned account answers 403 so the client
        // can show the suspension instead of refreshing, and the SecurityContext stays untouched (T-20-13, T-20-19).
        val path = RequestPaths.normalized(request)
        if (SANCTION_EXEMPT_PATH_PREFIXES.none { path.startsWith(it) }) {
            val restriction = accountAccessGate.restrictionOf(userId)
            if (restriction != null) {
                writeAccountRestricted(response, restriction)
                return
            }
        }

        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(subject, null, emptyList())

        filterChain.doFilter(request, response)
    }
}
