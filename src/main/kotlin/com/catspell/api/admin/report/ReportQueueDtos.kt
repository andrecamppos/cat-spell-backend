package com.catspell.api.admin.report

import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * One row of the grouped report queue (ADM-03, D-08): everything an admin needs to decide which reported user to open next.
 * The aggregates always cover ALL of the user's reports; the status filter only decides which groups appear. There is no
 * reporter property anywhere on this type (D-14): the only reporter-related datum is the distinct-reporter COUNT.
 */
data class ReportGroupResponse(
    val reportedUserId: UUID,
    val displayName: String?,
    val restricted: Boolean,
    val openCount: Long,
    val inReviewCount: Long,
    val resolvedCount: Long,
    val latestReportAt: Instant,
    val oldestOpenAt: Instant?,
    val categoryCounts: Map<String, Long>,
    val distinctReporterCount: Long
)

/** One page of the grouped queue; [nextCursor] is null on the last page. */
data class ReportGroupPage(val items: List<ReportGroupResponse>, val nextCursor: String?)

/**
 * One report of a reported user, as an admin sees it in the per-user detail list (D-08). There is no reporter property
 * (D-14): who reported is available only through the audited reveal. [details] is the reporter's free text, returned as
 * stored because an admin needs it to triage. [photoType] is `user` or `cat`, with [photoId], for a photo report and null
 * for a report about the person.
 */
data class ReportDetailResponse(
    val reportId: UUID,
    val category: String,
    val details: String,
    val status: String,
    val createdAt: Instant,
    val claimedByAdminId: UUID?,
    val claimedAt: Instant?,
    val resolvedByAdminId: UUID?,
    val resolvedAt: Instant?,
    val outcome: String?,
    val outcomeRefId: UUID?,
    val resolutionReason: String?,
    val photoType: String?,
    val photoId: UUID?
)

/** One page of a user's reports, newest first; [nextCursor] is null on the last page. */
data class ReportDetailPage(val items: List<ReportDetailResponse>, val nextCursor: String?)

private const val MICROS_PER_SECOND = 1_000_000L
private const val NANOS_PER_MICRO = 1_000L

/** Epoch microseconds without going through nanoseconds, which overflows for the year-9999 sentinel. */
private fun epochMicros(instant: Instant): Long =
    Math.addExact(Math.multiplyExact(instant.epochSecond, MICROS_PER_SECOND), (instant.nano / NANOS_PER_MICRO).toLong())

private fun instantOfMicros(micros: Long): Instant =
    Instant.ofEpochSecond(micros / MICROS_PER_SECOND, (micros % MICROS_PER_SECOND) * NANOS_PER_MICRO)

/**
 * Opaque keyset cursor of the grouped queue: base64url (no padding) of `v1:<openCount>:<sortAtMicros>:<userId>`, the
 * sort key of the last row of the page just returned. [sortAt] is the oldest open report time, or the far-future sentinel of
 * [ReportGroupSql] for a group with no OPEN report, so the cursor always carries the exact value the query ordered by.
 */
object ReportGroupCursor {

    private const val PREFIX = "v1:"
    private const val INVALID = "Invalid cursor"
    private const val PARTS = 3

    fun encode(openCount: Long, sortAt: Instant, userId: UUID): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString("$PREFIX$openCount:${epochMicros(sortAt)}:$userId".toByteArray(Charsets.US_ASCII))

    /** Returns the decoded sort key, or throws [IllegalArgumentException] with a fixed message that never echoes [raw]. */
    fun decode(raw: String): Triple<Long, Instant, UUID> {
        val decoded = try {
            val text = String(Base64.getUrlDecoder().decode(raw), Charsets.US_ASCII)
            if (!text.startsWith(PREFIX)) throw IllegalArgumentException(INVALID)
            val parts = text.substring(PREFIX.length).split(":")
            if (parts.size != PARTS) throw IllegalArgumentException(INVALID)
            val openCount = parts[0].toLongOrNull()
            val micros = parts[1].toLongOrNull()
            val userId = UUID.fromString(parts[2])
            if (openCount == null || micros == null || openCount < 0 || micros < 0) null
            else Triple(openCount, instantOfMicros(micros), userId)
        } catch (_: RuntimeException) {
            null
        }
        // Each sort key has exactly one valid cursor string: padding, leading zeros, a plus sign, whitespace, an upper-case
        // uuid and non-canonical trailing bits all fail the re-encode comparison.
        if (decoded == null || encode(decoded.first, decoded.second, decoded.third) != raw) {
            throw IllegalArgumentException(INVALID)
        }
        return decoded
    }
}

/**
 * Opaque keyset cursor of a user's report list: base64url (no padding) of `v1:<createdAtMicros>:<reportId>`, the sort key
 * of the last row of the page just returned. Same canonical re-encode rule and fixed message as [ReportGroupCursor].
 */
object ReportDetailCursor {

    private const val PREFIX = "v1:"
    private const val INVALID = "Invalid cursor"
    private const val PARTS = 2

    fun encode(createdAt: Instant, reportId: UUID): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString("$PREFIX${epochMicros(createdAt)}:$reportId".toByteArray(Charsets.US_ASCII))

    /** Returns the decoded sort key, or throws [IllegalArgumentException] with a fixed message that never echoes [raw]. */
    fun decode(raw: String): Pair<Instant, UUID> {
        val decoded = try {
            val text = String(Base64.getUrlDecoder().decode(raw), Charsets.US_ASCII)
            if (!text.startsWith(PREFIX)) throw IllegalArgumentException(INVALID)
            val parts = text.substring(PREFIX.length).split(":")
            if (parts.size != PARTS) throw IllegalArgumentException(INVALID)
            val micros = parts[0].toLongOrNull()
            val reportId = UUID.fromString(parts[1])
            if (micros == null || micros < 0) null else instantOfMicros(micros) to reportId
        } catch (_: RuntimeException) {
            null
        }
        if (decoded == null || encode(decoded.first, decoded.second) != raw) throw IllegalArgumentException(INVALID)
        return decoded
    }
}
