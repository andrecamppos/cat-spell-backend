package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.session.AdminSession
import com.catspell.api.admin.session.AdminSessionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@SpringBootTest
class AdminRepositoriesIntegrationTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var adminRepository: AdminRepository

    @Autowired
    private lateinit var sessionRepository: AdminSessionRepository

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private val tx by lazy { TransactionTemplate(transactionManager) }

    // Microsecond precision so values survive the PostgreSQL round trip unchanged.
    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private fun newAdmin(email: String = "op-${UUID.randomUUID()}@example.com", enabled: Boolean = true): Admin =
        adminRepository.save(
            Admin(email = email, passwordHash = "hash", enabled = enabled, createdAt = now, updatedAt = now)
        )

    private fun newSession(
        adminId: UUID,
        expiresAt: Instant = now.plus(1, ChronoUnit.HOURS),
        revokedAt: Instant? = null
    ): AdminSession =
        sessionRepository.save(
            AdminSession(adminId = adminId, createdAt = now, expiresAt = expiresAt, revokedAt = revokedAt)
        )

    private fun totpStep(id: UUID): Long? =
        jdbcTemplate.queryForObject("SELECT totp_last_used_step FROM admins WHERE id = ?", Long::class.javaObjectType, id)

    // ---- insertFirstAdminIfNone ----

    @Test
    fun `insertFirstAdminIfNone inserts on an empty table and never again`() {
        val id = UUID.randomUUID()
        val email = "first@example.com"

        val first = tx.execute { adminRepository.insertFirstAdminIfNone(id, email, "hash", now) }
        assertEquals(1, first)

        val inserted = adminRepository.findByEmail(email)!!
        assertEquals(id, inserted.id)
        assertEquals("ADMIN", inserted.role)
        assertTrue(inserted.enabled)
        assertTrue(inserted.mustChangePassword)
        assertEquals(0, inserted.failedAttempts)

        val otherEmail = tx.execute { adminRepository.insertFirstAdminIfNone(UUID.randomUUID(), "second@example.com", "hash", now) }
        assertEquals(0, otherEmail, "any existing row blocks the bootstrap insert")

        val sameEmail = tx.execute { adminRepository.insertFirstAdminIfNone(UUID.randomUUID(), email, "hash", now) }
        assertEquals(0, sameEmail, "the same email is skipped")
        assertEquals(1L, adminRepository.count())
    }

    // ---- claimTotpStep ----

    @Test
    fun `claimTotpStep claims a step once and rejects equal or lower steps`() {
        val admin = newAdmin()
        val id = admin.id!!

        assertEquals(1, tx.execute { adminRepository.claimTotpStep(id, 100L) })
        assertEquals(100L, totpStep(id))
        assertEquals(0, tx.execute { adminRepository.claimTotpStep(id, 100L) }, "equal step is a replay")
        assertEquals(0, tx.execute { adminRepository.claimTotpStep(id, 99L) }, "lower step is a replay")
        assertEquals(100L, totpStep(id))
        assertEquals(1, tx.execute { adminRepository.claimTotpStep(id, 101L) }, "higher step is accepted")
        assertEquals(101L, totpStep(id))
    }

    // ---- lockActiveAdminIds / findBy*ForUpdate ----

    @Test
    fun `lockActiveAdminIds returns only enabled ids in id order and holds the row locks`() {
        val a = newAdmin().id!!
        val b = newAdmin().id!!
        val c = newAdmin().id!!
        val disabled = newAdmin(enabled = false).id!!
        val expected = listOf(a, b, c).sortedBy { it.toString() }

        val executor = Executors.newSingleThreadExecutor()
        try {
            tx.execute {
                val locked = adminRepository.lockActiveAdminIds()
                assertEquals(expected, locked, "enabled ids only, ascending")
                assertFalse(locked.contains(disabled))

                // A second connection must not be able to take the lock while this transaction holds it.
                val attempt = executor.submit(Callable {
                    runCatching {
                        jdbcTemplate.queryForList("SELECT id FROM admins WHERE id = ? FOR UPDATE NOWAIT", UUID::class.java, a)
                    }.exceptionOrNull()
                })
                val failure = attempt.get()
                assertNotNull(failure, "the locked row must not be lockable from another transaction")
                assertTrue(failure is DataAccessException, "got $failure")

                // The disabled row was not locked.
                val free = executor.submit(Callable {
                    jdbcTemplate.queryForList("SELECT id FROM admins WHERE id = ? FOR UPDATE NOWAIT", UUID::class.java, disabled)
                }).get()
                assertEquals(listOf(disabled), free)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `findByEmailForUpdate and findByIdForUpdate return the admin under a lock`() {
        val admin = newAdmin(email = "locked@example.com")
        tx.execute {
            assertEquals(admin.id, adminRepository.findByEmailForUpdate("locked@example.com")!!.id)
            assertEquals("locked@example.com", adminRepository.findByIdForUpdate(admin.id!!)!!.email)
            assertNull(adminRepository.findByEmailForUpdate("missing@example.com"))
        }
    }

    @Test
    fun `simple finders and counters work`() {
        val first = newAdmin(email = "a-first@example.com")
        newAdmin(email = "b-second@example.com", enabled = false)

        assertTrue(adminRepository.existsByEmail("a-first@example.com"))
        assertFalse(adminRepository.existsByEmail("nobody@example.com"))
        assertEquals(1L, adminRepository.countByEnabledTrue())
        assertEquals(2, adminRepository.findAllByOrderByCreatedAtAsc().size)
        assertEquals(first.id, adminRepository.findByEmail("a-first@example.com")!!.id)
    }

    // ---- applyEnvTotpRecovery ----

    @Test
    fun `applyEnvTotpRecovery applies once per request id and clears the TOTP state`() {
        val admin = newAdmin()
        val id = admin.id!!
        jdbcTemplate.update(
            "UPDATE admins SET totp_secret_enc = 'enc', totp_confirmed_at = ?, totp_last_used_step = 77 WHERE id = ?",
            java.sql.Timestamp.from(now), id
        )

        assertEquals(1, tx.execute { adminRepository.applyEnvTotpRecovery(id, "req-1", now) })
        val after = adminRepository.findById(id).orElseThrow()
        assertNull(after.totpSecretEnc)
        assertNull(after.totpConfirmedAt)
        assertNull(after.totpLastUsedStep)
        assertEquals("req-1", after.recoveryRequestId)

        assertEquals(0, tx.execute { adminRepository.applyEnvTotpRecovery(id, "req-1", now) }, "same request id is a no-op")
        assertEquals(1, tx.execute { adminRepository.applyEnvTotpRecovery(id, "req-2", now) }, "a new request id applies again")
        assertEquals("req-2", adminRepository.findById(id).orElseThrow().recoveryRequestId)
    }

    // ---- sessions ----

    @Test
    fun `findLiveAdminEmail returns the email only for a live session of an enabled admin`() {
        val admin = newAdmin(email = "live@example.com")
        val adminId = admin.id!!

        val live = newSession(adminId)
        assertEquals("live@example.com", sessionRepository.findLiveAdminEmail(adminId, live.id!!, now))

        val boundary = newSession(adminId, expiresAt = now)
        assertNull(sessionRepository.findLiveAdminEmail(adminId, boundary.id!!, now), "expires_at == now is not live")

        val expired = newSession(adminId, expiresAt = now.minusSeconds(1))
        assertNull(sessionRepository.findLiveAdminEmail(adminId, expired.id!!, now))

        val revoked = newSession(adminId, revokedAt = now.minusSeconds(5))
        assertNull(sessionRepository.findLiveAdminEmail(adminId, revoked.id!!, now))

        assertNull(sessionRepository.findLiveAdminEmail(UUID.randomUUID(), live.id!!, now), "admin id must match the session")

        jdbcTemplate.update("UPDATE admins SET enabled = false WHERE id = ?", adminId)
        assertNull(sessionRepository.findLiveAdminEmail(adminId, live.id!!, now), "a disabled admin has no live session")
    }

    @Test
    fun `revokeAllForAdmin counts only previously unrevoked sessions and revokeSession is single shot`() {
        val adminId = newAdmin().id!!
        val otherAdminId = newAdmin().id!!
        val s1 = newSession(adminId)
        newSession(adminId)
        newSession(adminId, revokedAt = now.minusSeconds(60))
        val other = newSession(otherAdminId)

        assertEquals(1, tx.execute { sessionRepository.revokeSession(s1.id!!, now, "LOGOUT") })
        assertEquals(0, tx.execute { sessionRepository.revokeSession(s1.id!!, now, "LOGOUT") }, "already revoked")

        assertEquals(1, tx.execute { sessionRepository.revokeAllForAdmin(adminId, now, "DISABLED") },
            "only the one remaining unrevoked session is counted")
        assertEquals(0, tx.execute { sessionRepository.revokeAllForAdmin(adminId, now, "DISABLED") })

        assertNotNull(sessionRepository.findLiveAdminEmail(otherAdminId, other.id!!, now), "other admins are untouched")
        assertEquals(
            "LOGOUT",
            jdbcTemplate.queryForObject("SELECT revoked_reason FROM admin_sessions WHERE id = ?", String::class.java, s1.id)
        )
    }
}
