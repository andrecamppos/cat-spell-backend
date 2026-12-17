package com.catspell.api.moderation.admin

import org.springframework.jdbc.core.JdbcTemplate
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.S3Exception
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Database and storage fixtures shared by the Phase 21 photo moderation tests (removal, quarantine, read paths). A plain
 * per-test helper, not a Spring bean: build one in `@BeforeEach` from the autowired [JdbcTemplate] and [S3Client].
 *
 * The `seed*` methods insert photo rows directly (every NOT NULL column is supplied: the create-drop test schema has no
 * database defaults) in any status and upload no object, so they suit state and rejection tests. For tests that need real
 * stored objects, create the photo through the public upload flow and read it back with `latest*Photo`.
 *
 * Review state (Phase 23): [seedUserPhoto] and [seedCatPhoto] also take `reviewStatus` (default APPROVED, like every row that
 * predates the review queue), `reviewedAt`, `reviewedByAdminId` and `createdAt`, so queue tests can seed PENDING_REVIEW rows
 * and control `created_at` for ordering and tie tests. The defaults reproduce the earlier behaviour for existing callers.
 */
class ModerationTestSupport(
    private val jdbcTemplate: JdbcTemplate,
    private val s3Client: S3Client
) {

    /** A photo row and its storage keys; the rendition keys are null when the row has none. */
    data class SeededPhoto(val id: UUID, val s3Key: String, val thumbnailKey: String?, val mediumKey: String?)

    /**
     * Inserts one `user_photos` row with unique storage keys and returns it. No object is uploaded. [removedAt] and
     * [quarantineState] seed a REMOVED row without going through the admin route; [withMediumKey] false leaves the medium key null.
     */
    fun seedUserPhoto(
        userId: UUID,
        status: String = "ACTIVE",
        displayOrder: Int = 0,
        removedAt: Instant? = null,
        quarantineState: String? = null,
        withMediumKey: Boolean = true,
        reviewStatus: String = "APPROVED",
        reviewedAt: Instant? = null,
        reviewedByAdminId: UUID? = null,
        createdAt: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    ): SeededPhoto =
        seed(
            "user_photos", "user_id", userId, "photos/$userId", status, displayOrder, removedAt, quarantineState, withMediumKey,
            reviewStatus, reviewedAt, reviewedByAdminId, createdAt
        )

    /** Inserts one `cat_photos` row with unique storage keys and returns it. No object is uploaded. See [seedUserPhoto]. */
    fun seedCatPhoto(
        catId: UUID,
        status: String = "ACTIVE",
        displayOrder: Int = 0,
        removedAt: Instant? = null,
        quarantineState: String? = null,
        withMediumKey: Boolean = true,
        reviewStatus: String = "APPROVED",
        reviewedAt: Instant? = null,
        reviewedByAdminId: UUID? = null,
        createdAt: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    ): SeededPhoto =
        seed(
            "cat_photos", "cat_profile_id", catId, "cats/$catId", status, displayOrder, removedAt, quarantineState, withMediumKey,
            reviewStatus, reviewedAt, reviewedByAdminId, createdAt
        )

    @Suppress("LongParameterList")
    private fun seed(
        table: String,
        ownerColumn: String,
        ownerId: UUID,
        prefix: String,
        status: String,
        order: Int,
        removedAt: Instant?,
        quarantineState: String?,
        withMediumKey: Boolean,
        reviewStatus: String,
        reviewedAt: Instant?,
        reviewedByAdminId: UUID?,
        createdAt: Instant
    ): SeededPhoto {
        val id = UUID.randomUUID()
        val photo = SeededPhoto(
            id, "$prefix/$id.jpg", "thumbnails/$ownerId/$id.jpg", if (withMediumKey) "medium/$ownerId/$id.jpg" else null
        )
        jdbcTemplate.update(
            "INSERT INTO $table (id, $ownerColumn, s3_key, thumbnail_s3_key, medium_s3_key, display_order, content_type, " +
                "file_size_bytes, status, created_at, removed_at, quarantine_state, review_status, reviewed_at, " +
                "reviewed_by_admin_id) " +
                "VALUES (?, ?, ?, ?, ?, ?, 'image/jpeg', 1024, ?, ?, ?, ?, ?, ?, ?)",
            id, ownerId, photo.s3Key, photo.thumbnailKey, photo.mediumKey, order, status,
            Timestamp.from(createdAt),
            removedAt?.let { Timestamp.from(it) }, quarantineState,
            reviewStatus, reviewedAt?.let { Timestamp.from(it) }, reviewedByAdminId
        )
        return photo
    }

    /** The newest user photo of [userId], typically one created through `SanctionTestSupport.addUserPhoto`. */
    fun latestUserPhoto(userId: UUID): SeededPhoto = latest("user_photos", "user_id", userId)

    /** The newest cat photo of [catId], typically one created through `SanctionTestSupport.addCatPhoto`. */
    fun latestCatPhoto(catId: UUID): SeededPhoto = latest("cat_photos", "cat_profile_id", catId)

    private fun latest(table: String, ownerColumn: String, ownerId: UUID): SeededPhoto {
        val row = jdbcTemplate.queryForMap(
            "SELECT id, s3_key, thumbnail_s3_key, medium_s3_key FROM $table WHERE $ownerColumn = ? " +
                "ORDER BY created_at DESC, id DESC LIMIT 1",
            ownerId
        )
        return SeededPhoto(
            UUID.fromString(row["id"].toString()),
            row["s3_key"] as String,
            row["thumbnail_s3_key"] as String?,
            row["medium_s3_key"] as String?
        )
    }

    /** Every column of one photo row, for before and after comparisons. */
    fun photoRow(table: String, id: UUID): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM $table WHERE id = ?", id)

    /** Audit rows of one action, oldest first. */
    fun auditRows(action: String): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id", action)

    /** True when [key] exists in [bucket]; a not-found answer is false, any other failure is thrown. */
    fun objectExists(bucket: String, key: String): Boolean =
        try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
            true
        } catch (_: NoSuchKeyException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == 404) false else throw e
        }
}
