package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditLog
import com.catspell.api.admin.audit.AdminAuditLogRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID

/**
 * Proves the V26 schema (ADM-01, ADM-12): boots with Flyway ENABLED and Hibernate ddl-auto=validate so the
 * real V26 DDL (including the append-only triggers) runs against a pristine PostgreSQL database and every
 * admin entity is validated against it. Mirrors InviteMigrationTest: it does NOT extend BaseIntegrationTest
 * because that base truncates every public table between tests, which the audit triggers would reject, and
 * because the default test profile disables Flyway and builds the schema with Hibernate create-drop (no
 * triggers). A private database on the shared container keeps the shared `catspell` database untouched.
 *
 * The audit table can never be emptied here, so isolation relies on the private database being dropped and
 * recreated at the start of every run; each test uses unique values and never asserts global row counts.
 */
@SpringBootTest
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    ]
)
class AdminAuditMigrationTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var auditLogRepository: AdminAuditLogRepository

    companion object {
        private const val MIGRATION_DB = "admin_audit_migration_test"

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

    private fun insertAdmin(id: UUID = UUID.randomUUID(), email: String = "op-${UUID.randomUUID()}@example.com"): UUID {
        jdbcTemplate.update(
            "INSERT INTO admins (id, email, password_hash) VALUES (?, ?, ?)",
            id, email, "hash"
        )
        return id
    }

    private fun insertAuditRowViaJdbc(actor: UUID?): Long =
        jdbcTemplate.queryForObject(
            """
            INSERT INTO admin_audit_log (actor_admin_id, action, outcome)
            VALUES (?, 'ADMIN_LOGIN_SUCCESS', 'SUCCESS') RETURNING id
            """.trimIndent(),
            Long::class.java, actor
        )!!

    private fun rootMessage(t: Throwable): String {
        var cur: Throwable = t
        while (cur.cause != null && cur.cause !== cur) cur = cur.cause!!
        return cur.message ?: ""
    }

    @Test
    fun `column shape matches the audit and identity decisions`() {
        assertEquals("text", dataType("admin_audit_log", "details"), "details must be TEXT, not jsonb")
        assertEquals("text", dataType("admin_audit_log", "reason"))
        assertEquals("character varying", dataType("admin_audit_log", "ip"), "ip must be VARCHAR, not inet")
        assertEquals(45, maxLength("admin_audit_log", "ip"))
        assertEquals(512, maxLength("admin_audit_log", "user_agent"))
        assertEquals("YES", isNullable("admin_audit_log", "actor_admin_id"))
        assertEquals("YES", isNullable("admin_audit_log", "attempted_email"))
        assertEquals("NO", isNullable("admin_audit_log", "outcome"))
        val roleDefault = jdbcTemplate.queryForObject(
            "SELECT column_default FROM information_schema.columns WHERE table_name = 'admins' AND column_name = 'role'",
            String::class.java
        )
        assertNotNull(roleDefault)
        assertTrue(roleDefault!!.contains("'ADMIN'"), "role must default to 'ADMIN' but was $roleDefault")
        assertEquals("NO", isNullable("admins", "email"))
        assertEquals("YES", isNullable("admins", "totp_secret_enc"))
        assertEquals(1, constraintCount("uq_admin_refresh_tokens_hash"))
    }

    @Test
    fun `admins reject uppercase email, duplicate email and a role other than ADMIN`() {
        assertThrows(DataIntegrityViolationException::class.java) {
            insertAdmin(email = "UPPER-${UUID.randomUUID()}@Example.com")
        }

        val email = "dup-${UUID.randomUUID()}@example.com"
        insertAdmin(email = email)
        val dup = assertThrows(DataIntegrityViolationException::class.java) { insertAdmin(email = email) }
        assertTrue(rootMessage(dup).contains("uq_admins_email"), "expected uq_admins_email, got ${rootMessage(dup)}")

        val badRole = assertThrows(DataIntegrityViolationException::class.java) {
            jdbcTemplate.update(
                "INSERT INTO admins (id, email, password_hash, role) VALUES (?, ?, ?, 'OTHER')",
                UUID.randomUUID(), "role-${UUID.randomUUID()}@example.com", "hash"
            )
        }
        assertTrue(rootMessage(badRole).contains("chk_admins_role"), "got ${rootMessage(badRole)}")
    }

    @Test
    fun `audit row saved through the repository is readable and outcome is constrained`() {
        val actor = insertAdmin()
        val saved = auditLogRepository.save(
            AdminAuditLog(
                occurredAt = Instant.now(),
                actorAdminId = actor,
                action = "ADMIN_LOGIN_SUCCESS",
                outcome = "SUCCESS",
                ip = "203.0.113.7",
                userAgent = "JUnit",
                details = "x".repeat(5000)
            )
        )
        assertNotNull(saved.id)

        val read = auditLogRepository.findById(saved.id!!).orElseThrow()
        assertEquals(actor, read.actorAdminId)
        assertEquals("ADMIN_LOGIN_SUCCESS", read.action)
        assertEquals(5000, read.details!!.length, "details is unbounded TEXT")

        val bad = assertThrows(DataIntegrityViolationException::class.java) {
            jdbcTemplate.update("INSERT INTO admin_audit_log (action, outcome) VALUES ('ADMIN_LOGIN_SUCCESS', 'MAYBE')")
        }
        assertTrue(rootMessage(bad).contains("chk_admin_audit_outcome"), "got ${rootMessage(bad)}")
    }

    @Test
    fun `audit rows reject UPDATE, DELETE and TRUNCATE`() {
        val id = insertAuditRowViaJdbc(null)

        val update = assertThrows(DataAccessException::class.java) {
            jdbcTemplate.update("UPDATE admin_audit_log SET reason = 'tampered' WHERE id = ?", id)
        }
        assertTrue(rootMessage(update).contains("append-only"), "got ${rootMessage(update)}")

        val delete = assertThrows(DataAccessException::class.java) {
            jdbcTemplate.update("DELETE FROM admin_audit_log WHERE id = ?", id)
        }
        assertTrue(rootMessage(delete).contains("append-only"), "got ${rootMessage(delete)}")

        val truncate = assertThrows(DataAccessException::class.java) {
            jdbcTemplate.execute("TRUNCATE TABLE admin_audit_log")
        }
        assertTrue(rootMessage(truncate).contains("append-only"), "got ${rootMessage(truncate)}")

        val stillThere = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log WHERE id = ?", Int::class.java, id
        )
        assertEquals(1, stillThere, "the row must survive all three tamper attempts")
    }

    @Test
    fun `both immutability triggers exist and are enabled`() {
        for (name in listOf("trg_admin_audit_log_no_update_delete", "trg_admin_audit_log_no_truncate")) {
            val rows = jdbcTemplate.queryForList(
                """
                SELECT tgenabled::text AS enabled FROM pg_trigger
                WHERE tgname = ? AND tgrelid = 'admin_audit_log'::regclass AND tgisinternal = false
                """.trimIndent(),
                String::class.java, name
            )
            assertEquals(1, rows.size, "trigger $name must exist exactly once")
            assertEquals("O", rows[0], "trigger $name must be enabled (tgenabled = 'O')")
        }
    }

    private fun isNullable(table: String, column: String): String? =
        jdbcTemplate.queryForObject(
            "SELECT is_nullable FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
            String::class.java, table, column
        )

    private fun dataType(table: String, column: String): String? =
        jdbcTemplate.queryForObject(
            "SELECT data_type FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
            String::class.java, table, column
        )

    private fun maxLength(table: String, column: String): Int? =
        jdbcTemplate.queryForObject(
            "SELECT character_maximum_length FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
            Int::class.javaObjectType, table, column
        )

    private fun constraintCount(name: String): Int =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM pg_constraint WHERE conname = ?",
            Int::class.java, name
        ) ?: 0
}
