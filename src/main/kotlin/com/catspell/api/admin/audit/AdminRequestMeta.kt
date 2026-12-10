package com.catspell.api.admin.audit

/**
 * Untrusted request metadata recorded with an audit row. Build it with [of], which bounds the values to the
 * column sizes (ip 45, user agent 512) and maps blank values to null. [SYSTEM] marks actions that no HTTP
 * request caused (startup runners).
 */
data class AdminRequestMeta(val ip: String?, val userAgent: String?) {

    companion object {
        private const val MAX_IP = 45
        private const val MAX_USER_AGENT = 512

        val SYSTEM: AdminRequestMeta = AdminRequestMeta(ip = null, userAgent = "system")

        fun of(ip: String?, userAgent: String?): AdminRequestMeta = AdminRequestMeta(
            ip = ip?.takeIf { it.isNotBlank() }?.take(MAX_IP),
            userAgent = userAgent?.takeIf { it.isNotBlank() }?.take(MAX_USER_AGENT)
        )
    }
}
