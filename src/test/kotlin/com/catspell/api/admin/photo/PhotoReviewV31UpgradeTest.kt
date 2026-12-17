package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * V30 to V31 upgrade safety (PHOTO-02, ADM-02, D-03). Plain JUnit, no Spring context: each case creates a private database,
 * migrates it to V30 with the Flyway API, seeds photo rows with the pre-V31 column list only (the way production rows exist),
 * then migrates to the latest version. The default test profile builds the schema from the entities, so only this test proves
 * the column default backfill, the CHECKs, the foreign keys and the partial indexes of the real migration.
 */
class PhotoReviewV31UpgradeTest {

    private val tables = listOf("user_photos", "cat_photos")

    private fun newDatabase(name: String): String {
        val base = BaseIntegrationTest.postgres
        DriverManager.getConnection(base.jdbcUrl, base.username, base.password).use { conn ->
            conn.createStatement().use { st ->
                st.execute("DROP DATABASE IF EXISTS $name")
                st.execute("CREATE DATABASE $name")
            }
        }
        return base.jdbcUrl.replaceFirst("/${base.databaseName}", "/$name")
    }

    private fun flyway(url: String, target: String): Flyway {
        val base = BaseIntegrationTest.postgres
        return Flyway.configure()
            .dataSource(url, base.username, base.password)
            .locations("classpath:db/migration")
            .target(target)
            .load()
    }

    private fun connect(url: String): Connection {
        val base = BaseIntegrationTest.postgres
        return DriverManager.getConnection(url, base.username, base.password)
    }

