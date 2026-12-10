package com.catspell.api.admin.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * Operator-panel CORS policy (D-15): a config-driven allowlist from `app.admin.allowed-origins` (comma-separated),
 * deny-by-default. Exact origins only: a wildcard entry stops startup, and credentials are never allowed.
 *
 * With no origin configured [configuration] is null and [source] holds an empty (deny-all) configuration, so Spring
 * answers every preflight with 403 and emits no grant header. [source] is deliberately not a bean: the name `corsConfigurationSource`
 * belongs to the user chain's `SecurityConfig`, and the admin chain receives this source explicitly.
 */
@Component
class AdminCorsPolicy(@Value("\${app.admin.allowed-origins:}") rawOrigins: String) {

    /** The operator CORS configuration, or null when no origin is configured. */
    val configuration: CorsConfiguration? = buildConfiguration(rawOrigins)

    /**
     * Maps every path under `/api/admin` to [configuration]. When it is null an empty configuration (no allowed
     * origin) is registered instead: with nothing registered Spring would short-circuit a preflight as 200 with no
     * headers, whereas an empty configuration makes it answer 403, an explicit rejection.
     */
    val source: CorsConfigurationSource = UrlBasedCorsConfigurationSource().also { registry ->
        registry.registerCorsConfiguration("/api/admin/**", configuration ?: CorsConfiguration())
    }

    private fun buildConfiguration(rawOrigins: String): CorsConfiguration? {
        val origins = rawOrigins.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        check(origins.none { it.contains("*") }) {
            "app.admin.allowed-origins must list explicit origins; wildcards are not allowed"
        }
        if (origins.isEmpty()) return null
        return CorsConfiguration().apply {
            allowedOrigins = origins
            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE")
            allowedHeaders = listOf("Content-Type", "Authorization")
            allowCredentials = false
            maxAge = 3600L
        }
    }
}
