package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.report.ReportGroupSql
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Wave 0 spike for the grouped report queue (RESEARCH A3, A5). Proves, against a real PostgreSQL schema, that the constant
 * native SQL of [ReportGroupSql] accepts bound `Long`, `Instant` and `UUID` parameters through `EntityManager.createNativeQuery`,
 * that the `(-open_count, sort_at, reported_id)` row-value keyset pages without gaps or duplicates when groups tie on open
 * count and on oldest-open time, and which Java types Hibernate returns, so the queue service built on it converts correctly.
 */
@SpringBootTest
class ReportGroupQuerySpikeIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var entityManager: EntityManager
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private lateinit var triage: ReportTriageTestSupport
    private val admin = UUID.randomUUID()
    private val t0 = Instant.parse("2030-01-15T10:00:00Z")

    /** A seeded group and the facts the expected order is computed from. */
    private data class Group(val id: UUID, val openCount: Int, val oldestOpen: Instant?)

    private lateinit var groups: List<Group>
    private lateinit var a: UUID
    private lateinit var b: UUID
    private lateinit var c: UUID
    private lateinit var d: UUID
    private lateinit var e: UUID
    private lateinit var f: UUID

    /** One result row of [ReportGroupSql.list] with the documented column order. */
    private data class Row(
        val reportedId: UUID,
        val openCount: Long,
        val inReviewCount: Long,
        val resolvedCount: Long,
        val latestReportAt: Instant,
        val oldestOpenAt: Instant?,
        val sortAt: Instant,
        val distinctReporters: Long
    )

    @BeforeEach
    fun seed() {
        triage = ReportTriageTestSupport(jdbcTemplate)
        a = triage.seedUser("group-a")
        b = triage.seedUser("group-b")
        c = triage.seedUser("group-c")
        d = triage.seedUser("group-d")
        e = triage.seedUser("group-e")
        f = triage.seedUser("group-f")

        // A and B tie on open count (3) and on oldest-open time (t0); C has three OPEN too but an earlier oldest-open.
        val sharedReporter = triage.seedUser("shared-reporter")
        triage.seedReport(a, reporterId = sharedReporter, category = "SPAM", createdAt = t0)
        triage.seedReport(a, reporterId = sharedReporter, category = "SPAM", createdAt = t0.plus(Duration.ofHours(1)))
        triage.seedReport(a, category = "HARASSMENT", createdAt = t0.plus(Duration.ofHours(2)))
        repeat(3) { i -> triage.seedOpen(b, t0.plus(Duration.ofHours(i.toLong()))) }
        repeat(3) { i -> triage.seedOpen(c, t0.minus(Duration.ofHours(1)).plus(Duration.ofHours(i.toLong()))) }
        // D: one OPEN and two RESOLVED. E: two RESOLVED only (sentinel sort). F: one IN_REVIEW only.
        triage.seedOpen(d, t0.plus(Duration.ofMinutes(5)))
        triage.seedResolved(d, admin)
        triage.seedResolved(d, admin)
        triage.seedResolved(e, admin)
        triage.seedResolved(e, admin)
        triage.seedInReview(f, admin, t0)

        groups = listOf(
            Group(a, 3, t0), Group(b, 3, t0), Group(c, 3, t0.minus(Duration.ofHours(1))),
            Group(d, 1, t0.plus(Duration.ofMinutes(5))), Group(e, 0, null), Group(f, 0, null)
        )
    }

    // ---- conversion the queue service must reuse (RESEARCH A3) ----

    /**
     * The conversion the queue service must reuse for every timestamptz column read from a native query: Hibernate may hand
     * back an [Instant], an [OffsetDateTime] or a [Timestamp] depending on version and dialect, so accept all three.
     */
    private fun toInstant(value: Any?): Instant = when (value) {
        is Instant -> value
        is OffsetDateTime -> value.toInstant()
        is Timestamp -> value.toInstant()
        else -> error("Unexpected temporal type ${value?.javaClass}")
    }

    private fun toRow(raw: Any?): Row {
        val cols = raw as Array<*>
        assertTrue(cols[0] is UUID, "reported_id must come back as a UUID but was ${cols[0]?.javaClass}")
        for (i in 1..3) assertTrue(cols[i] is Number, "count column $i must be a Number but was ${cols[i]?.javaClass}")
        assertTrue(cols[7] is Number, "distinct_reporters must be a Number but was ${cols[7]?.javaClass}")
        return Row(
            reportedId = cols[0] as UUID,
            openCount = (cols[1] as Number).toLong(),
            inReviewCount = (cols[2] as Number).toLong(),
            resolvedCount = (cols[3] as Number).toLong(),
            latestReportAt = toInstant(cols[4]),
            oldestOpenAt = cols[5]?.let { toInstant(it) },
            sortAt = toInstant(cols[6]),
            distinctReporters = (cols[7] as Number).toLong()
        )
    }

    private fun page(size: Int, status: String? = null, after: Row? = null): List<Row> =
        TransactionTemplate(transactionManager).execute {
            val query = entityManager.createNativeQuery(ReportGroupSql.list(status != null, after != null))
            if (status != null) query.setParameter("status", status)
            if (after != null) {
                query.setParameter("cNegOpen", -after.openCount)
                query.setParameter("cSort", after.sortAt)
                query.setParameter("cUser", after.reportedId)
            }
            query.setMaxResults(size)
            query.resultList.map { toRow(it) }
        }!!

    private fun pageAll(size: Int, status: String? = null): List<List<Row>> {
        val pages = mutableListOf<List<Row>>()
        var after: Row? = null
        while (true) {
            val rows = page(size, status, after)
            if (rows.isEmpty()) break
            pages += rows
            after = rows.last()
            check(pages.size < 20) { "paging did not terminate" }
        }
        return pages
    }

    /** Open count desc, oldest open asc (no open report sorts last), then id asc as PostgreSQL compares uuids (unsigned bytes). */
    private fun expectedOrder(candidates: List<Group>): List<UUID> {
        val far = Instant.parse(ReportGroupSql.SORT_SENTINEL)
        return candidates
            .sortedWith(compareBy<Group>({ -it.openCount }, { it.oldestOpen ?: far }, { it.id.toString() }))
            .map { it.id }
    }

    @Test
    fun `paging through ties on open count and oldest open time has no gap and no duplicate`() {
        val expected = expectedOrder(groups)

        listOf(3, 2, 1).forEach { size ->
            val pages = pageAll(size)
            val actual = pages.flatten().map { it.reportedId }
            assertEquals(expected, actual, "page size $size must reproduce the expected order exactly once per group")
            assertEquals(actual.size, actual.toSet().size, "page size $size must not repeat a group")
            assertTrue(pages.dropLast(1).all { it.size == size }, "every page but the last is full at page size $size")
        }
    }

    @Test
    fun `groups without an OPEN report sort after every group that has one`() {
        val ordered = pageAll(10).flatten()
        val firstWithoutOpen = ordered.indexOfFirst { it.openCount == 0L }
        assertTrue(firstWithoutOpen > 0)
        assertTrue(ordered.drop(firstWithoutOpen).all { it.openCount == 0L })
        assertEquals(setOf(e, f), ordered.drop(firstWithoutOpen).map { it.reportedId }.toSet())
        ordered.drop(firstWithoutOpen).forEach {
            assertEquals(null, it.oldestOpenAt)
            assertEquals(Instant.parse(ReportGroupSql.SORT_SENTINEL), it.sortAt)
        }
    }

    @Test
    fun `counts per status and distinct reporters are correct for every group`() {
        val byId = pageAll(10).flatten().associateBy { it.reportedId }

        assertEquals(listOf(3L, 0L, 0L), listOf(byId.getValue(a).openCount, byId.getValue(a).inReviewCount, byId.getValue(a).resolvedCount))
        assertEquals(2L, byId.getValue(a).distinctReporters, "two of the three reports share one reporter")
        assertEquals(3L, byId.getValue(b).distinctReporters)
        assertEquals(listOf(1L, 0L, 2L), listOf(byId.getValue(d).openCount, byId.getValue(d).inReviewCount, byId.getValue(d).resolvedCount))
        assertEquals(listOf(0L, 0L, 2L), listOf(byId.getValue(e).openCount, byId.getValue(e).inReviewCount, byId.getValue(e).resolvedCount))
        assertEquals(listOf(0L, 1L, 0L), listOf(byId.getValue(f).openCount, byId.getValue(f).inReviewCount, byId.getValue(f).resolvedCount))
        assertEquals(t0, byId.getValue(a).oldestOpenAt)
        assertEquals(t0.plus(Duration.ofHours(2)), byId.getValue(a).latestReportAt)
    }

    @Test
    fun `the status filter keeps only groups with that status while the counts still cover every status`() {
        val inReview = pageAll(10, status = "IN_REVIEW").flatten()
        assertEquals(listOf(f), inReview.map { it.reportedId })
        assertEquals(1L, inReview.single().inReviewCount)

        val resolved = pageAll(10, status = "RESOLVED").flatten()
        assertEquals(listOf(d, e), resolved.map { it.reportedId }, "D has an OPEN report, so it sorts before E")
        val groupD = resolved.first { it.reportedId == d }
        assertEquals(1L, groupD.openCount, "the filter decides which groups appear, not what the counts cover")
        assertEquals(2L, groupD.resolvedCount)

        val open = pageAll(2, status = "OPEN").flatten().map { it.reportedId }
        assertEquals(expectedOrder(groups.filter { it.openCount > 0 }), open, "the filter variant pages with a cursor too")
    }

    @Test
    fun `the category counts query returns the per-category counts for one group`() {
        val rows = TransactionTemplate(transactionManager).execute {
            entityManager.createNativeQuery(ReportGroupSql.CATEGORY_COUNTS)
                .setParameter("ids", listOf(a, b))
                .resultList
        }!!

        val counts = rows.map { it as Array<*> }.associate { (it[0] as UUID to it[1] as String) to (it[2] as Number).toLong() }
        assertEquals(2L, counts[a to "SPAM"])
        assertEquals(1L, counts[a to "HARASSMENT"])
        assertEquals(3L, counts[b to "SPAM"])
        assertEquals(3, counts.size, "only the two requested groups are counted")
    }
}
