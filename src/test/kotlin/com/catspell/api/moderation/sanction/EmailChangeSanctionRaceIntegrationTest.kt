package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.EmailChangeRequest
import com.catspell.api.auth.model.EmailChangeRequestRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.auth.service.AuthService
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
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

    private val adminId: UUID = UUID.randomUUID()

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
}
