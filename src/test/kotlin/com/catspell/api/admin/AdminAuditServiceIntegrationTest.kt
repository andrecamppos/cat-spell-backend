package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest
@Import(AdminAuditServiceIntegrationTest.FixedClockConfig::class)
class AdminAuditServiceIntegrationTest : BaseIntegrationTest() {

    @TestConfiguration
    class FixedClockConfig {
        @Bean
        @Primary
        fun fixedClock(): Clock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC)
    }

    companion object {
        // Microsecond precision so the PostgreSQL TIMESTAMPTZ round-trip is exact.
        val FIXED_INSTANT: Instant = Instant.parse("2026-03-04T05:06:07.123456Z")
    }

    @Autowired
    private lateinit var auditService: AdminAuditService

    @Autowired
    private lateinit var clock: Clock

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private val tx by lazy { TransactionTemplate(transactionManager) }

    private val meta = AdminRequestMeta.of("203.0.113.9", "JUnit/1.0")

    private fun countFor(actor: UUID): Int =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log WHERE actor_admin_id = ?", Int::class.java, actor
        )!!

    @Test
    fun `record inside a transaction persists every field stamped from the Clock bean`() {
        val actor = UUID.randomUUID()

        val saved = tx.execute {
            auditService.record(
                action = AdminAuditAction.ADMIN_DISABLED,
                outcome = AdminAuditOutcome.SUCCESS,
                actorAdminId = actor,
                meta = meta,
                attemptedEmail = "target@example.com",
                targetType = "ADMIN",
                targetId = "abc-123",
                reason = "left the team",
                details = "k=v"
            )
        }!!

        assertNotNull(saved.id)
        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE id = ?", saved.id)
        assertEquals(actor, row["actor_admin_id"])
        assertEquals("target@example.com", row["attempted_email"])
        assertEquals("ADMIN_DISABLED", row["action"])
        assertEquals("ADMIN", row["target_type"])
        assertEquals("abc-123", row["target_id"])
        assertEquals("left the team", row["reason"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals("203.0.113.9", row["ip"])
        assertEquals("JUnit/1.0", row["user_agent"])
        assertEquals("k=v", row["details"])
        assertEquals(clock.instant(), (row["occurred_at"] as java.sql.Timestamp).toInstant())
        assertEquals(FIXED_INSTANT, saved.occurredAt)
    }

    @Test
    fun `record outside a transaction throws`() {
        assertThrows(IllegalTransactionStateException::class.java) {
            auditService.record(
                AdminAuditAction.ADMIN_LOGIN_FAILED, AdminAuditOutcome.FAILURE, UUID.randomUUID(), meta
            )
        }
    }

    @Test
    fun `row vanishes when the surrounding transaction rolls back`() {
        val actor = UUID.randomUUID()

        tx.execute { status ->
            auditService.record(AdminAuditAction.ADMIN_LOGOUT, AdminAuditOutcome.SUCCESS, actor, meta)
            // IDENTITY ids force the INSERT at persist time, so the row is visible inside this transaction.
            assertEquals(1, countFor(actor))
            status.setRollbackOnly()
        }

        assertEquals(0, countFor(actor))
    }

    @Test
    fun `two records sharing one clock instant get strictly increasing ids`() {
        val actor = UUID.randomUUID()

        val (first, second) = tx.execute {
            val a = auditService.record(AdminAuditAction.ADMIN_LOGIN_FAILED, AdminAuditOutcome.FAILURE, actor, meta)
            val b = auditService.record(AdminAuditAction.ADMIN_LOGIN_SUCCESS, AdminAuditOutcome.SUCCESS, actor, meta)
            a to b
        }!!

        assertEquals(first.occurredAt, second.occurredAt, "both rows are stamped with the identical clock instant")
        assertTrue(second.id!! > first.id!!, "ids must strictly increase: ${first.id} then ${second.id}")

        val idsDesc = jdbcTemplate.queryForList(
            "SELECT id FROM admin_audit_log WHERE actor_admin_id = ? ORDER BY id DESC",
            Long::class.java, actor
        )
        assertEquals(listOf(second.id, first.id), idsDesc, "id DESC returns the later row first")
    }

    @Test
    fun `over-long values are truncated to column bounds instead of failing`() {
        val actor = UUID.randomUUID()

        val saved = tx.execute {
            auditService.record(
                action = AdminAuditAction.ADMIN_PASSWORD_RESET,
                outcome = AdminAuditOutcome.SUCCESS,
                actorAdminId = actor,
                // Built by hand (not via AdminRequestMeta.of) so the service-level truncation is what is proven.
                meta = AdminRequestMeta(ip = "1".repeat(60), userAgent = "u".repeat(600)),
                attemptedEmail = "e".repeat(300),
                targetType = "t".repeat(40),
                targetId = "i".repeat(80),
                reason = "r".repeat(1500),
                details = "d".repeat(4500)
            )
        }!!

        assertEquals(1000, saved.reason!!.length)
        assertEquals(512, saved.userAgent!!.length)
        assertEquals(45, saved.ip!!.length)
        assertEquals(255, saved.attemptedEmail!!.length)
        assertEquals(32, saved.targetType!!.length)
        assertEquals(64, saved.targetId!!.length)
        assertEquals(4000, saved.details!!.length)

        val row = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE id = ?", saved.id)
        assertEquals(1000, (row["reason"] as String).length)
        assertEquals(512, (row["user_agent"] as String).length)
        assertEquals(45, (row["ip"] as String).length)
    }

    @Test
    fun `AdminRequestMeta factory truncates and blanks to null`() {
        val m = AdminRequestMeta.of("9".repeat(60), "x".repeat(600))
        assertEquals(45, m.ip!!.length)
        assertEquals(512, m.userAgent!!.length)

        val blank = AdminRequestMeta.of("  ", "")
        assertNull(blank.ip)
        assertNull(blank.userAgent)
        assertNull(AdminRequestMeta.SYSTEM.ip)
        assertEquals("system", AdminRequestMeta.SYSTEM.userAgent)
    }

    @Test
    fun `null reason, details and target succeed`() {
        val actor = UUID.randomUUID()

        val saved = tx.execute {
            auditService.record(AdminAuditAction.ADMIN_LOGOUT, AdminAuditOutcome.SUCCESS, actor, AdminRequestMeta.SYSTEM)
        }!!

        assertNull(saved.reason)
        assertNull(saved.details)
        assertNull(saved.targetType)
        assertNull(saved.targetId)
        assertNull(saved.attemptedEmail)
        assertEquals(1, countFor(actor))
        assertNotNull(Timestamp.from(saved.occurredAt))
    }
}
