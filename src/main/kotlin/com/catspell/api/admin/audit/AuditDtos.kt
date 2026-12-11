package com.catspell.api.admin.audit

import java.time.Instant
import java.util.Base64
import java.util.UUID

/** One audit row as returned to an operator (ADM-13). Exactly these twelve fields, nothing else. */
data class AuditEntryResponse(
    val id: Long,
    val occurredAt: Instant,
    val actorAdminId: UUID?,
    val attemptedEmail: String?,
    val action: String,
    val targetType: String?,
    val targetId: String?,
    val reason: String?,
    val outcome: String,
    val ip: String?,
    val userAgent: String?,
    val details: String?
)

/** One page of audit rows, newest first. [nextCursor] is null on the last page. */
data class AuditPage(
    val items: List<AuditEntryResponse>,
    val nextCursor: String?
)

fun AdminAuditLog.toResponse(): AuditEntryResponse = AuditEntryResponse(
    id = requireNotNull(id),
    occurredAt = occurredAt,
    actorAdminId = actorAdminId,
    attemptedEmail = attemptedEmail,
    action = action,
    targetType = targetType,
    targetId = targetId,
    reason = reason,
    outcome = outcome,
    ip = ip,
    userAgent = userAgent,
    details = details
)

/**
 * Opaque keyset cursor: base64url (no padding) of `v1:<id>` where `<id>` is the id of the last row of the page
 * just returned. The `v1:` prefix leaves room to change the format without breaking stored links.
 */
object AuditCursor {

    private const val PREFIX = "v1:"
    private const val INVALID = "Invalid cursor"

    fun encode(id: Long): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString("$PREFIX$id".toByteArray(Charsets.US_ASCII))

    /** Returns the id, or throws [IllegalArgumentException] with a fixed message that never echoes [raw]. */
    fun decode(raw: String): Long {
        val id = try {
            val text = String(Base64.getUrlDecoder().decode(raw), Charsets.US_ASCII)
            if (!text.startsWith(PREFIX)) throw IllegalArgumentException(INVALID)
            text.substring(PREFIX.length).toLongOrNull()
        } catch (_: IllegalArgumentException) {
            null
        }
        // Each id has exactly one valid cursor string: padding, leading zeros, a plus sign, whitespace and
        // non-canonical trailing bits all fail the re-encode comparison.
        if (id == null || id <= 0 || encode(id) != raw) throw IllegalArgumentException(INVALID)
        return id
    }
}
