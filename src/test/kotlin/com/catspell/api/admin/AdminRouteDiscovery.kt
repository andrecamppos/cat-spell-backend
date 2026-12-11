package com.catspell.api.admin

import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/** One discovered controller route: an HTTP method and a path pattern as registered (path variables still in braces). */
data class DiscoveredRoute(val method: String, val pattern: String) {
    /** The pattern with every `{variable}` segment replaced by one fixed UUID, ready to be requested. */
    val path: String get() = pattern.replace(PATH_VARIABLE, FIXED_ID)

    val isAdmin: Boolean get() = pattern.startsWith("/api/admin/") || pattern == "/api/admin"

    val isMutating: Boolean get() = method in MUTATING_METHODS

    val hasBody: Boolean get() = isMutating

    override fun toString(): String = "$method $pattern"

    companion object {
        const val FIXED_ID = "5e1f7c2a-8b3d-4c9e-9a41-0d2f6b7a1c33"
        private val PATH_VARIABLE = Regex("\\{[^}/]+}")
        val MUTATING_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")
    }
}

/**
 * Reads every registered controller route from the live handler mappings, so a sweep follows the application instead
 * of a hand-written list (a route added in a later phase appears here without anyone editing a test).
 */
object AdminRouteDiscovery {

    /** Every method and path pattern under `/api`. A mapping with no explicit method is treated as GET. */
    fun discover(mapping: RequestMappingHandlerMapping): List<DiscoveredRoute> =
        mapping.handlerMethods.keys
            .flatMap { info ->
                val patterns = info.pathPatternsCondition?.patternValues ?: emptySet()
                val methods = info.methodsCondition.methods.map { it.name }.ifEmpty { listOf("GET") }
                patterns.flatMap { pattern -> methods.map { method -> DiscoveredRoute(method, pattern) } }
            }
            .filter { it.pattern.startsWith("/api/") }
            .distinct()
            .sortedWith(compareBy({ it.pattern }, { it.method }))
}
