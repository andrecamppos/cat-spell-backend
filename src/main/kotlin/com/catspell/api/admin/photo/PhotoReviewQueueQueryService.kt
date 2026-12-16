package com.catspell.api.admin.photo

import com.catspell.api.moderation.model.PhotoKind
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/** Queue size per photo type and per "has an open photo report" flag (D-11); the four values sum to the queue size. */
data class PhotoReviewDepth(
    val userReported: Long,
    val userUnreported: Long,
    val catReported: Long,
    val catUnreported: Long
)

/**
 * Read-only photo review queue (ADM-02; D-03 to D-07), ordered by open-report count descending, then oldest first, then type
 * and id, with keyset paging so following `nextCursor` visits every row exactly once even through ties.
 *
 * Every request value reaches PostgreSQL only as a bound, cast parameter: the SQL text comes from the constant fragments of
 * [PhotoReviewQueueSql]. No reporter data is read or built here; only the open-report count is selected. Reading the queue is
 * not audited.
 */
@Service
class PhotoReviewQueueQueryService(
    private val entityManager: EntityManager
) {

    /**
     * [photoType] is exactly `user` or `cat` (case-sensitive), or null for both. An unknown type and a bad cursor are rejected
     * before the database is touched, each with a fixed message that never echoes the input. A cursor taken from one scope
     * and used with another is simply a position.
     */
    @Transactional(readOnly = true)
    fun list(photoType: String?, limit: Int, cursor: String?): PhotoReviewQueuePage {
        val pageSize = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
        val scope = parseScope(photoType)
        val after = cursor?.let { PhotoReviewCursor.decode(it) }

        val query = entityManager.createNativeQuery(PhotoReviewQueueSql.list(scope, withCursor = after != null))
        // Bound only when the matching constant variant is used: never an untyped NULL parameter (RESEARCH Pitfall 8).
        if (after != null) {
            query.setParameter("cNegOpen", -after.openCount)
            query.setParameter("cAt", after.createdAt)
            query.setParameter("cType", after.kind.name)
            query.setParameter("cId", after.photoId)
        }
        // Size plus one: the extra row only tells us whether another page exists.
        query.setMaxResults(pageSize + 1)

        val rows = query.resultList.map { toRow(it as Array<*>) }
        val hasMore = rows.size > pageSize
        val page = rows.take(pageSize)
        val nextCursor = if (hasMore) {
            page.last().let { PhotoReviewCursor.encode(it.item.openReportCount, it.item.uploadedAt, it.kind, it.item.photoId) }
        } else {
            null
        }
        return PhotoReviewQueuePage(page.map { it.item }, nextCursor)
    }

    /**
     * Queue size split by photo type and by whether the photo has an open photo report (D-11), from one grouped statement
     * built from the same fragments as the queue. Combinations with no rows read 0, so the result always has all four values.
     * Called only by the scheduled depth job, never per gauge read (D-12).
     */
    @Transactional(readOnly = true)
    fun depthCounts(): PhotoReviewDepth {
        var userReported = 0L
        var userUnreported = 0L
        var catReported = 0L
        var catUnreported = 0L
        for (row in entityManager.createNativeQuery(PhotoReviewQueueSql.DEPTH_COUNTS).resultList) {
            val cols = row as Array<*>
            val count = (cols[2] as Number).toLong()
            when (PhotoKind.valueOf(cols[0] as String)) {
                PhotoKind.USER -> if (cols[1] as Boolean) userReported = count else userUnreported = count
                PhotoKind.CAT -> if (cols[1] as Boolean) catReported = count else catUnreported = count
            }
        }
        return PhotoReviewDepth(userReported, userUnreported, catReported, catUnreported)
    }

    private fun parseScope(raw: String?): PhotoReviewQueueSql.Scope {
        if (raw == null) return PhotoReviewQueueSql.Scope.ALL
        return when (PhotoKind.fromPathSegment(raw) ?: throw IllegalArgumentException("Unknown 'photoType' value")) {
            PhotoKind.USER -> PhotoReviewQueueSql.Scope.USER_ONLY
            PhotoKind.CAT -> PhotoReviewQueueSql.Scope.CAT_ONLY
        }
    }

    private class Row(val kind: PhotoKind, val item: PhotoReviewQueueItem)

    /** Maps one row by the fixed column order documented on [PhotoReviewQueueSql.list]. */
    private fun toRow(cols: Array<*>): Row {
        val kind = PhotoKind.valueOf(cols[0] as String)
        val catId = cols[4] as UUID?
        val item = PhotoReviewQueueItem(
            photoType = kind.pathSegment,
            photoId = cols[1] as UUID,
            owner = PhotoReviewOwner(userId = cols[2] as UUID, displayName = cols[3] as String?),
            cat = catId?.let { PhotoReviewCat(catId = it, name = cols[5] as String) },
            s3Key = cols[6] as String,
            thumbnailS3Key = cols[7] as String?,
            mediumS3Key = cols[8] as String?,
            uploadedAt = toInstant(cols[9]),
            openReportCount = (cols[10] as Number).toLong()
        )
        return Row(kind, item)
    }

    /** Hibernate may hand back an [Instant], an [OffsetDateTime] or a [Timestamp] for a timestamptz column. */
    private fun toInstant(value: Any?): Instant = when (value) {
        is Instant -> value
        is OffsetDateTime -> value.toInstant()
        is Timestamp -> value.toInstant()
        else -> error("Unexpected temporal type ${value?.javaClass}")
    }

    private companion object {
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 200
    }
}
