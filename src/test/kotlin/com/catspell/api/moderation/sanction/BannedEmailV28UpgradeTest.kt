package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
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
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * V27 to V28 upgrade safety (WR-02, WR-03, T-20-55). Plain JUnit, no Spring context: each case creates a private database,
 * migrates it to V27 with the Flyway API, seeds rows the way a hand-seeded production database could hold them, then migrates
 * to the latest version. Proves no denylist row is lost, an unowned legacy row becomes permanent under the all-zero owner, and
 * that a database holding two open BAN rows for one user refuses the unique index instead of silently picking one.
 */
class BannedEmailV28UpgradeTest {

    private val zeroUuid = UUID(0L, 0L)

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

    private fun Connection.insertAdmin(): UUID {
        val id = UUID.randomUUID()
        prepareStatement("INSERT INTO admins (id, email, password_hash) VALUES (?, ?, 'hash')").use {
            it.setObject(1, id)
            it.setString(2, "op-$id@example.com")
            it.executeUpdate()
        }
        return id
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

    private fun Connection.insertSanction(
        userId: UUID,
        adminId: UUID,
        type: String,
        endsAt: Instant? = null,
        liftedAt: Instant? = null
    ): UUID {
        val id = UUID.randomUUID()
        prepareStatement(
            """
            INSERT INTO user_sanctions (id, user_id, type, reason_code, starts_at, ends_at, lifted_at, created_by_admin_id)
            VALUES (?, ?, ?, 'SPAM', ?, ?, ?, ?)
            """.trimIndent()
        ).use {
            it.setObject(1, id)
            it.setObject(2, userId)
            it.setString(3, type)
            it.setTimestamp(4, Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS)))
            it.setTimestamp(5, endsAt?.let { t -> Timestamp.from(t) })
            it.setTimestamp(6, liftedAt?.let { t -> Timestamp.from(t) })
            it.setObject(7, adminId)
            it.executeUpdate()
        }
        return id
    }

    private fun Connection.insertBanned(hash: String, userId: UUID?, sanctionId: UUID?) {
        prepareStatement(
            "INSERT INTO banned_emails (email_hash, source_user_id, source_sanction_id, created_at) VALUES (?, ?, ?, NOW())"
        ).use {
            it.setString(1, hash)
            it.setObject(2, userId)
            it.setObject(3, sanctionId)
            it.executeUpdate()
        }
    }

    private fun Connection.scalarInt(sql: String): Int =
        createStatement().use { st -> st.executeQuery(sql).use { rs -> rs.next(); rs.getInt(1) } }

    private fun Connection.strings(sql: String): List<String> =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                buildList { while (rs.next()) add(rs.getString(1)) }
            }
        }

    @Test
    fun `a V27 database holding sanction history and denylist rows upgrades to V28 without losing a row`() {
        val url = newDatabase("banned_email_v28_upgrade_test")
        flyway(url, "27").migrate()

        val hashA = "a".repeat(64)
        val hashB = "b".repeat(64)
        val hashLegacy = "c".repeat(64)
        val userA = UUID.randomUUID()
        val userB = UUID.randomUUID()
        val sanctionA = UUID.randomUUID()
        val sanctionB = UUID.randomUUID()
        val sanctionRows: Int

        connect(url).use { conn ->
            val admin = conn.insertAdmin()
            val first = conn.insertUser()
            val second = conn.insertUser()
            conn.insertSanction(first, admin, "BAN", liftedAt = Instant.now().minus(2, ChronoUnit.HOURS))
            conn.insertSanction(first, admin, "BAN")
            conn.insertSanction(second, admin, "SUSPENSION", endsAt = Instant.now().plus(1, ChronoUnit.DAYS))
            sanctionRows = conn.scalarInt("SELECT COUNT(*) FROM user_sanctions")
            conn.insertBanned(hashA, userA, sanctionA)
            conn.insertBanned(hashB, userB, sanctionB)
            conn.insertBanned(hashLegacy, null, null)
        }

        flyway(url, "latest").migrate()

        connect(url).use { conn ->
            assertEquals(3, conn.scalarInt("SELECT COUNT(*) FROM banned_emails"), "no denylist row may be lost")
            assertEquals(1, conn.scalarInt("SELECT COUNT(*) FROM banned_emails WHERE email_hash = '$hashA' AND source_user_id = '$userA' AND source_sanction_id = '$sanctionA'"))
            assertEquals(1, conn.scalarInt("SELECT COUNT(*) FROM banned_emails WHERE email_hash = '$hashB' AND source_user_id = '$userB' AND source_sanction_id = '$sanctionB'"))
            assertEquals(
                1,
                conn.scalarInt(
                    "SELECT COUNT(*) FROM banned_emails WHERE email_hash = '$hashLegacy' AND source_user_id IS NULL " +
                        "AND source_sanction_id = '$zeroUuid'"
                ),
                "an unowned legacy row is backfilled with the all-zero owner so no lift can release it"
            )

            assertEquals(
                listOf("email_hash", "source_sanction_id"),
                conn.strings(
                    """
                    SELECT kcu.column_name FROM information_schema.table_constraints tc
                    JOIN information_schema.key_column_usage kcu
                      ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema
                    WHERE tc.table_name = 'banned_emails' AND tc.constraint_type = 'PRIMARY KEY'
                    ORDER BY kcu.ordinal_position
                    """.trimIndent()
                )
            )

            val secondOwner = UUID.randomUUID()
            conn.insertBanned(hashA, null, secondOwner)
            assertEquals(2, conn.scalarInt("SELECT COUNT(*) FROM banned_emails WHERE email_hash = '$hashA'"))
            val conflict = assertThrows(SQLException::class.java) { conn.insertBanned(hashA, null, secondOwner) }
            assertTrue(conflict.message!!.contains("banned_emails_pkey"), "got ${conflict.message}")

            assertNotNull(
                conn.strings("SELECT indexname FROM pg_indexes WHERE indexname = 'uq_user_sanctions_open_ban'").firstOrNull()
            )
            assertEquals(sanctionRows, conn.scalarInt("SELECT COUNT(*) FROM user_sanctions"), "sanction rows are untouched")
        }
    }

    @Test
    fun `a V27 database holding two open BAN rows for one user refuses the upgrade`() {
        val url = newDatabase("banned_email_v28_duplicate_ban_test")
        flyway(url, "27").migrate()

        connect(url).use { conn ->
            val admin = conn.insertAdmin()
            val user = conn.insertUser()
            conn.insertSanction(user, admin, "BAN")
            conn.insertSanction(user, admin, "BAN")
        }

        assertThrows(FlywayException::class.java) { flyway(url, "latest").migrate() }
    }
}
