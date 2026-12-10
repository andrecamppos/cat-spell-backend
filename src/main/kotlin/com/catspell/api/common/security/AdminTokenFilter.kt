package com.catspell.api.common.security

import com.catspell.api.common.exception.AdminAuthException
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Legacy `X-Admin-Token` filter, no longer registered on any path: operator routes are protected by the admin chain and
 * its JWT filter (ADM-01). The class stays one more plan so existing tests compile; plan 19-07 deletes it.
 */
class AdminTokenFilter(
    private val adminTokenGuard: AdminTokenGuard
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        try {
            adminTokenGuard.require(request.getHeader(ADMIN_TOKEN_HEADER))
        } catch (e: AdminAuthException) {
            writeUnauthorized(response, "Not authorized")
            return
        }
        filterChain.doFilter(request, response)
    }

    private companion object {
        const val ADMIN_TOKEN_HEADER = "X-Admin-Token"
    }
}
