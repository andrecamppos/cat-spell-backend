package com.catspell.api.admin.report

import com.catspell.api.moderation.model.ReportStatus
import com.catspell.api.moderation.service.InteractionPolicy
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
    private val entityManager: EntityManager,
    private val interactionPolicy: InteractionPolicy
) {

    /** One aggregate row with the exact sort key the cursor of the last row must carry. */
    private class GroupRow(
        val reportedUserId: UUID,
        val openCount: Long,
        val inReviewCount: Long,
        val resolvedCount: Long,
        val latestReportAt: Instant,
        val oldestOpenAt: Instant?,
        val sortAt: Instant,
        val distinctReporterCount: Long
    )

    /**
     * [status] keeps groups holding at least one report in that status; every aggregate of a returned row still covers ALL
     * of the user's reports (D-08). An unknown status and a bad cursor are rejected before the database is touched, each
     * with a fixed message that never echoes the input.
     */
    @Transactional(readOnly = true)
    fun listGroups(status: String?, limit: Int, cursor: String?): ReportGroupPage {
        val pageSize = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
        val statusFilter = status?.let { parseStatus(it) }
        val after = cursor?.let { ReportGroupCursor.decode(it) }

        val query = entityManager.createNativeQuery(
            ReportGroupSql.list(withStatusFilter = statusFilter != null, withCursor = after != null)
        )
        // Bound only when the matching constant variant is used: never an untyped NULL parameter (RESEARCH Pitfall 8).
        if (statusFilter != null) query.setParameter("status", statusFilter.name)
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
        val nextCursor = if (hasMore) page.last().let { ReportGroupCursor.encode(it.openCount, it.sortAt, it.reportedUserId) } else null
        return ReportGroupPage(enrich(page), nextCursor)
    }

    /** One query per kind for the whole page, never per row: category counts, display names and the restricted flag. */
    private fun enrich(page: List<GroupRow>): List<ReportGroupResponse> {
        if (page.isEmpty()) return emptyList()
        val ids = page.map { it.reportedUserId }
        val categories = categoryCounts(ids)
        val names = displayNames(ids)
        val restricted = interactionPolicy.restrictedAmong(ids)
        return page.map {
            ReportGroupResponse(
                reportedUserId = it.reportedUserId,
                displayName = names[it.reportedUserId],
                restricted = it.reportedUserId in restricted,
                openCount = it.openCount,
                inReviewCount = it.inReviewCount,
                resolvedCount = it.resolvedCount,
                latestReportAt = it.latestReportAt,
                oldestOpenAt = it.oldestOpenAt,
                categoryCounts = categories[it.reportedUserId].orEmpty(),
                distinctReporterCount = it.distinctReporterCount
            )
        }
    }

    private fun categoryCounts(ids: List<UUID>): Map<UUID, Map<String, Long>> {
        val rows = entityManager.createNativeQuery(ReportGroupSql.CATEGORY_COUNTS).setParameter("ids", ids).resultList
        return rows.map { it as Array<*> }
            .groupBy({ it[0] as UUID }, { (it[1] as String) to (it[2] as Number).toLong() })
            .mapValues { (_, pairs) -> pairs.toMap(java.util.TreeMap()) }
    }

    private fun displayNames(ids: List<UUID>): Map<UUID, String> {
        val rows = entityManager.createQuery(
            "SELECT p.user.id, p.displayName FROM UserProfile p WHERE p.user.id IN :ids",
            Array<Any>::class.java
        ).setParameter("ids", ids).resultList
        return rows.associate { (it[0] as UUID) to (it[1] as String) }
    }

    /** Exact, case-sensitive match against [ReportStatus]; an empty string is unknown. The message never echoes the input. */
    private fun parseStatus(raw: String): ReportStatus =
        ReportStatus.entries.firstOrNull { it.name == raw } ?: throw IllegalArgumentException("Unknown 'status' value")

    /** Maps one row by the fixed column order documented on [ReportGroupSql.list]. */
    private fun toGroupRow(cols: Array<*>): GroupRow = GroupRow(
        reportedUserId = cols[0] as UUID,
        openCount = (cols[1] as Number).toLong(),
        inReviewCount = (cols[2] as Number).toLong(),
        resolvedCount = (cols[3] as Number).toLong(),
        latestReportAt = toInstant(cols[4]),
        oldestOpenAt = cols[5]?.let { toInstant(it) },
        sortAt = toInstant(cols[6]),
        distinctReporterCount = (cols[7] as Number).toLong()
    )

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
