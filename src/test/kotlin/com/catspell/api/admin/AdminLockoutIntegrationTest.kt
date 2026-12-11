package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.auth.AdminLockoutPolicy
import com.catspell.api.admin.auth.TotpService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ADM-08 / D-12: five failures inside a 15-minute window lock the account for 30 minutes. Every time-dependent case
 * moves the shared MutableClock; counters and audit rows are read straight from the database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminLockoutIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService

    private val correct = AdminTestSupport.DEFAULT_PASSWORD
    private val wrong = "Wrong-Password-123"

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    /** Performs one login and returns the HTTP status. */
    private fun attempt(email: String, password: String): Int =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("email" to email, "password" to password)))
        ).andReturn().response.status

    private fun attemptBody(email: String, password: String): String =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("email" to email, "password" to password)))
        ).andReturn().response.contentAsString

    private fun failedAttempts(email: String): Int =
        jdbcTemplate.queryForObject("SELECT failed_attempts FROM admins WHERE email = ?", Int::class.java, email)!!

    private fun windowStart(email: String): Instant? =
        jdbcTemplate.queryForObject(
            "SELECT failure_window_started_at FROM admins WHERE email = ?", Timestamp::class.java, email
        )?.toInstant()

    private fun lockedUntil(email: String): Instant? =
        jdbcTemplate.queryForObject("SELECT locked_until FROM admins WHERE email = ?", Timestamp::class.java, email)
            ?.toInstant()

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun seed(email: String = "ops@example.com") =
        support.createAdmin(email = email, totpSecret = totpService.generateSecret())

    private fun failTimes(email: String, times: Int) {
        repeat(times) { assertEquals(401, attempt(email, wrong)) }
    }

    @Test
    fun `four failures do not lock and the fifth does`() {
        seed()
        for (expected in 1..4) {
            assertEquals(401, attempt("ops@example.com", wrong))
            assertEquals(expected, failedAttempts("ops@example.com"))
            assertNull(lockedUntil("ops@example.com"))
        }
        assertEquals(0, auditCount("ADMIN_ACCOUNT_LOCKED"))

        assertEquals(401, attempt("ops@example.com", wrong))

        assertEquals(5, failedAttempts("ops@example.com"))
        assertEquals(support.clock.instant().plus(AdminLockoutPolicy.LOCK_DURATION), lockedUntil("ops@example.com"))
        assertEquals(5, auditCount("ADMIN_LOGIN_FAILED"))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
        val lockRow = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_ACCOUNT_LOCKED'")
        assertEquals("FAILURE", lockRow["outcome"])
        assertTrue((lockRow["details"] as String).startsWith("locked_until="))
    }

    @Test
    fun `a locked account refuses the correct password with the same body and does not accumulate or extend`() {
        seed()
        failTimes("ops@example.com", 5)
        val lockedAt = lockedUntil("ops@example.com")
        val lockedBody = attemptBody("ops@example.com", wrong)
        support.clock.advance(Duration.ofMinutes(10))

        assertEquals(401, attempt("ops@example.com", correct))
        assertEquals(lockedBody, attemptBody("ops@example.com", correct))

        assertEquals(5, failedAttempts("ops@example.com"))
        assertEquals(lockedAt, lockedUntil("ops@example.com"))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
        val details = jdbcTemplate.queryForList(
            "SELECT details FROM admin_audit_log WHERE action = 'ADMIN_LOGIN_FAILED' ORDER BY id DESC LIMIT 1",
            String::class.java
        ).single()
        assertTrue(details?.startsWith("locked_until=") == true, "was $details")
    }

    @Test
    fun `the lock holds until exactly thirty minutes and then resets the counters`() {
        seed()
        failTimes("ops@example.com", 5)
        val lockTime = support.clock.instant()

        support.clock.set(lockTime.plusSeconds(29 * 60 + 59))
        assertEquals(401, attempt("ops@example.com", correct))
        assertEquals(5, failedAttempts("ops@example.com"))

        support.clock.set(lockTime.plus(AdminLockoutPolicy.LOCK_DURATION))
        assertEquals(200, attempt("ops@example.com", correct))
        assertEquals(0, failedAttempts("ops@example.com"))
        assertNull(windowStart("ops@example.com"))
        assertNull(lockedUntil("ops@example.com"))
    }

    @Test
    fun `the failure window is half open at exactly fifteen minutes`() {
        seed("edge@example.com")
        val first = support.clock.instant()
        failTimes("edge@example.com", 4)
        assertEquals(4, failedAttempts("edge@example.com"))

        support.clock.set(first.plus(AdminLockoutPolicy.WINDOW))
        assertEquals(401, attempt("edge@example.com", wrong))

        assertEquals(1, failedAttempts("edge@example.com"))
        assertEquals(support.clock.instant(), windowStart("edge@example.com"))
        assertNull(lockedUntil("edge@example.com"))

        seed("inside@example.com")
        val second = support.clock.instant()
        failTimes("inside@example.com", 4)
        support.clock.set(second.plusSeconds(15 * 60 - 1))
        assertEquals(401, attempt("inside@example.com", wrong))

        assertEquals(5, failedAttempts("inside@example.com"))
        assertNotNull(lockedUntil("inside@example.com"))
    }

    @Test
    fun `a correct password between failures does not reset the counter`() {
        seed()
        failTimes("ops@example.com", 4)

        assertEquals(200, attempt("ops@example.com", correct))
        assertEquals(4, failedAttempts("ops@example.com"))

        assertEquals(401, attempt("ops@example.com", wrong))
        assertEquals(5, failedAttempts("ops@example.com"))
        assertNotNull(lockedUntil("ops@example.com"))
    }

    @Test
    fun `a wrong password after the lock expired starts a fresh window at one`() {
        seed()
        failTimes("ops@example.com", 5)
        support.clock.advance(AdminLockoutPolicy.LOCK_DURATION.plusSeconds(1))

        assertEquals(401, attempt("ops@example.com", wrong))

        assertEquals(1, failedAttempts("ops@example.com"))
        assertEquals(support.clock.instant(), windowStart("ops@example.com"))
        assertNull(lockedUntil("ops@example.com"))
    }

    @Test
    fun `counters are per account and unknown emails leave no lock state`() {
        seed("one@example.com")
        seed("two@example.com")

        failTimes("one@example.com", 5)
        failTimes("ghost@example.com", 6)

        assertEquals(5, failedAttempts("one@example.com"))
        assertNotNull(lockedUntil("one@example.com"))
        assertEquals(0, failedAttempts("two@example.com"))
        assertNull(lockedUntil("two@example.com"))
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admins", Int::class.java))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
        assertEquals(6, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log WHERE attempted_email = 'ghost@example.com' AND actor_admin_id IS NULL",
            Int::class.java
        ))
    }

    @Test
    fun `five parallel wrong passwords serialize into exactly five failures and one lock`() {
        seed()
        val pool = Executors.newFixedThreadPool(5)
        val start = CountDownLatch(1)
        try {
            val futures = (1..5).map {
                pool.submit<Int> {
                    start.await()
                    attempt("ops@example.com", wrong)
                }
            }
            start.countDown()
            futures.forEach { assertEquals(401, it.get(60, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(5, failedAttempts("ops@example.com"))
        assertNotNull(lockedUntil("ops@example.com"))
        assertEquals(5, auditCount("ADMIN_LOGIN_FAILED"))
        assertEquals(1, auditCount("ADMIN_ACCOUNT_LOCKED"))
    }
}
