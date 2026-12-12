package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.match.model.Match
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * WR-02: concurrent SanctionService.ban calls for one user must leave exactly one open BAN row, one denylist effect
 * and one match teardown, and every caller must get the same sanction back. Not @Transactional on purpose: the race
 * only exists across real, separately committed transactions. This default test schema has no unique index (Hibernate
 * create-drop), so these cases prove the service-level serialization; the Flyway-built schema is covered in
 * UserSanctionMigrationTest.
 */
@SpringBootTest
class SanctionConcurrentBanIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var matchRepository: MatchRepository
    @Autowired lateinit var bannedEmailService: BannedEmailService

    private fun newUser(): User =
        userRepository.save(User(email = "u-${UUID.randomUUID()}@example.com", passwordHash = "x"))

    private fun newActiveMatch(a: User, b: User): Match {
        val (low, high) = if (a.id!! < b.id!!) a to b else b to a
        return matchRepository.save(Match(user1 = low, user2 = high))
    }

    private fun <T> runConcurrently(n: Int, task: () -> T): List<Result<T>> {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(n)
        try {
            val futures = (1..n).map {
                pool.submit(Callable {
                    start.await()
                    runCatching { task() }
                })
            }
            start.countDown()
            return futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun sanctionRows(userId: UUID): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ?", Int::class.java, userId)!!

    private fun openBanRows(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN' AND lifted_at IS NULL",
        Int::class.java, userId
    )!!

    private fun denylistRows(email: String): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, bannedEmailService.hash(email)
    )!!

    private fun raceBan(callers: Int, rounds: Int) {
        repeat(rounds) { round ->
            val target = newUser()
            val peer = newUser()
            val match = newActiveMatch(target, peer)
            val admin = UUID.randomUUID()

            val results = runConcurrently(callers) {
                sanctionService.ban(target.id!!, admin, SanctionReasonCode.SPAM)
            }

            val failures = results.mapNotNull { it.exceptionOrNull() }
            assertTrue(failures.isEmpty(), "round $round: no call may throw but got $failures")
            val ids = results.map { it.getOrThrow().id }
            assertEquals(1, ids.toSet().size, "round $round: every caller must get the same sanction id but got $ids")
            assertEquals(1, openBanRows(target.id!!), "round $round: exactly one open BAN row")
            assertEquals(1, sanctionRows(target.id!!), "round $round: exactly one sanction row in total")
            assertEquals(1, denylistRows(target.email), "round $round: exactly one banned_emails row for the mailbox")
            val ended = matchRepository.findById(match.id!!).orElseThrow()
            assertNotNull(ended.endedAt, "round $round: the match must be ended")
            assertEquals("BAN", ended.endedReason)
        }
    }

    @Test
    fun `two concurrent bans of one user leave exactly one open BAN and the same id for both callers`() {
        raceBan(callers = 2, rounds = 15)
    }

    @Test
    fun `three concurrent bans of one user leave exactly one open BAN and the same id for all callers`() {
        raceBan(callers = 3, rounds = 5)
    }

    @Test
    fun `concurrent bans of two different users are independent and each leaves one open BAN`() {
        repeat(5) {
            val first = newUser()
            val second = newUser()
            val admin = UUID.randomUUID()
            val targets = listOf(first, second)
            val iterator = java.util.concurrent.atomic.AtomicInteger(0)

            val results: List<Result<UserSanction>> = runConcurrently(2) {
                sanctionService.ban(targets[iterator.getAndIncrement()].id!!, admin, SanctionReasonCode.SPAM)
            }

            assertTrue(results.all { it.isSuccess }, "both bans must succeed but got $results")
            val ids = results.map { it.getOrThrow().id }
            assertEquals(2, ids.toSet().size, "different users must get different sanctions")
            targets.forEach { assertEquals(1, openBanRows(it.id!!)) }
        }
    }

    @Test
    fun `ban of an unknown user id throws ResourceNotFoundException and writes nothing`() {
        assertThrows<ResourceNotFoundException> {
            sanctionService.ban(UUID.randomUUID(), UUID.randomUUID(), SanctionReasonCode.SPAM)
        }
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_sanctions", Int::class.java))
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails", Int::class.java))
    }

    @Test
    fun `ban then lift then ban again appends a second BAN row and only one is open`() {
        val user = newUser()
        val admin = UUID.randomUUID()

        val first = sanctionService.ban(user.id!!, admin, SanctionReasonCode.SPAM)
        assertEquals(1, sanctionService.lift(user.id!!, admin))
        val second = sanctionService.ban(user.id!!, admin, SanctionReasonCode.SPAM)

        assertNotEquals(first.id, second.id)
        assertEquals(2, sanctionRows(user.id!!))
        assertEquals(1, openBanRows(user.id!!))
    }
}
