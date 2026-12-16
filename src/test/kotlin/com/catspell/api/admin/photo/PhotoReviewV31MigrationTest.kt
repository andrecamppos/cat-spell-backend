package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.CatPhoto
import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.cat.model.CatProfileRepository
import com.catspell.api.profile.model.PhotoReviewStatus
import com.catspell.api.profile.model.UserPhoto
import com.catspell.api.profile.model.UserPhotoRepository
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
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Proves the V31 schema against the entities (PHOTO-02, ADM-02): boots with Flyway ENABLED and Hibernate ddl-auto=validate so
 * the real V31 DDL runs against a pristine PostgreSQL database and UserPhoto and CatPhoto are validated against it. Also proves
 * the entity defaults read back APPROVED and an explicit PENDING_REVIEW reads back with null reviewer columns. It does NOT
 * extend BaseIntegrationTest, which truncates every public table between tests; each test uses unique values and never asserts
 * global row counts.
 */
@SpringBootTest
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    ]
)
class PhotoReviewV31MigrationTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var catProfileRepository: CatProfileRepository

    @Autowired
    private lateinit var userPhotoRepository: UserPhotoRepository

    @Autowired
    private lateinit var catPhotoRepository: CatPhotoRepository

    companion object {
        private const val MIGRATION_DB = "photo_review_v31_migration_test"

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

    private fun insertCat(userId: UUID): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            "INSERT INTO cat_profiles (id, user_id, name, age, age_unit) VALUES (?, ?, 'Miso', 2, 'YEARS')",
            id, userId
        )
        return id
    }

    private fun reviewColumns(table: String): Set<String> =
        jdbcTemplate.queryForList(
            "SELECT column_name FROM information_schema.columns WHERE table_name = ?", String::class.java, table
        ).filterNotNull().toSet()

    @Test
    fun `context boots with V31 applied and the user photo entity validated`() {
        assertNotNull(userPhotoRepository)
        val columns = reviewColumns("user_photos")
        listOf("review_status", "reviewed_at", "reviewed_by_admin_id")
            .forEach { assertEquals(true, it in columns, "user_photos.$it must exist") }
    }

    @Test
    fun `a user photo saved with the entity defaults reads back APPROVED`() {
        val owner = userRepository.getReferenceById(insertUser())

        val saved = userPhotoRepository.saveAndFlush(
            UserPhoto(user = owner, s3Key = "photos/${UUID.randomUUID()}.jpg", displayOrder = 0, contentType = "image/jpeg")
        )

        val row = jdbcTemplate.queryForMap("SELECT * FROM user_photos WHERE id = ?", saved.id)
        assertEquals("APPROVED", row["review_status"])
        assertNull(row["reviewed_at"])
        assertNull(row["reviewed_by_admin_id"])
    }

    @Test
    fun `a user photo saved as PENDING_REVIEW reads back with null reviewer columns`() {
        val owner = userRepository.getReferenceById(insertUser())

        val saved = userPhotoRepository.saveAndFlush(
            UserPhoto(
                user = owner, s3Key = "photos/${UUID.randomUUID()}.jpg", displayOrder = 0, contentType = "image/jpeg",
                status = "ACTIVE", reviewStatus = PhotoReviewStatus.PENDING_REVIEW
            )
        )

        val row = jdbcTemplate.queryForMap("SELECT * FROM user_photos WHERE id = ?", saved.id)
        assertEquals("PENDING_REVIEW", row["review_status"])
        assertNull(row["reviewed_at"])
        assertNull(row["reviewed_by_admin_id"])
    }

    @Test
    fun `context boots with V31 applied and the cat photo entity validated`() {
        assertNotNull(catPhotoRepository)
        val columns = reviewColumns("cat_photos")
        listOf("review_status", "reviewed_at", "reviewed_by_admin_id")
            .forEach { assertEquals(true, it in columns, "cat_photos.$it must exist") }
    }

    @Test
    fun `a cat photo saved with the entity defaults reads back APPROVED and one saved as PENDING_REVIEW reads back PENDING_REVIEW`() {
        val cat = catProfileRepository.getReferenceById(insertCat(insertUser()))

        val defaults = catPhotoRepository.saveAndFlush(
            CatPhoto(catProfile = cat, s3Key = "cats/${UUID.randomUUID()}.jpg", displayOrder = 0, contentType = "image/jpeg")
        )
        val pending = catPhotoRepository.saveAndFlush(
            CatPhoto(
                catProfile = cat, s3Key = "cats/${UUID.randomUUID()}.jpg", displayOrder = 1, contentType = "image/jpeg",
                status = "ACTIVE", reviewStatus = PhotoReviewStatus.PENDING_REVIEW
            )
        )

        val defaultRow = jdbcTemplate.queryForMap("SELECT * FROM cat_photos WHERE id = ?", defaults.id)
        assertEquals("APPROVED", defaultRow["review_status"])
        val pendingRow = jdbcTemplate.queryForMap("SELECT * FROM cat_photos WHERE id = ?", pending.id)
        assertEquals("PENDING_REVIEW", pendingRow["review_status"])
        assertNull(pendingRow["reviewed_at"])
        assertNull(pendingRow["reviewed_by_admin_id"])
    }
}
