package com.catspell.api.admin.report

/**
 * Constant native SQL for the grouped report queue (ADM-03, D-07, D-08). Every statement is assembled only from the constant
 * fragments below, so no request value is ever concatenated into SQL: the status filter, the cursor and the id list reach
 * the database only as bound parameters. Four constant variants exist (with or without status filter, with or without
 * cursor) instead of `:status IS NULL OR ...`, so no untyped NULL parameter ever reaches PostgreSQL (RESEARCH Pitfall 8).
 *
 * Result columns of [list], in this fixed order: `reported_id` (uuid), `open_count`, `in_review_count`, `resolved_count`
 * (bigint), `latest_report_at`, `oldest_open_at`, `sort_at` (timestamptz) and `distinct_reporters` (bigint). The page size is
 * applied with `Query.setMaxResults(limit + 1)`, never inside the text.
 */
internal object ReportGroupSql {

    /**
     * Sort value of a group with no OPEN report: a fixed far-future constant, never the special infinite timestamp (it reads
     * back badly through JDBC), so groups without OPEN reports sort after every group that has one.
     */
    const val SORT_SENTINEL = "9999-12-31T00:00:00Z"

    /** Aggregates one row per reported user over ALL statuses; the status filter below only decides which groups appear. */
    private const val AGGREGATE_SELECT =
        "SELECT r.reported_id AS reported_id, " +
            "COUNT(*) FILTER (WHERE r.status = 'OPEN') AS open_count, " +
            "COUNT(*) FILTER (WHERE r.status = 'IN_REVIEW') AS in_review_count, " +
            "COUNT(*) FILTER (WHERE r.status = 'RESOLVED') AS resolved_count, " +
            "MAX(r.created_at) AS latest_report_at, " +
            "MIN(r.created_at) FILTER (WHERE r.status = 'OPEN') AS oldest_open_at, " +
            "COALESCE(MIN(r.created_at) FILTER (WHERE r.status = 'OPEN'), TIMESTAMPTZ '9999-12-31 00:00:00+00') AS sort_at, " +
            "COUNT(DISTINCT r.reporter_id) AS distinct_reporters " +
            "FROM reports r GROUP BY r.reported_id"

    /** Keeps only groups holding at least one report in the requested status (D-08); the value is the bound `:status`. */
    private const val STATUS_HAVING = " HAVING COUNT(*) FILTER (WHERE r.status = :status) > 0"

    private const val OUTER_SELECT =
        "SELECT g.reported_id, g.open_count, g.in_review_count, g.resolved_count, g.latest_report_at, " +
            "g.oldest_open_at, g.sort_at, g.distinct_reporters FROM ("

    /**
     * Row-value keyset over (-open_count, sort_at, reported_id): a row-value comparison needs one direction, so the open count
     * is negated and every column compares ascending. Each parameter is cast so its type never depends on inference.
     */
    private const val CURSOR_WHERE =
        " WHERE (-g.open_count, g.sort_at, g.reported_id) > (" +
            "CAST(:cNegOpen AS bigint), " +
            "CAST(:cSort AS timestamptz), " +
            "CAST(:cUser AS uuid))"

    private const val ORDER_BY = " ORDER BY g.open_count DESC, g.sort_at ASC, g.reported_id ASC"

    private val PLAIN = OUTER_SELECT + AGGREGATE_SELECT + ") g" + ORDER_BY
    private val WITH_STATUS = OUTER_SELECT + AGGREGATE_SELECT + STATUS_HAVING + ") g" + ORDER_BY
    private val WITH_CURSOR = OUTER_SELECT + AGGREGATE_SELECT + ") g" + CURSOR_WHERE + ORDER_BY
    private val WITH_STATUS_AND_CURSOR = OUTER_SELECT + AGGREGATE_SELECT + STATUS_HAVING + ") g" + CURSOR_WHERE + ORDER_BY

    /**
     * One of four constant statements. Bound parameters: `:status` when [withStatusFilter]; `:cNegOpen`, `:cSort`, `:cUser`
     * when [withCursor].
     */
    fun list(withStatusFilter: Boolean, withCursor: Boolean): String = when {
        withStatusFilter && withCursor -> WITH_STATUS_AND_CURSOR
        withStatusFilter -> WITH_STATUS
        withCursor -> WITH_CURSOR
        else -> PLAIN
    }

    /** Per-category counts for the groups of one page; the only parameter is the bound id list `:ids` (one page worth). */
    const val CATEGORY_COUNTS =
        "SELECT r.reported_id, r.category, COUNT(*) FROM reports r WHERE r.reported_id IN (:ids) " +
            "GROUP BY r.reported_id, r.category"
}
