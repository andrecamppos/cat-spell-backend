package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.bootstrap.AdminBootstrapRunner
import com.catspell.api.admin.session.AdminSessionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock

/**
 * ADM-08 / ADM-10 / D-16 / D-02: the idempotent first-admin bootstrap and the env-triggered TOTP recovery.
 * Runners are built directly with chosen parameter values, so every configuration is exercised in one Spring context.
 */
@SpringBootTest
@Import(AdminTestConfig::class)
class AdminBootstrapIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var adminRepository: AdminRepository
    @Autowired lateinit var adminSessionRepository: AdminSessionRepository
    @Autowired lateinit var passwordService: AdminPasswordService
    @Autowired lateinit var auditService: AdminAuditService
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var transactionManager: PlatformTransactionManager
    @Autowired lateinit var support: AdminTestSupport

    @BeforeEach
    fun resetTestClock() = support.resetClock()

    private val password = "Bootstrap-Pass-12"

    private fun runner(
        bootstrapEmail: String = "",
        bootstrapPassword: String = "",
        recoveryEmail: String = "",
        recoveryRequestId: String = ""
    ) = AdminBootstrapRunner(
        adminRepository, adminSessionRepository, passwordService, auditService, clock, transactionManager,
        bootstrapEmail, bootstrapPassword, recoveryEmail, recoveryRequestId
    )

    private fun run(runner: AdminBootstrapRunner) = runner.run(DefaultApplicationArguments())

    private fun adminCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admins", Int::class.java)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun totalAuditCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Int::class.java)!!

    // ---- bootstrap ----

    @Test
    fun `bootstrap creates one forced-change admin with a normalized email and one audit row`() {
        run(runner(bootstrapEmail = "  Ops@Example.COM ", bootstrapPassword = password))

        assertEquals(1, adminCount())
        val admin = adminRepository.findByEmail("ops@example.com")
        assertNotNull(admin)
        admin!!
        assertEquals("ADMIN", admin.role)
        assertTrue(admin.enabled)
        assertTrue(admin.mustChangePassword)
        assertEquals(0, admin.failedAttempts)
        assertNull(admin.totpSecretEnc)
        assertNull(admin.totpConfirmedAt)
        assertNull(admin.totpLastUsedStep)
        assertTrue(admin.passwordHash.startsWith("\$2"))
        assertTrue(passwordService.matches(password, admin.passwordHash))

        assertEquals(1, totalAuditCount())
        val row = jdbcTemplate.queryForMap(
            "SELECT actor_admin_id, target_type, target_id, reason, outcome, ip, user_agent, attempted_email " +
                "FROM admin_audit_log WHERE action = 'ADMIN_BOOTSTRAP_CREATED'"
        )
        assertNull(row["actor_admin_id"])
        assertEquals("ADMIN", row["target_type"])
        assertEquals(admin.id.toString(), row["target_id"])
        assertEquals("bootstrap from environment", row["reason"])
        assertEquals("SUCCESS", row["outcome"])
        assertNull(row["ip"])
        assertEquals("system", row["user_agent"])
    }

    @Test
    fun `running the bootstrap again or with another email case creates nothing`() {
        val first = runner(bootstrapEmail = "ops@example.com", bootstrapPassword = password)
        run(first)
        run(first)
        run(runner(bootstrapEmail = "OPS@EXAMPLE.COM", bootstrapPassword = password))

        assertEquals(1, adminCount())
        assertEquals(1, auditCount("ADMIN_BOOTSTRAP_CREATED"))
    }

    @Test
    fun `an existing admin with another email makes the bootstrap a no-op`() {
        support.createAdmin(email = "someone@example.com")

        run(runner(bootstrapEmail = "ops@example.com", bootstrapPassword = password))

        assertEquals(1, adminCount())
        assertFalse(adminRepository.existsByEmail("ops@example.com"))
        assertEquals(0, totalAuditCount())
    }

    @Test
    fun `neither the raw password nor its hash appears in any audit column`() {
        run(runner(bootstrapEmail = "ops@example.com", bootstrapPassword = password))

        val hash = adminRepository.findByEmail("ops@example.com")!!.passwordHash
        val rows = jdbcTemplate.queryForList("SELECT a::text AS row_text FROM admin_audit_log a")
        assertEquals(1, rows.size)
        val text = rows[0]["row_text"] as String
        assertFalse(text.contains(password))
        assertFalse(text.contains(hash))
    }

    @Test
    fun `blank bootstrap values do nothing at all`() {
        run(runner())

        assertEquals(0, adminCount())
        assertEquals(0, totalAuditCount())
    }

    // ---- env TOTP recovery ----

    private fun totpColumns(id: java.util.UUID): Map<String, Any?> =
        jdbcTemplate.queryForMap(
            "SELECT totp_secret_enc, totp_confirmed_at, totp_last_used_step, recovery_request_id, password_hash " +
                "FROM admins WHERE id = ?",
            id
        )

    @Test
    fun `recovery clears totp, revokes sessions and audits once per request id`() {
        val secret = ByteArray(20) { 3 }
        val admin = support.createAdmin(email = "ops@example.com", totpSecret = secret)
        val id = requireNotNull(admin.id)
        jdbcTemplate.update("UPDATE admins SET totp_last_used_step = 99 WHERE id = ?", id)
        val session = support.createSession(admin)
        val hashBefore = totpColumns(id)["password_hash"]
        assertNotNull(adminSessionRepository.findLiveAdminEmail(id, requireNotNull(session.id), clock.instant()))

        run(runner(recoveryEmail = " OPS@example.com ", recoveryRequestId = "req-2026-01"))

        val cols = totpColumns(id)
        assertNull(cols["totp_secret_enc"])
        assertNull(cols["totp_confirmed_at"])
        assertNull(cols["totp_last_used_step"])
        assertEquals("req-2026-01", cols["recovery_request_id"])
        assertEquals(hashBefore, cols["password_hash"])
        assertNull(adminSessionRepository.findLiveAdminEmail(id, requireNotNull(session.id), clock.instant()))

        assertEquals(1, totalAuditCount())
        val row = jdbcTemplate.queryForMap(
            "SELECT actor_admin_id, target_type, target_id, reason, details, outcome, user_agent " +
                "FROM admin_audit_log WHERE action = 'ADMIN_TOTP_RESET_ENV'"
        )
        assertNull(row["actor_admin_id"])
        assertEquals("ADMIN", row["target_type"])
        assertEquals(id.toString(), row["target_id"])
        assertEquals("env recovery", row["reason"])
        assertEquals("request_id=req-2026-01", row["details"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals("system", row["user_agent"])
    }

    @Test
    fun `the same request id applies once, a new request id applies again`() {
        val admin = support.createAdmin(email = "ops@example.com", totpSecret = ByteArray(20) { 3 })
        val id = requireNotNull(admin.id)
        val recovery = runner(recoveryEmail = "ops@example.com", recoveryRequestId = "req-2026-01")

        run(recovery)
        run(recovery)
        assertEquals(1, auditCount("ADMIN_TOTP_RESET_ENV"))

        // The admin re-enrolls; the same request id must not wipe the new enrollment.
        jdbcTemplate.update(
            "UPDATE admins SET totp_secret_enc = 'enc', totp_confirmed_at = now(), totp_last_used_step = 5 WHERE id = ?",
            id
        )
        run(recovery)
        assertEquals("enc", totpColumns(id)["totp_secret_enc"])
        assertEquals(1, auditCount("ADMIN_TOTP_RESET_ENV"))

        run(runner(recoveryEmail = "ops@example.com", recoveryRequestId = "req-2026-02"))
        val cols = totpColumns(id)
        assertNull(cols["totp_secret_enc"])
        assertEquals("req-2026-02", cols["recovery_request_id"])
        assertEquals(2, auditCount("ADMIN_TOTP_RESET_ENV"))
    }

    @Test
    fun `recovery for an unknown email is silent and never creates an account`() {
        support.createAdmin(email = "ops@example.com", totpSecret = ByteArray(20) { 3 })

        run(runner(recoveryEmail = "nobody@example.com", recoveryRequestId = "req-2026-01"))

        assertEquals(0, totalAuditCount())
        assertEquals(1, adminCount())
        assertFalse(adminRepository.existsByEmail("nobody@example.com"))
    }

    @Test
    fun `two simultaneous bootstraps on an empty table create exactly one admin and one audit row`() {
        repeat(5) {
            cleanDatabase()
            val start = java.util.concurrent.CountDownLatch(1)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val futures = (1..2).map {
                    val r = runner(bootstrapEmail = "ops@example.com", bootstrapPassword = password)
                    pool.submit {
                        start.await()
                        run(r)
                    }
                }
                start.countDown()
                futures.forEach { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

            assertEquals(1, adminCount())
            assertEquals(1, auditCount("ADMIN_BOOTSTRAP_CREATED"))
        }
    }

    // ---- configuration validation (constructor failures need no database rows) ----

    private fun assertStartupFails(message: String, vararg secrets: String, build: () -> AdminBootstrapRunner) {
        val error = assertThrows(IllegalStateException::class.java) { build() }
        assertEquals(message, error.message)
        secrets.filter { it.isNotEmpty() }.forEach { assertFalse(error.message!!.contains(it)) }
    }

    @Test
    fun `only one of the bootstrap pair fails startup`() {
        val message = "app.admin.bootstrap-email and app.admin.bootstrap-password must be set together"
        assertStartupFails(message, "ops@example.com") { runner(bootstrapEmail = "ops@example.com") }
        assertStartupFails(message, password) { runner(bootstrapPassword = password) }
    }

    @Test
    fun `bootstrap password boundaries are exact`() {
        val policy = "app.admin.bootstrap-password does not meet the password policy " +
            "(minimum 12 characters, maximum 72 bytes)"
        val short = "a".repeat(11)
        val min = "a".repeat(12)
        val max = "a".repeat(72)
        val long = "a".repeat(73)

        assertStartupFails(policy, short) { runner(bootstrapEmail = "ops@example.com", bootstrapPassword = short) }
        assertStartupFails(policy, long) { runner(bootstrapEmail = "ops@example.com", bootstrapPassword = long) }
        runner(bootstrapEmail = "ops@example.com", bootstrapPassword = min)
        runner(bootstrapEmail = "ops@example.com", bootstrapPassword = max)
    }

    @Test
    fun `recovery pair and request id are validated`() {
        val pair = "app.admin.recovery-totp-email and app.admin.recovery-request-id must be set together"
        assertStartupFails(pair, "ops@example.com") { runner(recoveryEmail = "ops@example.com") }
        assertStartupFails(pair, "req-1") { runner(recoveryRequestId = "req-1") }

        val format = "app.admin.recovery-request-id must be 1 to 128 characters from A-Z a-z 0-9 . _ : -"
        for (bad in listOf("a".repeat(129), "has space", "quo\"te")) {
            assertStartupFails(format, bad) { runner(recoveryEmail = "ops@example.com", recoveryRequestId = bad) }
        }
        runner(recoveryEmail = "ops@example.com", recoveryRequestId = "aZ09._:-".repeat(16))
    }

    @Test
    fun `malformed bootstrap emails fail startup without echoing the value`() {
        val message = "app.admin.bootstrap-email must be a valid email address"
        val tooLong = "a".repeat(251) + "@b.co"
        for (bad in listOf("no-at-sign.example.com", "two@@example.com", "a@b@example.com", "@example.com", "ops@", tooLong)) {
            assertStartupFails(message, bad) { runner(bootstrapEmail = bad, bootstrapPassword = password) }
        }
    }

    @Test
    fun `the stored bootstrap email is normalized and a second admin with that address is rejected`() {
        run(runner(bootstrapEmail = "  Ops@Example.COM ", bootstrapPassword = password))

        assertEquals("ops@example.com", jdbcTemplate.queryForObject("SELECT email FROM admins", String::class.java))
        // The shared test schema is Hibernate-generated (unique email only); the V26 lowercase CHECK is proven
        // against the Flyway-built schema in AdminAuditMigrationTest.
        assertThrows(DataAccessException::class.java) {
            jdbcTemplate.update(
                "INSERT INTO admins (id, email, password_hash, role, enabled, must_change_password, failed_attempts, " +
                    "created_at, updated_at) VALUES (?, 'ops@example.com', 'x', 'ADMIN', true, true, 0, now(), now())",
                java.util.UUID.randomUUID()
            )
        }
        assertEquals(1, adminCount())
    }
}
