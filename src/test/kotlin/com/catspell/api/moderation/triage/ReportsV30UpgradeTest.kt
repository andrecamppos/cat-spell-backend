package com.catspell.api.moderation.triage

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
 * V29 to V30 upgrade safety (ADM-03 legacy rows, D-02, D-15). Plain JUnit, no Spring context: each case creates a private
 * database, migrates it to V29 with the Flyway API, seeds `reports` rows with the V21 column list only (the way production
 * rows exist), then migrates to the latest version. The default test profile builds the schema from the entities, so only
 * this test proves the column default, the CHECKs, the foreign key actions and the indexes of the real migration.
 */
class ReportsV30UpgradeTest {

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

    private fun Connection.insertAdmin(): UUID {
        val id = UUID.randomUUID()
        prepareStatement("INSERT INTO admins (id, email, password_hash) VALUES (?, ?, 'hash')").use {
            it.setObject(1, id)
            it.setString(2, "op-$id@example.com")
            it.executeUpdate()
        }
        return id
    }

    /** The V21 column list only: what a row written before V30 looks like. */
    private fun Connection.insertLegacyReport(reporter: UUID, reported: UUID): UUID {
        val id = UUID.randomUUID()
        prepareStatement(
            "INSERT INTO reports (id, reporter_id, reported_id, category, details) VALUES (?, ?, ?, 'SPAM', 'details')"
        ).use {
            it.setObject(1, id)
            it.setObject(2, reporter)
            it.setObject(3, reported)
            it.executeUpdate()
        }
        return id
    }

