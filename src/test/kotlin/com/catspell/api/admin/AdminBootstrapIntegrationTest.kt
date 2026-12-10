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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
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
}
