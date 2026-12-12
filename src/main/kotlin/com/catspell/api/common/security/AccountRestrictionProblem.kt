package com.catspell.api.common.security

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.service.ActiveRestriction
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * The one 403 body for a sanctioned account (D-01), shared by GlobalExceptionHandler (controller path) and
 * JwtAuthenticationFilter (servlet path) so both writers emit the same keys: title, status, detail, code, reasonCode and
 * suspendedUntil. Only the sanction code, reason code and end instant are exposed; the free-text reason, report ids and
 * reporter identity never appear here.
 */
object AccountRestrictionProblem {

    fun code(type: SanctionType): String = when (type) {
        SanctionType.BAN -> "ACCOUNT_BANNED"
        SanctionType.SUSPENSION -> "ACCOUNT_SUSPENDED"
    }

    fun detail(type: SanctionType): String = when (type) {
        SanctionType.BAN -> "Account banned"
        SanctionType.SUSPENSION -> "Account suspended"
    }

    /** Insertion-ordered extension members: code first, reasonCode when known, suspendedUntil only for a suspension. */
    fun properties(type: SanctionType, reasonCode: SanctionReasonCode?, endsAt: Instant?): Map<String, String> {
        val properties = LinkedHashMap<String, String>()
        properties["code"] = code(type)
        if (reasonCode != null) properties["reasonCode"] = reasonCode.name
        if (type == SanctionType.SUSPENSION && endsAt != null) {
            properties["suspendedUntil"] = DateTimeFormatter.ISO_INSTANT.format(endsAt)
        }
        return properties
    }

    /**
     * Hand-built JSON (no Jackson mixins in Boot 4). Every value is a fixed token, an enum name or an ISO instant, so no
     * user text needs escaping.
     */
    fun toJson(type: SanctionType, reasonCode: SanctionReasonCode?, endsAt: Instant?): String {
        val members = LinkedHashMap<String, String>()
        members["detail"] = detail(type)
        members.putAll(properties(type, reasonCode, endsAt))
        val tail = members.entries.joinToString(",") { """"${it.key}":"${it.value}"""" }
        return """{"title":"Forbidden","status":403,$tail}"""
    }
}

internal fun writeAccountRestricted(response: HttpServletResponse, restriction: ActiveRestriction) {
    if (response.isCommitted) return
    response.status = HttpServletResponse.SC_FORBIDDEN
    response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
    response.writer.write(AccountRestrictionProblem.toJson(restriction.type, restriction.reasonCode, restriction.endsAt))
}