    /** A V30-shaped insert with the state columns spelled out, used to probe the CHECKs. */
    private fun Connection.insertReport(
        reporter: UUID?,
        reported: UUID,
        status: String,
        claimedBy: UUID? = null,
        claimedAt: Instant? = null,
        photoType: String? = null,
        photoId: UUID? = null
    ): UUID {
        val id = UUID.randomUUID()
        prepareStatement(
            """
            INSERT INTO reports (id, reporter_id, reported_id, category, details, status, claimed_by_admin_id, claimed_at,
                                 photo_type, photo_id)
            VALUES (?, ?, ?, 'SPAM', 'details', ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use {
            it.setObject(1, id)
            it.setObject(2, reporter)
            it.setObject(3, reported)
            it.setString(4, status)
            it.setObject(5, claimedBy)
            it.setTimestamp(6, claimedAt?.let { t -> Timestamp.from(t) })
            it.setString(7, photoType)
            it.setObject(8, photoId)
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
        flyway(url, "29").migrate()
        return url
    }

    @Test
    fun `legacy reports read OPEN with no claim outcome or photo after the upgrade`() {
        val url = upgraded("reports_v30_upgrade_test")
        val ids = connect(url).use { conn ->
            val first = conn.insertLegacyReport(conn.insertUser(), conn.insertUser())
            val second = conn.insertLegacyReport(conn.insertUser(), conn.insertUser())
            listOf(first, second)
        }

        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            assertEquals(2, conn.scalarInt("SELECT COUNT(*) FROM reports"), "no report may be lost")
            ids.forEach { id ->
                assertEquals(
                    1,
                    conn.scalarInt(
                        "SELECT COUNT(*) FROM reports WHERE id = '$id' AND status = 'OPEN' AND claimed_by_admin_id IS NULL " +
                            "AND claimed_at IS NULL AND outcome IS NULL AND outcome_ref_id IS NULL AND resolved_at IS NULL " +
                            "AND resolved_by_admin_id IS NULL AND resolution_reason IS NULL AND photo_type IS NULL " +
                            "AND photo_id IS NULL"
                    ),
                    "legacy report $id must read OPEN with null claim, outcome and photo columns"
                )
            }
        }
    }

    @Test
    fun `the state and status and photo CHECKs reject inconsistent rows`() {
        val url = upgraded("reports_v30_check_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            val reporter = conn.insertUser()
            val reported = conn.insertUser()
            val admin = conn.insertAdmin()
            val now = Instant.now()

            val inReviewNoClaimer = assertThrows(SQLException::class.java) {
                conn.insertReport(reporter, reported, "IN_REVIEW")
            }
            assertTrue(inReviewNoClaimer.message!!.contains("chk_reports_state"), "got ${inReviewNoClaimer.message}")

            val openWithClaimer = assertThrows(SQLException::class.java) {
                conn.insertReport(reporter, reported, "OPEN", claimedBy = admin, claimedAt = now)
            }
            assertTrue(openWithClaimer.message!!.contains("chk_reports_state"), "got ${openWithClaimer.message}")

            assertThrows(SQLException::class.java) { conn.insertReport(reporter, reported, "ESCALATED") }

            val photoWithoutId = assertThrows(SQLException::class.java) {
                conn.insertReport(reporter, reported, "OPEN", photoType = "USER")
            }
            assertTrue(photoWithoutId.message!!.contains("chk_reports_photo_ref"), "got ${photoWithoutId.message}")

            // Positive controls: the same shapes with consistent columns are accepted.
            conn.insertReport(reporter, reported, "OPEN")
            conn.insertReport(reporter, reported, "IN_REVIEW", claimedBy = admin, claimedAt = now)
            conn.insertReport(reporter, reported, "OPEN", photoType = "CAT", photoId = UUID.randomUUID())
        }
    }

    @Test
    fun `deleting the reporter keeps the report with a null reporter and deleting the reported user deletes it`() {
        val url = upgraded("reports_v30_delete_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            val reporter = conn.insertUser()
            val reported = conn.insertUser()
            val kept = conn.insertReport(reporter, reported, "OPEN")

            conn.createStatement().use { it.executeUpdate("DELETE FROM users WHERE id = '$reporter'") }
            assertEquals(
                1,
                conn.scalarInt("SELECT COUNT(*) FROM reports WHERE id = '$kept' AND reporter_id IS NULL"),
                "the report survives and reads reporter = null (D-15)"
            )

            conn.createStatement().use { it.executeUpdate("DELETE FROM users WHERE id = '$reported'") }
            assertEquals(0, conn.scalarInt("SELECT COUNT(*) FROM reports WHERE id = '$kept'"), "deleting the reported user cascades")

            val self = conn.insertUser()
            val selfReport = assertThrows(SQLException::class.java) { conn.insertReport(self, self, "OPEN") }
            assertTrue(selfReport.message!!.contains("chk_reports_no_self"), "got ${selfReport.message}")
        }
    }

    @Test
    fun `exactly one foreign key guards each user column with the expected delete action`() {
        val url = upgraded("reports_v30_fk_test")
        flyway(url, "latest").migrate()

        fun deleteActions(conn: Connection, column: String): List<String> = conn.strings(
            """
            SELECT c.confdeltype::text FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
            WHERE c.conrelid = 'reports'::regclass AND c.contype = 'f' AND a.attname = '$column'
            """.trimIndent()
        )

        connect(url).use { conn ->
            assertEquals(listOf("n"), deleteActions(conn, "reporter_id"), "reporter_id: one FK, ON DELETE SET NULL")
            assertEquals(listOf("c"), deleteActions(conn, "reported_id"), "reported_id: one FK, ON DELETE CASCADE")
            assertEquals("YES", conn.scalarString("SELECT is_nullable FROM information_schema.columns WHERE table_name = 'reports' AND column_name = 'reporter_id'"))
        }
    }

    @Test
    fun `both new indexes exist and the photo index is partial`() {
        val url = upgraded("reports_v30_index_test")
        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            assertNotNull(conn.scalarString("SELECT indexname FROM pg_indexes WHERE indexname = 'idx_reports_reported_status'"))
            val photo = conn.scalarString("SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_reports_photo'")
            assertNotNull(photo)
            assertTrue(photo!!.contains("WHERE"), "the photo index must be partial but was $photo")
        }
    }
}
