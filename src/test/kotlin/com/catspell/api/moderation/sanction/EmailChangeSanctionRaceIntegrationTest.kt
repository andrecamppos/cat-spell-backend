package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.EmailChangeRequest
import com.catspell.api.auth.model.EmailChangeRequestRepository
import com.catspell.api.auth.model.RefreshToken
import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.auth.service.AuthService
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.util.HexFormat
import java.util.UUID

/**
 * CR-01 (Phase 20 review, tech debt of v2.3): AuthService.confirmEmailChange must serialize with admin ban, suspend and
 * lift on the users row and decide the denylist write from user_sanctions, never from the 60 s AccountAccessGate cache.
 * Not @Transactional on purpose: the gate is evicted AFTER_COMMIT, which never fires inside a test-managed transaction,
 * and the race only exists across separately committed transactions.
 */
@SpringBootTest
class EmailChangeSanctionRaceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var emailChangeRequestRepository: EmailChangeRequestRepository
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var userSanctionRepository: UserSanctionRepository
    @Autowired lateinit var refreshTokenRepository: RefreshTokenRepository
    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val adminId: UUID = UUID.randomUUID()
    private lateinit var support: LockRaceSupport

    @BeforeEach
    fun setUpSupport() {
        support = LockRaceSupport(transactionManager, jdbcTemplate)
    }

    // ---- helpers ----

    private fun randomAddress(prefix: String): String = "$prefix-${UUID.randomUUID()}@example.com"

    private fun newUser(email: String = randomAddress("race-old")): User =
        userRepository.save(User(email = email, passwordHash = "x"))

    private fun sha256Hex(raw: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))

    private fun pendingEmailChange(userId: UUID, newEmail: String, rawToken: String) {
        emailChangeRequestRepository.save(
            EmailChangeRequest(
                user = userRepository.findById(userId).get(),
                newEmail = newEmail,
                tokenHash = sha256Hex(rawToken),
                expiresAt = clock.instant().plus(Duration.ofHours(1))
            )
        )
    }

    private fun emailOf(userId: UUID): String =
        jdbcTemplate.queryForObject("SELECT email FROM users WHERE id = ?", String::class.java, userId)!!

    private fun usedAtOf(rawToken: String): Any? = jdbcTemplate.queryForList(
        "SELECT used_at FROM email_change_requests WHERE token_hash = ?", sha256Hex(rawToken)
    ).single()["used_at"]

    /** Every denylist row as (email_hash, source_sanction_id). */
    private fun denylistRows(): List<Pair<String, UUID>> =
        jdbcTemplate.queryForList("SELECT email_hash, source_sanction_id FROM banned_emails").map {
            it["email_hash"] as String to it["source_sanction_id"] as UUID
        }

    private fun openSanctionCount(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND lifted_at IS NULL", Int::class.java, userId
    )!!

    private fun activeRefreshTokenCount(userId: UUID): Int = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ? AND revoked = false", Int::class.java, userId
    )!!

    private fun seedRefreshToken(userId: UUID) {
        refreshTokenRepository.save(
            RefreshToken(
                user = userRepository.findById(userId).get(),
                token = UUID.randomUUID().toString(),
                expiresAt = clock.instant().plus(Duration.ofDays(1))
            )
        )
    }

    private fun openBanId(userId: UUID): UUID = jdbcTemplate.queryForObject(
        "SELECT id FROM user_sanctions WHERE user_id = ? AND type = 'BAN' AND lifted_at IS NULL",
        UUID::class.java, userId
    )!!

    /** Mirrors AdminModerationActions.lift (lock the users row, then delegate), so these tests do not need plan 23.1-02. */
    private fun liftLikeAdminWrapper(userId: UUID): Int = support.inTx {
        userRepository.lockById(userId)
        sanctionService.lift(userId, adminId)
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

    // ---- stale cache: the write decision must come from the database ----

    @Test
    fun `a BAN cached on this instance but lifted elsewhere does not denylist the swapped mailbox`() {
        val newEmail = randomAddress("race-new")
        val user = newUser()
        val userId = user.id!!
        pendingEmailChange(userId, newEmail, "s1-token")

        val ban = sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM)
        // Another instance lifts it: no event reaches this instance, so its gate entry is never evicted.
        assertEquals(SanctionType.BAN, gate.restrictionOf(userId)?.type)
        jdbcTemplate.update(
            "UPDATE user_sanctions SET lifted_at = ? WHERE id = ?", Timestamp.from(clock.instant()), ban.id
        )
        jdbcTemplate.update("DELETE FROM banned_emails WHERE source_sanction_id = ?", ban.id)
        assertEquals(
            SanctionType.BAN, gate.restrictionOf(userId)?.type,
            "precondition: the cached BAN must be stale"
        )

        authService.confirmEmailChange("s1-token")

        assertEquals(newEmail, emailOf(userId))
        assertNotNull(usedAtOf("s1-token"))
        assertTrue(denylistRows().isEmpty(), "no orphan banned_emails row may be owned by a lifted sanction: ${denylistRows()}")
    }

    @Test
    fun `a BAN written elsewhere while this instance cached no restriction still denylists the swapped mailbox`() {
        val oldEmail = randomAddress("race-old")
        val newEmail = randomAddress("race-new")
        val userId = newUser(oldEmail).id!!
        pendingEmailChange(userId, newEmail, "s2-token")

        // This instance caches "no restriction" ...
        assertEquals(null, gate.restrictionOf(userId))
        // ... then another instance bans the user: no event reaches this instance, so the cached entry stays.
        val ban = userSanctionRepository.save(
            UserSanction(
                userId = userId,
                type = SanctionType.BAN,
                reasonCode = SanctionReasonCode.SPAM,
                startsAt = clock.instant().minusSeconds(5),
                createdByAdminId = UUID.randomUUID()
            )
        )
        bannedEmailService.deny(oldEmail, userId, ban.id!!)
        assertEquals(null, gate.restrictionOf(userId), "precondition: the cached entry must be stale")

        authService.confirmEmailChange("s2-token")

        assertEquals(newEmail, emailOf(userId))
        assertTrue(bannedEmailService.isDenied(newEmail), "the new mailbox must be denied under the BAN written elsewhere")
        val owner = jdbcTemplate.queryForObject(
            "SELECT source_sanction_id FROM banned_emails WHERE email_hash = ?",
            UUID::class.java, bannedEmailService.hash(newEmail)
        )
        assertEquals(ban.id, owner)
    }

    // ---- forced interleavings (CR-01): the contender must wait on the users-row lock statement ----

    @Test
    fun `confirm-vs-ban - ban holds the lock and the confirm waits on it then denies both mailboxes under the BAN`() {
        val oldEmail = randomAddress("race-old")
        val newEmail = randomAddress("race-new")
        val userId = newUser(oldEmail).id!!
        seedRefreshToken(userId)
        pendingEmailChange(userId, newEmail, "cvb-token")

        val outcome = support.holdThenRace(
            holder = { sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM) },
            contender = { authService.confirmEmailChange("cvb-token") }
        )

        assertWaitedOnLockStatement(outcome)
        assertEquals(newEmail, emailOf(userId))
        assertNotNull(usedAtOf("cvb-token"))
        assertEquals(0, activeRefreshTokenCount(userId))
        val banId = openBanId(userId)
        val rows = denylistRows()
        assertEquals(2, rows.size, "rows: $rows")
        assertEquals(
            setOf(bannedEmailService.hash(oldEmail), bannedEmailService.hash(newEmail)),
            rows.map { it.first }.toSet()
        )
        assertTrue(rows.all { it.second == banId }, "every row must be owned by the open BAN $banId: $rows")
    }

    @Test
    fun `ban-vs-confirm - confirm holds the lock and the ban waits on it then owns every denylist row`() {
        val oldEmail = randomAddress("race-old")
        val newEmail = randomAddress("race-new")
        val userId = newUser(oldEmail).id!!
        seedRefreshToken(userId)
        pendingEmailChange(userId, newEmail, "bvc-token")

        val outcome = support.holdThenRace(
            holder = { authService.confirmEmailChange("bvc-token") },
            contender = { sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM) }
        )

        assertWaitedOnLockStatement(outcome)
        assertEquals(newEmail, emailOf(userId))
        assertNotNull(usedAtOf("bvc-token"))
        assertEquals(1, openSanctionCount(userId))
        assertTrue(bannedEmailService.isDenied(newEmail))
        val banId = openBanId(userId)
        val rows = denylistRows()
        assertTrue(rows.isNotEmpty() && rows.all { it.second == banId }, "every row must be owned by the open BAN $banId: $rows")
    }

    @Test
    fun `confirm-vs-lift - lift holds the lock and the confirm waits on it then leaves no orphan denylist row`() {
        val oldEmail = randomAddress("race-old")
        val newEmail = randomAddress("race-new")
        val userId = newUser(oldEmail).id!!
        sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM)
        pendingEmailChange(userId, newEmail, "cvl-token")

        val outcome = support.holdThenRace(
            holder = { liftLikeAdminWrapper(userId) },
            contender = { authService.confirmEmailChange("cvl-token") }
        )

        assertWaitedOnLockStatement(outcome)
        assertEquals(newEmail, emailOf(userId))
        assertNotNull(usedAtOf("cvl-token"))
        assertEquals(0, openSanctionCount(userId))
        assertTrue(denylistRows().isEmpty(), "a lifted BAN must own no banned_emails row: ${denylistRows()}")
    }

    @Test
    fun `lift-vs-confirm - confirm holds the lock and the lift waits on it then releases the new mailbox row too`() {
        val oldEmail = randomAddress("race-old")
        val newEmail = randomAddress("race-new")
        val userId = newUser(oldEmail).id!!
        sanctionService.ban(userId, adminId, SanctionReasonCode.SPAM)
        pendingEmailChange(userId, newEmail, "lvc-token")

        val outcome = support.holdThenRace(
            holder = { authService.confirmEmailChange("lvc-token") },
            contender = { liftLikeAdminWrapper(userId) }
        )

        assertWaitedOnLockStatement(outcome)
        assertEquals(1, outcome.result.getOrThrow())
        assertEquals(newEmail, emailOf(userId))
        assertEquals(0, openSanctionCount(userId))
        assertTrue(denylistRows().isEmpty(), "the lift must have seen and released the new mailbox row: ${denylistRows()}")
    }
}
