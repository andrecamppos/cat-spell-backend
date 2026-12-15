package com.catspell.api.admin.report

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Read-only grouped report queue (ADM-03, D-07, D-08), ordered by open-report count descending, then oldest open report
 * ascending, then user id, with keyset paging so following `nextCursor` visits every group exactly once even through ties.
 *
 * Every request value reaches PostgreSQL only as a bound parameter: the SQL text comes from the constant fragments of
 * [ReportGroupSql], chosen by two booleans. No type read or built here has a reporter property (D-14); the only
 * reporter-related datum is the distinct-reporter count computed in the aggregate. Reading the queue is not audited.
 */
@Service
class ReportQueueQueryService(
    private val entityManager: EntityManager
) {

    /** A page row plus the exact sort key the cursor of the last row must carry. */
    private class GroupRow(val response: ReportGroupResponse, val openCount: Long, val sortAt: Instant)

    @Transactional(readOnly = true)
    fun listGroups(limit: Int, cursor: String?): ReportGroupPage {
        val pageSize = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
        // Validate before touching the database; the message is fixed and never echoes the input.
        val after = cursor?.let { ReportGroupCursor.decode(it) }

        val query = entityManager.createNativeQuery(ReportGroupSql.list(withStatusFilter = false, withCursor = after != null))
        if (after != null) {
            query.setParameter("cNegOpen", -after.first)
            query.setParameter("cSort", after.second)
            query.setParameter("cUser", after.third)
        }
        // Size plus one: the extra row only tells us whether another page exists.
        query.setMaxResults(pageSize + 1)

        val rows = query.resultList.map { toGroupRow(it as Array<*>) }
        val hasMore = rows.size > pageSize
        val page = rows.take(pageSize)
        val nextCursor = if (hasMore) page.last().let { ReportGroupCursor.encode(it.openCount, it.sortAt, it.response.reportedUserId) } else null
        return ReportGroupPage(page.map { it.response }, nextCursor)
    }

    /** Maps one row by the fixed column order documented on [ReportGroupSql.list]. */
    private fun toGroupRow(cols: Array<*>): GroupRow {
        val openCount = (cols[1] as Number).toLong()
        return GroupRow(
            response = ReportGroupResponse(
                reportedUserId = cols[0] as UUID,
                openCount = openCount,
                inReviewCount = (cols[2] as Number).toLong(),
                resolvedCount = (cols[3] as Number).toLong(),
                latestReportAt = toInstant(cols[4]),
                oldestOpenAt = cols[5]?.let { toInstant(it) },
                distinctReporterCount = (cols[7] as Number).toLong()
            ),
            openCount = openCount,
            sortAt = toInstant(cols[6])
        )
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
