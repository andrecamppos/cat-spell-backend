package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.model.UserWarningRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Proves the V29 schema (SANC-07, D-06, D-13): boots with Flyway ENABLED and Hibernate ddl-auto=validate so the real V29
 * DDL runs against a pristine PostgreSQL database and the UserWarning entity is validated against it. The default test
 * profile builds the schema with Hibernate create-drop (no foreign keys, no partial index), so this private-database test
 * is the only proof the migration itself is valid. It does NOT extend BaseIntegrationTest, which truncates every public
 * table between tests; each test uses unique values and never asserts global row counts.
 */
@SpringBootTest
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    ]
)
class ModerationV29MigrationTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var userWarningRepository: UserWarningRepository

    companion object {
        private const val MIGRATION_DB = "moderation_v29_migration_test"

        @JvmStatic
        @DynamicPropertySource
        fun migrationDatasource(registry: DynamicPropertyRegistry) {
            val base = BaseIntegrationTest.postgres
            DriverManager.getConnection(base.jdbcUrl, base.username, base.password).use { conn ->
                conn.createStatement().use { st ->
                    st.execute("DROP DATABASE IF EXISTS $MIGRATION_DB")
                    st.execute("CREATE DATABASE $MIGRATION_DB")
                }
            }
            val migrationUrl = base.jdbcUrl.replaceFirst("/${base.databaseName}", "/$MIGRATION_DB")
            registry.add("spring.datasource.url") { migrationUrl }
            registry.add("spring.datasource.username", base::getUsername)
            registry.add("spring.datasource.password", base::getPassword)
            registry.add("storage.s3.endpoint") {
                "http://${BaseIntegrationTest.minio.host}:${BaseIntegrationTest.minio.getMappedPort(9000)}"
            }
            registry.add("storage.s3.access-key") { "catspell" }
            registry.add("storage.s3.secret-key") { "catspell123" }
        }
    }

    private fun insertAdmin(): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO admins (id, email, password_hash) VALUES (?, ?, ?)",
            id, "op-${UUID.randomUUID()}@example.com", "hash"
        )
        return id
    }

    private fun insertUser(): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now())
        jdbcTemplate.update(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "u-${UUID.randomUUID()}@example.com", "hash", now, now
        )
        return id
    }

    private fun insertReport(reporter: UUID, reported: UUID): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO reports (id, reporter_id, reported_id, category, details) VALUES (?, ?, ?, 'SPAM', 'details')",
            id, reporter, reported
        )
        return id
    }

    private fun insertWarning(userId: UUID, adminId: UUID, reportId: UUID? = null): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO user_warnings (id, user_id, admin_id, reason_code, reason_text, report_id) VALUES (?, ?, ?, 'SPAM', 'text', ?)",
            id, userId, adminId, reportId
        )
        return id
    }

    private fun nullable(table: String, column: String): String? =
        jdbcTemplate.queryForList(
            "SELECT is_nullable FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
            String::class.java, table, column
        ).singleOrNull()

    @Test
    fun `context boots with V29 applied and the warning entity validated`() {
        assertNotNull(userWarningRepository)
        val tables = jdbcTemplate.queryForList(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'user_warnings'",
            String::class.java
        )
        assertEquals(listOf("user_warnings"), tables)
    }

    @Test
    fun `user_warnings has the seven columns with the expected nullability`() {
        val columns = jdbcTemplate.queryForList(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'user_warnings'",
            String::class.java
        )
        assertEquals(
            setOf("id", "user_id", "admin_id", "reason_code", "reason_text", "report_id", "created_at"),
            columns.toSet()
        )
        assertEquals("NO", nullable("user_warnings", "reason_text"))
        assertEquals("NO", nullable("user_warnings", "created_at"))
        assertEquals("NO", nullable("user_warnings", "user_id"))
        assertEquals("NO", nullable("user_warnings", "admin_id"))
        assertEquals("YES", nullable("user_warnings", "report_id"))
    }

    @Test
    fun `a warning naming an unknown admin or an unknown user is rejected`() {
        val admin = insertAdmin()
        val user = insertUser()

        assertThrows(DataIntegrityViolationException::class.java) { insertWarning(user, UUID.randomUUID()) }
        assertThrows(DataIntegrityViolationException::class.java) { insertWarning(UUID.randomUUID(), admin) }
        insertWarning(user, admin)
    }

    @Test
    fun `deleting a warned user fails because user_id has no cascade`() {
        val admin = insertAdmin()
        val user = insertUser()
        insertWarning(user, admin)

        assertThrows(DataIntegrityViolationException::class.java) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", user)
        }
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Int::class.java, user))
    }

    @Test
    fun `deleting the referenced report clears report_id instead of failing`() {
        val admin = insertAdmin()
        val user = insertUser()
        val reporter = insertUser()
        val report = insertReport(reporter, user)
        val warning = insertWarning(user, admin, report)

        jdbcTemplate.update("DELETE FROM reports WHERE id = ?", report)

        val reportId = jdbcTemplate.queryForList("SELECT report_id FROM user_warnings WHERE id = ?", UUID::class.java, warning)
        assertEquals(1, reportId.size, "the warning row must survive the report delete")
        assertNull(reportId.single())
    }

    @Test
    fun `the five removal columns exist and are nullable on both photo tables`() {
        listOf("user_photos", "cat_photos").forEach { table ->
            listOf("removed_at", "removed_by_admin_id", "removal_reason_code", "removal_reason", "quarantine_state").forEach { column ->
                assertEquals("YES", nullable(table, column), "$table.$column must exist and be nullable")
            }
        }
    }

    @Test
    fun `both quarantine_pending indexes are partial on PENDING`() {
        listOf("idx_user_photos_quarantine_pending", "idx_cat_photos_quarantine_pending").forEach { name ->
            val def = jdbcTemplate.queryForList("SELECT indexdef FROM pg_indexes WHERE indexname = ?", String::class.java, name)
                .singleOrNull()
            assertNotNull(def, "$name must exist")
            assertTrue(def!!.contains("(removed_at)"), "$name must be on removed_at but was $def")
            assertTrue(def.contains("WHERE") && def.contains("quarantine_state"), "$name must be partial on quarantine_state but was $def")
            assertTrue(def.contains("'PENDING'::"), "$name predicate must be PENDING but was $def")
        }
    }

    @Test
    fun `truncate of user_warnings succeeds because no guard exists on it`() {
        jdbcTemplate.execute("TRUNCATE TABLE user_warnings")
    }
}
