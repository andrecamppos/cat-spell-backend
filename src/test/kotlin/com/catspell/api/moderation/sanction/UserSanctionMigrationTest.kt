package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Proves the V27 schema (SANC-05, SANC-06, D-06, D-07): boots with Flyway ENABLED and Hibernate ddl-auto=validate so the
 * real V27 DDL runs against a pristine PostgreSQL database and every entity is validated against it. The default test
 * profile disables Flyway and builds the schema with Hibernate create-drop (no CHECK constraints, no foreign keys, no
 * partial index), so this private-database test is the only proof the migration itself is valid. It does NOT extend
 * BaseIntegrationTest, which truncates every public table between tests; each test uses unique values and never asserts
 * global row counts.
 */
@SpringBootTest
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    ]
)
class UserSanctionMigrationTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var userSanctionRepository: UserSanctionRepository

    @Autowired
    private lateinit var bannedEmailService: BannedEmailService

    @Autowired
    private lateinit var sanctionService: SanctionService

    companion object {
        private const val MIGRATION_DB = "user_sanction_migration_test"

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

    private fun insertUser(email: String = "u-${UUID.randomUUID()}@example.com"): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now())
        jdbcTemplate.update(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, email, "hash", now, now
        )
        return id
    }

    private fun insertSanction(
        userId: UUID,
        adminId: UUID?,
        type: String,
        endsAt: Instant? = null,
        liftedAt: Instant? = null
    ): UUID {
        val id = UUID.randomUUID()
        jdbcTemplate.update(
            """
            INSERT INTO user_sanctions (id, user_id, type, reason_code, starts_at, ends_at, lifted_at, created_by_admin_id)
            VALUES (?, ?, ?, 'SPAM', ?, ?, ?, ?)
            """.trimIndent(),
            id, userId, type, Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS)),
            endsAt?.let { Timestamp.from(it) }, liftedAt?.let { Timestamp.from(it) }, adminId
        )
        return id
    }

    private fun constraintCount(name: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pg_constraint WHERE conname = ?", Int::class.java, name) ?: 0

    private fun rootMessage(t: Throwable): String {
        var cur: Throwable = t
        while (cur.cause != null && cur.cause !== cur) cur = cur.cause!!
        return cur.message ?: ""
    }

    @Test
    fun `context boots with V27 applied and entities validated`() {
        assertNotNull(userSanctionRepository)
        val tables = jdbcTemplate.queryForList(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' " +
                "AND table_name IN ('user_sanctions', 'banned_emails')",
            String::class.java
        )
        assertEquals(setOf("user_sanctions", "banned_emails"), tables.toSet())
    }

    @Test
    fun `active index is a partial index on lifted_at IS NULL`() {
        val def = jdbcTemplate.queryForObject(
            "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_user_sanctions_active'",
            String::class.java
        )
        assertNotNull(def, "idx_user_sanctions_active must exist")
        assertTrue(def!!.contains("(user_id)"), "index must be on user_id but was $def")
        assertTrue(def.contains("lifted_at IS NULL"), "index must be partial on lifted_at IS NULL but was $def")
    }

    @Test
    fun `type and end-date CHECK constraints reject invalid combinations`() {
        val admin = insertAdmin()
        val user = insertUser()
        val future = Instant.now().plus(7, ChronoUnit.DAYS)

        val banWithEnd = assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(user, admin, "BAN", endsAt = future)
        }
        assertTrue(rootMessage(banWithEnd).contains("chk_user_sanctions_ends"), "got ${rootMessage(banWithEnd)}")

        val suspensionWithoutEnd = assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(user, admin, "SUSPENSION", endsAt = null)
        }
        assertTrue(
            rootMessage(suspensionWithoutEnd).contains("chk_user_sanctions_ends"),
            "got ${rootMessage(suspensionWithoutEnd)}"
        )

        val badType = assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(user, admin, "WARNING", endsAt = future)
        }
        // Both CHECKs reject an unknown type; PostgreSQL reports the first violated one in name order (ends before type).
        assertTrue(rootMessage(badType).contains("chk_user_sanctions_"), "got ${rootMessage(badType)}")
        assertEquals(1, constraintCount("chk_user_sanctions_type"), "chk_user_sanctions_type must exist")
        assertEquals(1, constraintCount("chk_user_sanctions_ends"), "chk_user_sanctions_ends must exist")

        insertSanction(user, admin, "BAN", endsAt = null)
        insertSanction(user, admin, "SUSPENSION", endsAt = future)
    }

    @Test
    fun `created_by_admin_id with an unknown admin is rejected`() {
        val user = insertUser()
        assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(user, UUID.randomUUID(), "BAN", endsAt = null)
        }
    }

    @Test
    fun `deleting a sanctioned user fails because user_id has no cascade`() {
        val admin = insertAdmin()
        val user = insertUser()
        insertSanction(user, admin, "BAN", endsAt = null)

        assertThrows(DataIntegrityViolationException::class.java) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", user)
        }
        val stillThere = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Int::class.java, user)
        assertEquals(1, stillThere, "the user row must survive the rejected delete")
    }

    @Test
    fun `findOpenByUserIds returns open rows and excludes lifted, expired and boundary rows`() {
        val admin = insertAdmin()
        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

        val suspendedUser = insertUser()
        val openSuspension = insertSanction(suspendedUser, admin, "SUSPENSION", endsAt = now.plus(1, ChronoUnit.DAYS))

        val bannedUser = insertUser()
        val openBan = insertSanction(bannedUser, admin, "BAN")

        val liftedUser = insertUser()
        insertSanction(liftedUser, admin, "BAN", liftedAt = now.minus(1, ChronoUnit.HOURS))

        val expiredUser = insertUser()
        insertSanction(expiredUser, admin, "SUSPENSION", endsAt = now.minus(1, ChronoUnit.HOURS))

        val boundaryUser = insertUser()
        insertSanction(boundaryUser, admin, "SUSPENSION", endsAt = now)

        val ids = listOf(suspendedUser, bannedUser, liftedUser, expiredUser, boundaryUser)
        val open = userSanctionRepository.findOpenByUserIds(ids, now)

        assertEquals(setOf(openSuspension, openBan), open.map { it.id }.toSet(), "only the two open rows are returned")
        assertFalse(open.any { it.userId == boundaryUser }, "a suspension ending exactly at :now is expired")
        assertTrue(
            userSanctionRepository.findOpenByUserIds(listOf(boundaryUser), now.minusMillis(1)).isNotEmpty(),
            "one instant before ends_at the same row is still open"
        )
    }

    @Test
    fun `banned_emails is keyed by email_hash then source_sanction_id and has no foreign keys`() {
        val pkColumns = jdbcTemplate.queryForList(
            """
            SELECT kcu.column_name FROM information_schema.table_constraints tc
            JOIN information_schema.key_column_usage kcu
              ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema
            WHERE tc.table_name = 'banned_emails' AND tc.constraint_type = 'PRIMARY KEY'
            ORDER BY kcu.ordinal_position
            """.trimIndent(),
            String::class.java
        )
        assertEquals(listOf("email_hash", "source_sanction_id"), pkColumns)

        val foreignKeys = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM information_schema.table_constraints " +
                "WHERE table_name = 'banned_emails' AND constraint_type = 'FOREIGN KEY'",
            Int::class.java
        )
        assertEquals(0, foreignKeys, "banned_emails must have no foreign keys (D-06)")
    }

    @Test
    fun `a banned_emails row survives deleting the user row it names`() {
        val user = insertUser()
        val email = "survivor-${UUID.randomUUID()}@example.com"
        bannedEmailService.deny(email, user, UUID.randomUUID())
        assertTrue(bannedEmailService.isDenied(email))

        jdbcTemplate.update("DELETE FROM users WHERE id = ?", user)

        assertTrue(bannedEmailService.isDenied(email), "the denylist row must outlive the user row")
        val plaintext = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, email
        )
        assertEquals(0, plaintext, "the raw address must never be the stored key")
    }

    @Test
    fun `two concurrent deny calls for one address and one sanction both succeed and leave exactly one row`() {
        val email = "race-${UUID.randomUUID()}@example.com"
        val hash = bannedEmailService.hash(email)
        val sanctionId = UUID.randomUUID()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map {
                pool.submit {
                    start.await()
                    bannedEmailService.deny(email, UUID.randomUUID(), sanctionId)
                }
            }
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        val rows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, hash
        )
        assertEquals(1, rows, "ON CONFLICT DO NOTHING must leave exactly one row per owning sanction")
    }

    @Test
    fun `two bans whose emails normalize to one mailbox own separate rows and the mailbox stays denied until both are lifted`() {
        val admin = insertAdmin()
        val local = "alias-${UUID.randomUUID()}"
        val plain = "$local@example.com"
        val tagged = "$local+1@example.com"
        val first = insertUser(plain)
        val second = insertUser(tagged)
        val hash = bannedEmailService.hash(plain)

        val firstBan = sanctionService.ban(first, admin, SanctionReasonCode.SPAM)
        val secondBan = sanctionService.ban(second, admin, SanctionReasonCode.SPAM)

        val owners = jdbcTemplate.queryForList(
            "SELECT source_sanction_id FROM banned_emails WHERE email_hash = ?", UUID::class.java, hash
        )
        assertEquals(setOf(firstBan.id, secondBan.id), owners.toSet(), "each ban owns its own row for the one hash")
        assertEquals(2, owners.size)

        assertEquals(1, sanctionService.lift(first, admin))
        listOf(plain, plain.uppercase(), tagged).forEach {
            assertTrue(bannedEmailService.isDenied(it), "$it must stay denied while the second ban is open")
        }
        assertEquals(
            1,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, hash)
        )

        assertEquals(1, sanctionService.lift(second, admin))
        assertFalse(bannedEmailService.isDenied(plain), "the mailbox is released once both bans are lifted")
        assertEquals(
            0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, hash)
        )
    }

    @Test
    fun `uq_user_sanctions_open_ban is a unique partial index on open BAN rows`() {
        val def = jdbcTemplate.queryForObject(
            "SELECT indexdef FROM pg_indexes WHERE indexname = 'uq_user_sanctions_open_ban'",
            String::class.java
        )
        assertNotNull(def, "uq_user_sanctions_open_ban must exist")
        assertTrue(def!!.contains("UNIQUE"), "index must be UNIQUE but was $def")
        assertTrue(def.contains("(user_id)"), "index must be on user_id but was $def")
        assertTrue(def.contains("'BAN'"), "index must be restricted to BAN rows but was $def")
        assertTrue(def.contains("lifted_at IS NULL"), "index must be partial on lifted_at IS NULL but was $def")
    }

    @Test
    fun `a second open BAN for one user is rejected by uq_user_sanctions_open_ban`() {
        val admin = insertAdmin()
        val user = insertUser()
        insertSanction(user, admin, "BAN")

        val duplicate = assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(user, admin, "BAN")
        }
        assertTrue(rootMessage(duplicate).contains("uq_user_sanctions_open_ban"), "got ${rootMessage(duplicate)}")
    }

    @Test
    fun `the open BAN index still allows every legitimate combination`() {
        val admin = insertAdmin()
        val liftedAt = Instant.now().minus(1, ChronoUnit.HOURS)
        val future = Instant.now().plus(7, ChronoUnit.DAYS)

        val rebanned = insertUser()
        insertSanction(rebanned, admin, "BAN", liftedAt = liftedAt)
        insertSanction(rebanned, admin, "BAN")

        val twiceLifted = insertUser()
        insertSanction(twiceLifted, admin, "BAN", liftedAt = liftedAt)
        insertSanction(twiceLifted, admin, "BAN", liftedAt = liftedAt)

        val banAndSuspension = insertUser()
        insertSanction(banAndSuspension, admin, "BAN")
        insertSanction(banAndSuspension, admin, "SUSPENSION", endsAt = future)

        val twoSuspensions = insertUser()
        insertSanction(twoSuspensions, admin, "SUSPENSION", endsAt = future)
        insertSanction(twoSuspensions, admin, "SUSPENSION", endsAt = future)

        insertSanction(insertUser(), admin, "BAN")
        insertSanction(insertUser(), admin, "BAN")
    }

    @Test
    fun `banned_emails source_sanction_id is NOT NULL and indexed`() {
        val nullable = jdbcTemplate.queryForObject(
            "SELECT is_nullable FROM information_schema.columns " +
                "WHERE table_name = 'banned_emails' AND column_name = 'source_sanction_id'",
            String::class.java
        )
        assertEquals("NO", nullable)

        val def = jdbcTemplate.queryForObject(
            "SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_banned_emails_source_sanction'",
            String::class.java
        )
        assertNotNull(def, "idx_banned_emails_source_sanction must exist")
        assertTrue(def!!.contains("(source_sanction_id)"), "index must be on source_sanction_id but was $def")
    }

    @Test
    fun `a banned_emails row without an owning sanction is rejected`() {
        assertThrows(DataIntegrityViolationException::class.java) {
            jdbcTemplate.update(
                "INSERT INTO banned_emails (email_hash, source_user_id, source_sanction_id, created_at) VALUES (?, ?, NULL, NOW())",
                "h-${UUID.randomUUID()}", UUID.randomUUID()
            )
        }
    }

    @Test
    fun `concurrent bans of one user never trip the open BAN index and leave one open BAN and one denylist row`() {
        val admin = insertAdmin()
        repeat(10) { round ->
            val email = "race-ban-${UUID.randomUUID()}@example.com"
            val user = insertUser(email)
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val results = try {
                val futures = (1..2).map {
                    pool.submit(Callable {
                        start.await()
                        runCatching { sanctionService.ban(user, admin, SanctionReasonCode.SPAM) }
                    })
                }
                start.countDown()
                futures.map { it.get(60, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

            val failures = results.mapNotNull { it.exceptionOrNull() }
            assertTrue(failures.isEmpty(), "round $round: no call may throw (no DataIntegrityViolationException) but got $failures")
            assertEquals(1, results.map { it.getOrThrow().id }.toSet().size, "round $round: both callers get one sanction id")
            assertEquals(
                1,
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN' AND lifted_at IS NULL",
                    Int::class.java, user
                ),
                "round $round: exactly one open BAN row"
            )
            assertEquals(
                1,
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, bannedEmailService.hash(email)
                ),
                "round $round: exactly one banned_emails row"
            )
        }

        val guarded = insertUser()
        insertSanction(guarded, admin, "BAN")
        val duplicate = assertThrows(DataIntegrityViolationException::class.java) {
            insertSanction(guarded, admin, "BAN")
        }
        assertTrue(
            rootMessage(duplicate).contains("uq_user_sanctions_open_ban"),
            "the index backstop must stay live on this database but got ${rootMessage(duplicate)}"
        )
    }

    @Test
    fun `a ban after a lift appends a second BAN row and exactly one is open`() {
        val admin = insertAdmin()
        val user = insertUser()

        val first = sanctionService.ban(user, admin, SanctionReasonCode.SPAM)
        assertEquals(1, sanctionService.lift(user, admin))
        val second = sanctionService.ban(user, admin, SanctionReasonCode.SPAM)

        assertNotEquals(first.id, second.id)
        assertEquals(
            2,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN'", Int::class.java, user)
        )
        assertEquals(
            1,
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN' AND lifted_at IS NULL",
                Int::class.java, user
            )
        )
    }

    @Test
    fun `ban of an unknown user id throws ResourceNotFoundException and inserts nothing`() {
        val admin = insertAdmin()
        val unknown = UUID.randomUUID()

        assertThrows(ResourceNotFoundException::class.java) {
            sanctionService.ban(unknown, admin, SanctionReasonCode.SPAM)
        }

        assertEquals(
            0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ?", Int::class.java, unknown)
        )
        assertEquals(
            0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails WHERE source_user_id = ?", Int::class.java, unknown)
        )
    }

    @Test
    fun `truncate of both tables succeeds because no guard exists on them`() {
        jdbcTemplate.execute("TRUNCATE TABLE user_sanctions")
        jdbcTemplate.execute("TRUNCATE TABLE banned_emails")
    }
}
