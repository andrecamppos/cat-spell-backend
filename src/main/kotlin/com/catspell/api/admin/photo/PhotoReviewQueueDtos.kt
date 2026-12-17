package com.catspell.api.admin.photo

import com.catspell.api.moderation.model.PhotoKind
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** The owner of a queued photo. [displayName] is null when the owner has no profile. */
data class PhotoReviewOwner(val userId: UUID, val displayName: String?)

/** The cat a queued cat photo belongs to; absent on a user photo. */
data class PhotoReviewCat(val catId: UUID, val name: String)

/**
 * One queued photo (ADM-02; D-07 as amended on 2026-12-16): the rendition storage keys exactly as the existing photo DTOs
 * return them, never absolute URLs. [photoType] is `user` or `cat`. [uploadedAt] is the row `created_at`, which is the
 * presign time (up to the pending-expiry window before the confirm). [openReportCount] counts the photo's OPEN and IN_REVIEW
 * photo reports. There is no reporter property anywhere on this type (Phase 22 D-14).
 */
data class PhotoReviewQueueItem(
    val photoType: String,
    val photoId: UUID,
    val owner: PhotoReviewOwner,
    val cat: PhotoReviewCat?,
    val s3Key: String,
    val thumbnailS3Key: String?,
    val mediumS3Key: String?,
    val uploadedAt: Instant,
    val openReportCount: Long
)

/** One page of the review queue; [nextCursor] is null on the last page. */
data class PhotoReviewQueuePage(val items: List<PhotoReviewQueueItem>, val nextCursor: String?)

/** The decoded sort key of the last row of a page. */
data class PhotoReviewCursorKey(val openCount: Long, val createdAt: Instant, val kind: PhotoKind, val photoId: UUID)

private const val MICROS_PER_SECOND = 1_000_000L
private const val NANOS_PER_MICRO = 1_000L

private fun epochMicros(instant: Instant): Long =
    Math.addExact(Math.multiplyExact(instant.epochSecond, MICROS_PER_SECOND), instant.nano / NANOS_PER_MICRO)

private fun instantOfMicros(micros: Long): Instant =
    Instant.ofEpochSecond(micros / MICROS_PER_SECOND, (micros % MICROS_PER_SECOND) * NANOS_PER_MICRO)

/**
 * Opaque keyset cursor of the review queue: base64url (no padding) of `v1:<openCount>:<createdAtMicros>:<USER or CAT>:<uuid>`,
 * the sort key of the last row of the page just returned. Each key has exactly one valid cursor string (canonical re-encode
 * check), the error message is fixed and never echoes the input. The open-report count is live, so a report resolved between
 * two page fetches can move a row; a row whose count changed may be skipped or seen late (the trade-off Phase 22 accepted).
 */
object PhotoReviewCursor {

    private const val PREFIX = "v1:"
    private const val INVALID = "Invalid cursor"
    private const val PARTS = 4

    fun encode(openCount: Long, createdAt: Instant, kind: PhotoKind, photoId: UUID): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString("$PREFIX$openCount:${epochMicros(createdAt)}:${kind.name}:$photoId".toByteArray(Charsets.US_ASCII))

    /** Returns the decoded sort key, or throws [IllegalArgumentException] with a fixed message that never echoes [raw]. */
    fun decode(raw: String): PhotoReviewCursorKey {
        val decoded = try {
            val text = String(Base64.getUrlDecoder().decode(raw), Charsets.US_ASCII)
            if (!text.startsWith(PREFIX)) throw IllegalArgumentException(INVALID)
            val parts = text.substring(PREFIX.length).split(":")
            if (parts.size != PARTS) throw IllegalArgumentException(INVALID)
            val openCount = parts[0].toLongOrNull()
            val micros = parts[1].toLongOrNull()
            val kind = PhotoKind.entries.firstOrNull { it.name == parts[2] }
            val photoId = UUID.fromString(parts[3])
            if (openCount == null || micros == null || kind == null || openCount < 0 || micros < 0) null
            else PhotoReviewCursorKey(openCount, instantOfMicros(micros), kind, photoId)
        } catch (_: RuntimeException) {
            null
        }
        if (decoded == null || encode(decoded.openCount, decoded.createdAt, decoded.kind, decoded.photoId) != raw) {
            throw IllegalArgumentException(INVALID)
        }
        return decoded
    }
}
