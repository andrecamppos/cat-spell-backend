package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.model.Report
import com.catspell.api.moderation.model.ReportCategory
import com.catspell.api.moderation.model.ReportRepository
import com.catspell.api.moderation.model.ReportStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Proves the V30 schema against the entity (ADM-03, RPT-02): boots with Flyway ENABLED and Hibernate ddl-auto=validate so the
 * real V30 DDL runs against a pristine PostgreSQL database and the Report entity is validated against it. Also proves that
 * the entity defaults read back as OPEN and that the conditional claim UPDATE binds its enum parameters and satisfies the
 * state CHECK on the real schema. It does NOT extend BaseIntegrationTest, which truncates every public table between tests;
 * each test uses unique values and never asserts global row counts.
 */
@SpringBootTest
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    ]
)
class ReportsV30MigrationTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var reportRepository: ReportRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    companion object {
        private const val MIGRATION_DB = "reports_v30_migration_test"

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

    private fun insertUser(): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now())
        jdbcTemplate.update(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "u-${UUID.randomUUID()}@example.com", "hash", now, now
        )
        return id
    }

    private fun insertAdmin(): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO admins (id, email, password_hash) VALUES (?, ?, ?)",
            id, "op-${UUID.randomUUID()}@example.com", "hash"
        )
        return id
    }

    @Test
    fun `context boots with V30 applied and the report entity validated`() {
        assertNotNull(reportRepository)
        val columns = jdbcTemplate.queryForList(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'reports'",
            String::class.java
        ).toSet()
        listOf(
            "status", "claimed_by_admin_id", "claimed_at", "resolved_by_admin_id", "resolved_at", "outcome",
            "outcome_ref_id", "resolution_reason", "photo_type", "photo_id"
        ).forEach { assertEquals(true, it in columns, "reports.$it must exist") }
    }

    @Test
    fun `a report saved with the entity defaults reads back OPEN with no claim`() {
        val reporter = userRepository.getReferenceById(insertUser())
        val reported = userRepository.getReferenceById(insertUser())

        val saved = reportRepository.saveAndFlush(
            Report(reporter = reporter, reported = reported, category = ReportCategory.SPAM, details = "defaults")
        )

        val row = jdbcTemplate.queryForMap("SELECT * FROM reports WHERE id = ?", saved.id)
        assertEquals("OPEN", row["status"])
        assertNull(row["claimed_by_admin_id"])
        assertNull(row["claimed_at"])
        assertNull(row["outcome"])
    }

    @Test
    fun `the conditional claim binds its enum parameters and the state CHECK accepts the result`() {
        val admin = insertAdmin()
        val reporter = userRepository.getReferenceById(insertUser())
        val reported = userRepository.getReferenceById(insertUser())
        val saved = reportRepository.saveAndFlush(
            Report(reporter = reporter, reported = reported, category = ReportCategory.SPAM, details = "claim")
        )
        val id = requireNotNull(saved.id)
        val now = Instant.now()

        // The @Modifying UPDATE needs a caller-provided transaction, as it has in ReportTriageService.
        val (first, second) = TransactionTemplate(transactionManager).execute {
            reportRepository.claim(id, admin, now, ReportStatus.OPEN, ReportStatus.IN_REVIEW) to
                reportRepository.claim(id, admin, now, ReportStatus.OPEN, ReportStatus.IN_REVIEW)
        }!!

        assertEquals(1, first)
        assertEquals(0, second, "a second claim of the same report updates nothing")
        val row = jdbcTemplate.queryForMap("SELECT status, claimed_by_admin_id FROM reports WHERE id = ?", id)
        assertEquals("IN_REVIEW", row["status"])
        assertEquals(admin, row["claimed_by_admin_id"])
        assertEquals(reported.id, reportRepository.findReportedUserId(id))
    }
}