    private fun Connection.insertUser(): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now())
        prepareStatement(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, 'hash', ?, ?)"
        ).use {
            it.setObject(1, id)
            it.setString(2, "u-$id@example.com")
            it.setTimestamp(3, now)
            it.setTimestamp(4, now)
            it.executeUpdate()
        }
        return id
    }

    private fun Connection.insertCat(userId: UUID): UUID {
        val id = UUID.randomUUID()
        prepareStatement("INSERT INTO cat_profiles (id, user_id, name, age, age_unit) VALUES (?, ?, 'Miso', 2, 'YEARS')").use {
            it.setObject(1, id)
            it.setObject(2, userId)
            it.executeUpdate()
        }
        return id
    }

    private fun Connection.insertAdmin(): UUID {
        val id = UUID.randomUUID()
        prepareStatement("INSERT INTO admins (id, email, password_hash) VALUES (?, ?, 'hash')").use {
            it.setObject(1, id)
            it.setString(2, "op-$id@example.com")
            it.executeUpdate()
        }
        return id
    }

    private fun ownerColumn(table: String) = if (table == "user_photos") "user_id" else "cat_profile_id"

    /** The pre-V31 column list only: what a photo row written before this migration looks like. */
    private fun Connection.insertLegacyPhoto(table: String, ownerId: UUID, status: String, removed: Boolean = false): UUID {
        val id = UUID.randomUUID()
        val removedAt = if (removed) ", removed_at" else ""
        val removedValue = if (removed) ", NOW()" else ""
        prepareStatement(
            "INSERT INTO $table (id, ${ownerColumn(table)}, s3_key, display_order, content_type, file_size_bytes, status$removedAt) " +
                "VALUES (?, ?, ?, 0, 'image/jpeg', 1024, ?$removedValue)"
        ).use {
            it.setObject(1, id)
            it.setObject(2, ownerId)
            it.setString(3, "legacy/$id.jpg")
            it.setString(4, status)
            it.executeUpdate()
        }
        return id
    }

    /** A V31-shaped insert with the review columns spelled out, used to probe the CHECKs. */
    private fun Connection.insertReviewPhoto(
        table: String,
        ownerId: UUID,
        reviewStatus: String,
        reviewedAt: Instant? = null,
        reviewedBy: UUID? = null
    ): UUID {
        val id = UUID.randomUUID()
        prepareStatement(
            "INSERT INTO $table (id, ${ownerColumn(table)}, s3_key, display_order, content_type, file_size_bytes, status, " +
                "review_status, reviewed_at, reviewed_by_admin_id) VALUES (?, ?, ?, 0, 'image/jpeg', 1024, 'ACTIVE', ?, ?, ?)"
        ).use {
            it.setObject(1, id)
            it.setObject(2, ownerId)
            it.setString(3, "probe/$id.jpg")
            it.setString(4, reviewStatus)
            it.setTimestamp(5, reviewedAt?.let { t -> Timestamp.from(t) })
            it.setObject(6, reviewedBy)
            it.executeUpdate()
        }
        return id
    }

    private fun Connection.scalarString(sql: String): String? =
        createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } }

    private fun Connection.scalarInt(sql: String): Int = scalarString(sql)!!.toInt()

    private fun Connection.strings(sql: String): List<String> =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }

    private fun upgraded(name: String): String {
        val url = newDatabase(name)
        flyway(url, "30").migrate()
        return url
    }

    private fun Connection.ownerFor(table: String): UUID {
        val user = insertUser()
        return if (table == "user_photos") user else insertCat(user)
    }

    @Test
    fun `every legacy photo of both tables reads APPROVED with no reviewer and nothing is lost`() {
        val url = upgraded("photo_review_v31_legacy_test")
        val seeded = connect(url).use { conn ->
            tables.associateWith { table ->
                val owner = conn.ownerFor(table)
                listOf(
                    conn.insertLegacyPhoto(table, owner, "PENDING"),
                    conn.insertLegacyPhoto(table, owner, "ACTIVE"),
                    conn.insertLegacyPhoto(table, owner, "ACTIVE"),
                    conn.insertLegacyPhoto(table, owner, "REMOVED", removed = true)
                )
            }
        }

        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            tables.forEach { table ->
                val ids = seeded.getValue(table)
                assertEquals(ids.size, conn.scalarInt("SELECT COUNT(*) FROM $table"), "no $table row may be lost")
                ids.forEach { id ->
                    assertEquals(
                        1,
                        conn.scalarInt(
                            "SELECT COUNT(*) FROM $table WHERE id = '$id' AND review_status = 'APPROVED' " +
                                "AND reviewed_at IS NULL AND reviewed_by_admin_id IS NULL"
                        ),
                        "legacy $table row $id must read APPROVED with null reviewer columns"
                    )
                }
                assertEquals(1, conn.scalarInt("SELECT COUNT(*) FROM $table WHERE status = 'REMOVED'"), "REMOVED stays REMOVED")
                assertEquals(1, conn.scalarInt("SELECT COUNT(*) FROM $table WHERE status = 'PENDING'"), "PENDING stays PENDING")
                assertEquals(2, conn.scalarInt("SELECT COUNT(*) FROM $table WHERE status = 'ACTIVE'"), "ACTIVE stays ACTIVE")
            }
        }
    }

    @Test
    fun `the queue starts empty because no legacy photo is PENDING_REVIEW`() {
        val url = upgraded("photo_review_v31_empty_test")
        connect(url).use { conn ->
            tables.forEach { table ->
                val owner = conn.ownerFor(table)
                conn.insertLegacyPhoto(table, owner, "ACTIVE")
                conn.insertLegacyPhoto(table, owner, "PENDING")
            }
        }

        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            tables.forEach { table ->
                assertEquals(0, conn.scalarInt("SELECT COUNT(*) FROM $table WHERE review_status = 'PENDING_REVIEW'"))
                assertEquals(
                    0,
                    conn.scalarInt("SELECT COUNT(*) FROM $table WHERE status = 'ACTIVE' AND review_status = 'PENDING_REVIEW'"),
                    "the review queue of $table must be empty right after the upgrade"
                )
            }
        }
    }

    @Test
    fun `the review CHECKs reject reviewer fields on PENDING_REVIEW and unknown states and accept consistent rows`() {
        val url = upgraded("photo_review_v31_check_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            val admin = conn.insertAdmin()
            val now = Instant.now()
            mapOf("user_photos" to "chk_user_photos_review", "cat_photos" to "chk_cat_photos_review").forEach { (table, check) ->
                val owner = conn.ownerFor(table)

                val withTime = assertThrows(SQLException::class.java) {
                    conn.insertReviewPhoto(table, owner, "PENDING_REVIEW", reviewedAt = now)
                }
                assertTrue(withTime.message!!.contains(check), "got ${withTime.message}")

                val withAdmin = assertThrows(SQLException::class.java) {
                    conn.insertReviewPhoto(table, owner, "PENDING_REVIEW", reviewedBy = admin)
                }
                assertTrue(withAdmin.message!!.contains(check), "got ${withAdmin.message}")

                val unknown = assertThrows(SQLException::class.java) {
                    conn.insertReviewPhoto(table, owner, "REJECTED")
                }
                assertTrue(unknown.message!!.contains(check), "got ${unknown.message}")

                // Positive controls: consistent shapes are accepted.
                conn.insertReviewPhoto(table, owner, "PENDING_REVIEW")
                conn.insertReviewPhoto(table, owner, "APPROVED", reviewedAt = now, reviewedBy = admin)
                conn.insertReviewPhoto(table, owner, "APPROVED")
            }
        }
    }

    @Test
    fun `both partial queue indexes exist`() {
        val url = upgraded("photo_review_v31_index_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            listOf("idx_user_photos_review_pending", "idx_cat_photos_review_pending").forEach { name ->
                val def = conn.scalarString("SELECT indexdef FROM pg_indexes WHERE indexname = '$name'")
                assertNotNull(def, "$name must exist")
                assertTrue(def!!.contains("WHERE"), "$name must be partial but was $def")
                assertTrue(def.contains("PENDING_REVIEW"), "$name must target PENDING_REVIEW but was $def")
            }
        }
    }

    @Test
    fun `exactly one foreign key guards reviewed_by_admin_id on each table and it references admins`() {
        val url = upgraded("photo_review_v31_fk_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            tables.forEach { table ->
                val referenced = conn.strings(
                    """
                    SELECT c.confrelid::regclass::text FROM pg_constraint c
                    JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
                    WHERE c.conrelid = '$table'::regclass AND c.contype = 'f' AND a.attname = 'reviewed_by_admin_id'
                    """.trimIndent()
                )
                assertEquals(listOf("admins"), referenced, "$table.reviewed_by_admin_id: one FK referencing admins")
            }
        }
    }

    @Test
    fun `a photo inserted after the upgrade without naming review_status reads APPROVED`() {
        val url = upgraded("photo_review_v31_default_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            tables.forEach { table ->
                val owner = conn.ownerFor(table)
                val id = conn.insertLegacyPhoto(table, owner, "ACTIVE")
                assertEquals("APPROVED", conn.scalarString("SELECT review_status FROM $table WHERE id = '$id'"))
            }
        }
    }
}
