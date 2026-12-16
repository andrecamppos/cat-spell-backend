package com.catspell.api.admin.photo

/**
 * Constant native SQL for the photo review queue (ADM-02; D-03, D-04, D-05, D-06). Every statement is assembled only from the
 * constant fragments below, so no request value is ever concatenated into SQL: the cursor reaches the database only as bound,
 * cast parameters. Constant variants exist instead of `:x IS NULL OR ...`, so no untyped NULL parameter ever reaches
 * PostgreSQL (RESEARCH Pitfall 8).
 *
 * Result columns of [list], in this fixed order (the mapper is positional): `photo_type` (text, USER or CAT), `photo_id`,
 * `owner_id`, `owner_display_name`, `cat_id`, `cat_name`, `s3_key`, `thumbnail_s3_key`, `medium_s3_key`, `created_at`,
 * `open_count`. The page size is applied with `Query.setMaxResults(limit + 1)`, never inside the text. No reporter column is
 * selected anywhere: only the open-report count leaves the database (Phase 22 D-14).
 */
internal object PhotoReviewQueueSql {

    /** Queued user photos: confirmed (ACTIVE) and not yet reviewed (D-03). */
    private const val USER_BRANCH =
        "SELECT 'USER' AS photo_type, p.id AS photo_id, p.user_id AS owner_id, CAST(NULL AS uuid) AS cat_id, " +
            "CAST(NULL AS varchar) AS cat_name, p.s3_key AS s3_key, p.thumbnail_s3_key AS thumbnail_s3_key, " +
            "p.medium_s3_key AS medium_s3_key, p.created_at AS created_at " +
            "FROM user_photos p WHERE p.status = 'ACTIVE' AND p.review_status = 'PENDING_REVIEW'"

    /** Queued cat photos: same two predicates, owner resolved through the cat profile. */
    private const val CAT_BRANCH =
        "SELECT 'CAT', c.id, cp.user_id, cp.id, cp.name, c.s3_key, c.thumbnail_s3_key, c.medium_s3_key, c.created_at " +
            "FROM cat_photos c JOIN cat_profiles cp ON cp.id = c.cat_profile_id " +
            "WHERE c.status = 'ACTIVE' AND c.review_status = 'PENDING_REVIEW'"

    /**
     * Open photo reports per photo (D-06): a Phase 22 photo report (`photo_id` set) still OPEN or IN_REVIEW. RESOLVED reports
     * are not counted. Reuses `idx_reports_photo (photo_type, photo_id)`.
     */
    private const val OPEN_COUNTS =
        "oc AS (SELECT r.photo_type AS photo_type, r.photo_id AS photo_id, COUNT(*) AS open_count FROM reports r " +
            "WHERE r.photo_id IS NOT NULL AND r.status IN ('OPEN', 'IN_REVIEW') GROUP BY r.photo_type, r.photo_id)"

    private const val OUTER_SELECT =
        "SELECT g.photo_type, g.photo_id, g.owner_id, up.display_name AS owner_display_name, g.cat_id, g.cat_name, " +
            "g.s3_key, g.thumbnail_s3_key, g.medium_s3_key, g.created_at, g.open_count " +
            "FROM (SELECT q.*, COALESCE(oc.open_count, 0) AS open_count FROM q " +
            "LEFT JOIN oc ON oc.photo_type = q.photo_type AND oc.photo_id = q.photo_id) g " +
            "LEFT JOIN user_profiles up ON up.user_id = g.owner_id"

    /**
     * Row-value keyset over (-open_count, created_at, photo_type, photo_id): a row-value comparison needs one direction, so
     * the open count is negated and every column compares ascending. Each parameter is cast so its type never depends on
     * inference.
     */
    private const val CURSOR_WHERE =
        " WHERE (-g.open_count, g.created_at, g.photo_type, g.photo_id) > (" +
            "CAST(:cNegOpen AS bigint), " +
            "CAST(:cAt AS timestamptz), " +
            "CAST(:cType AS varchar), " +
            "CAST(:cId AS uuid))"

    /** D-05: reported photos first, then oldest first, then type and id so the order is total and stable. */
    private const val ORDER_BY = " ORDER BY g.open_count DESC, g.created_at ASC, g.photo_type ASC, g.photo_id ASC"

    private const val ALL_CTE = "WITH q AS ($USER_BRANCH UNION ALL $CAT_BRANCH), $OPEN_COUNTS "

    private val PLAIN = ALL_CTE + OUTER_SELECT + ORDER_BY
    private val WITH_CURSOR = ALL_CTE + OUTER_SELECT + CURSOR_WHERE + ORDER_BY

    /** One of two constant statements. Bound parameters when [withCursor]: `:cNegOpen`, `:cAt`, `:cType`, `:cId`. */
    fun list(withCursor: Boolean): String = if (withCursor) WITH_CURSOR else PLAIN
}
