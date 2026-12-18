package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import java.util.UUID

/**
 * WR-01 (Phase 20 review, tech debt of v2.3): SanctionService.lift must take the users-row lock itself, like ban, instead
 * of relying on a caller-held lock. Both lock orders are forced at service level (no admin wrapper): a racing ban must
 * wait for a lift and then append a NEW BAN (not be answered with the BAN the lift is about to lift), and a racing lift
 * must wait for a ban and then lift it. Not @Transactional on purpose: the race only exists across separately committed
 * transactions.
 */
@SpringBootTest
class SanctionLiftBanRaceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val adminId: UUID = UUID.randomUUID()
    private lateinit var support: LockRaceSupport

    @BeforeEach
    fun setUpSupport() {
        support = LockRaceSupport(transactionManager, jdbcTemplate)
    }

    private fun newUser(): User =
        userRepository.save(User(email = "lift-race-${UUID.randomUUID()}@example.com", passwordHash = "x"))

    private fun sanctionRows(userId: UUID): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ?", Int::class.java, userId)!!

    private fun openBanRows(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN' AND lifted_at IS NULL",
        Int::class.java, userId
    )!!

    private fun liftedAt(sanctionId: UUID): Any? = jdbcTemplate.queryForList(
        "SELECT lifted_at FROM user_sanctions WHERE id = ?", sanctionId
    ).single()["lifted_at"]

    /** Every denylist row as (email_hash, source_sanction_id). */
    private fun denylistRows(): List<Pair<String, UUID>> =
        jdbcTemplate.queryForList("SELECT email_hash, source_sanction_id FROM banned_emails").map {
            it["email_hash"] as String to it["source_sanction_id"] as UUID
        }

    /** The contender must have waited on the lock statement itself, not on a later UPDATE of the users row. */
    private fun <T> assertWaitedOnLockStatement(outcome: LockRaceSupport.RaceOutcome<T>) {
        assertTrue(outcome.result.isSuccess, "contender failed: ${outcome.result.exceptionOrNull()}")
        assertTrue(outcome.blocked, "the contender was never blocked while the holder held the users row")
        assertTrue(
            outcome.blockedOn.any { it.lowercase().contains("for no key update") },
            "the contender must wait on the lock statement (FOR NO KEY UPDATE), but was blocked on: ${outcome.blockedOn}"
        )
    }

    @Test
    fun `lift holding the users-row lock makes a racing ban wait and then append a new BAN`() {
        val user = newUser()
        val userId = user.id!!
        val first = sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM)
        // The denylist table is shared by every test of the class, so only the rows of this user are asserted below.

        val outcome = support.holdThenRace(
            holder = { assertEquals(1, sanctionService.lift(userId, adminId)) },
            contender = { sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM) }
        )

        assertWaitedOnLockStatement(outcome)
        val second = outcome.result.getOrThrow()
        assertNotEquals(first.id, second.id, "the racing ban must append a new BAN, not return the one that was lifted")
        assertEquals(2, sanctionRows(userId))
        assertEquals(1, openBanRows(userId))
        assertNotNull(liftedAt(first.id!!), "the first BAN must be lifted")
        val rows = denylistRows().filter { it.first == bannedEmailService.hash(user.email) }
        assertEquals(1, rows.size, "exactly one denylist row for the mailbox: $rows")
        assertEquals(second.id, rows.single().second, "the denylist row must belong to the new BAN")
    }

    @Test
    fun `ban holding the users-row lock makes a racing lift wait and then lift that BAN`() {
        val user = newUser()
        val userId = user.id!!

        val outcome = support.holdThenRace(
            holder = { sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM) },
            contender = { sanctionService.lift(userId, adminId) }
        )

        assertWaitedOnLockStatement(outcome)
        assertEquals(1, outcome.result.getOrThrow(), "the racing lift must lift the BAN the holder committed")
        assertEquals(0, openBanRows(userId))
        assertEquals(1, sanctionRows(userId))
        val banId = jdbcTemplate.queryForObject(
            "SELECT id FROM user_sanctions WHERE user_id = ?", UUID::class.java, userId
        )!!
        assertNotNull(liftedAt(banId), "the BAN must be lifted")
        assertTrue(
            denylistRows().none { it.first == bannedEmailService.hash(user.email) },
            "the lifted BAN must release its denylist row"
        )
    }
}
