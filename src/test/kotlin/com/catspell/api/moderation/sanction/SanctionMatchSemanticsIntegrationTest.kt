package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.chat.model.SendMessageRequest
import com.catspell.api.chat.service.ChatService
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.push.model.DeviceToken
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.model.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID

/**
 * SANC-05 and SANC-06 end to end (D-04, D-05, D-06, D-07): the lifecycle of the sanction rows (a ban over a suspension, lazy
 * expiry, re-ban after a lift, append-only history), what a suspension and a ban do and never do to other rows, and the
 * registration denylist. The requirement text for SANC-05 could not be classified by the research probe, so the semantics
 * asserted here follow D-04 and D-05. Not @Transactional: the gate eviction runs AFTER_COMMIT, which never fires inside a
 * test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionMatchSemanticsIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var chatService: ChatService
    @Autowired lateinit var deviceTokenRepository: DeviceTokenRepository

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    // ---- helpers ----

    private fun count(sql: String, vararg args: Any): Int = jdbcTemplate.queryForObject(sql, Int::class.java, *args) ?: 0

    private fun rows(table: String): Int = count("SELECT COUNT(*) FROM $table")

    private fun userCount(): Int = rows("users")

    /** Every user_sanctions column except ends_at, so a test can prove expiry changed nothing but the helper's own update. */
    private fun sanctionSnapshot(): List<String> = jdbcTemplate.queryForList(
        """
        SELECT id::text || '|' || user_id::text || '|' || type || '|' || reason_code || '|' || starts_at::text || '|' ||
               COALESCE(lifted_at::text, 'NULL') || '|' || COALESCE(lifted_by_admin_id::text, 'NULL') || '|' ||
               created_by_admin_id::text
        FROM user_sanctions ORDER BY id
        """.trimIndent(),
        String::class.java
    ).filterNotNull()

    private fun openRows(userId: UUID, type: String): Int =
        count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = ? AND lifted_at IS NULL", userId, type)

    private fun body(result: MvcResult) = objectMapper.readTree(result.response.contentAsString)

    private fun register(email: String): MvcResult = support.register(email)

    private fun device(userId: UUID, token: String) {
        deviceTokenRepository.save(DeviceToken(userId = userId, deviceId = "dev-$token", token = token, platform = Platform.ANDROID))
    }

    private fun pairSwipes(a: UUID, b: UUID): Int = count(
        "SELECT COUNT(*) FROM swipes WHERE (swiper_id = ? AND target_user_id = ?) OR (swiper_id = ? AND target_user_id = ?)",
        a, b, b, a
    )

    // ---- (a) a ban over an open suspension ----

    @Test
    fun `a ban applied over an open suspension is the effective restriction and one lift clears both`() {
        val user = support.registerVerifiedUser("sem-over@example.com")
        actions.suspend(user.id)
        assertEquals(SanctionType.SUSPENSION, gate.restrictionOf(user.id)?.type)

        actions.ban(user.id)
        assertEquals(SanctionType.BAN, gate.restrictionOf(user.id)?.type, "the BAN wins over the open suspension")
        assertEquals(1, openRows(user.id, "SUSPENSION"))
        assertEquals(1, openRows(user.id, "BAN"))

        assertEquals(2, actions.lift(user.id), "a single lift clears both rows")
        assertEquals(0, count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND lifted_at IS NULL", user.id))
        assertEquals(2, count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND lifted_at IS NOT NULL", user.id))
        assertNull(gate.restrictionOf(user.id), "the gate reports no restriction")
        assertEquals(200, support.login(user.email).response.status)
    }

    // ---- (b) expiry is lazy ----

    @Test
    fun `an expired suspension changes no sanction row and needs no job, the gate just stops reporting it`() {
        val user = support.registerVerifiedUser("sem-lazy@example.com")
        actions.suspend(user.id)
        val before = sanctionSnapshot()
        val rowsBefore = rows("user_sanctions")
        assertEquals(SanctionType.SUSPENSION, gate.restrictionOf(user.id)?.type)

        actions.expire(user.id)

        assertEquals(before, sanctionSnapshot(), "only the helper's own ends_at update differs, no status flip")
        assertEquals(rowsBefore, rows("user_sanctions"))
        assertEquals(1, count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND lifted_at IS NULL", user.id), "lifted_at stays NULL")
        assertNull(gate.restrictionOf(user.id), "the gate no longer reports the expired suspension")
        assertEquals(200, support.login(user.email).response.status)
        assertEquals(0, actions.lift(user.id), "an expired suspension is not open, so a lift has nothing to clear")
    }

    // ---- (c) re-ban after a lift ----

    @Test
    fun `banning again after a lift creates a new BAN row and denies the email again while the first row stays lifted`() {
        val user = support.registerVerifiedUser("sem-reban@example.com")
        val first = actions.ban(user.id)
        assertTrue(bannedEmailService.isDenied(user.email))

        actions.lift(user.id)
        assertFalse(bannedEmailService.isDenied(user.email), "a lift releases the denylist row")
        val liftedSnapshot = sanctionSnapshot()

        val second = actions.ban(user.id)

        assertNotEquals(first.id, second.id, "a new BAN row, not a revival of the first")
        assertEquals(2, count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ? AND type = 'BAN'", user.id))
        assertEquals(1, openRows(user.id, "BAN"), "only the new row is open")
        assertTrue(bannedEmailService.isDenied(user.email), "the email is denied again")
        assertEquals(403, register(user.email).response.status)
        assertTrue(sanctionSnapshot().containsAll(liftedSnapshot), "append-only: the first (lifted) row is unchanged")
    }

    // ---- (d) what a sanction does and never does to other rows ----

    @Test
    fun `a suspension alters no match, swipe, conversation, message or device token row, through suspend and expiry`() {
        val a = support.setupUser("sem-d-a@example.com", "SemDA", "FEMALE", "SemDCatA")
        val b = support.setupUser("sem-d-b@example.com", "SemDB", "MALE", "SemDCatB")
        val matchId = support.matchPair(a, b)
        chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "hello"))
        device(a.id, "tok-a")
        device(b.id, "tok-b")
        val tables = listOf("matches", "swipes", "conversations", "messages", "device_tokens")
        val before = tables.associateWith { rows(it) }
        val endedBefore = count("SELECT COUNT(*) FROM matches WHERE ended_at IS NOT NULL")

        actions.suspend(b.id)
        assertEquals(before, tables.associateWith { rows(it) }, "no row count changes after suspend")
        assertEquals(endedBefore, count("SELECT COUNT(*) FROM matches WHERE ended_at IS NOT NULL"), "no match ended")

        actions.expire(b.id)
        assertEquals(before, tables.associateWith { rows(it) }, "no row count changes after expiry")
        assertEquals(endedBefore, count("SELECT COUNT(*) FROM matches WHERE ended_at IS NOT NULL"))
    }

    @Test
    fun `a ban ends only the banned user's matches and swipes and never deletes sanction, message or device token rows`() {
        val banned = support.setupUser("sem-d2-banned@example.com", "SemD2B", "MALE", "SemD2CatB")
        val peer = support.setupUser("sem-d2-peer@example.com", "SemD2P", "FEMALE", "SemD2CatP")
        val controlA = support.setupUser("sem-d2-ca@example.com", "SemD2CA", "FEMALE", "SemD2CatCA")
        val controlB = support.setupUser("sem-d2-cb@example.com", "SemD2CB", "MALE", "SemD2CatCB")
        val bannedMatch = support.matchPair(banned, peer)
        val controlMatch = support.matchPair(controlA, controlB)
        chatService.sendMessage(banned.id, SendMessageRequest(matchId = bannedMatch, content = "hello"))
        chatService.sendMessage(controlA.id, SendMessageRequest(matchId = controlMatch, content = "control"))
        device(banned.id, "tok-banned")
        device(peer.id, "tok-peer")
        val messagesBefore = rows("messages")
        val conversationsBefore = rows("conversations")
        val devicesBefore = rows("device_tokens")
        val matchesBefore = rows("matches")
        val controlSwipes = pairSwipes(controlA.id, controlB.id)
        assertTrue(pairSwipes(banned.id, peer.id) > 0, "the pair has swipes before the ban")

        actions.ban(banned.id)

        assertEquals(matchesBefore, rows("matches"), "matches are soft-ended, never deleted")
        assertEquals(1, count("SELECT COUNT(*) FROM matches WHERE id = ? AND ended_at IS NOT NULL AND ended_reason = 'BAN'", bannedMatch))
        assertEquals(0, count("SELECT COUNT(*) FROM matches WHERE id = ? AND ended_at IS NOT NULL", controlMatch), "the control match is untouched")
        assertEquals(0, pairSwipes(banned.id, peer.id), "the pair's swipes are cleared by the teardown")
        assertEquals(controlSwipes, pairSwipes(controlA.id, controlB.id), "the control pair's swipes are untouched")
        assertEquals(messagesBefore, rows("messages"), "no message deleted")
        assertEquals(conversationsBefore, rows("conversations"), "no conversation deleted")
        assertEquals(devicesBefore, rows("device_tokens"), "no device token deleted (D-10)")
        assertEquals(1, rows("user_sanctions"))

        actions.lift(banned.id)
        assertEquals(1, rows("user_sanctions"), "a lift keeps the history row")
        assertEquals(messagesBefore, rows("messages"))
        assertEquals(devicesBefore, rows("device_tokens"))
        assertEquals(1, count("SELECT COUNT(*) FROM matches WHERE id = ? AND ended_at IS NOT NULL", bannedMatch), "the match stays ended after the lift")
    }

    // ---- (e) SANC-06 end to end ----

    @Test
    fun `a banned address cannot register in any spelling, before or after the user row is deleted`() {
        val user = support.registerVerifiedUser("sem-e-person@example.com")
        actions.ban(user.id)
        val usersBefore = userCount()

        val spellings = listOf("sem-e-person@example.com", "SEM-E-PERSON@EXAMPLE.COM", "sem-e-person+tag@example.com")
        for (spelling in spellings) {
            val result = register(spelling)
            assertEquals(403, result.response.status, spelling)
            assertEquals("ACCOUNT_BANNED", body(result)["code"].asString(), spelling)
        }
        assertEquals(usersBefore, userCount(), "no users row created by a denied registration")
        assertEquals(
            register("sem-e-person@example.com").response.contentAsString,
            register("sem-e-person@example.com").response.contentAsString,
            "the answer is identical on a second attempt"
        )

        // The denylist survives deleting the user (sanction history has no cascade, so the whole users graph is truncated).
        jdbcTemplate.execute("TRUNCATE TABLE users CASCADE")
        assertEquals(0, userCount())
        for (spelling in spellings) {
            val result = register(spelling)
            assertEquals(403, result.response.status, "$spelling after the row is gone")
            assertEquals("ACCOUNT_BANNED", body(result)["code"].asString())
        }
        assertEquals(0, userCount())
    }

    @Test
    fun `after a lift the address registers again once the old user row is gone`() {
        val user = support.registerVerifiedUser("sem-e-lifted@example.com")
        actions.ban(user.id)
        assertEquals(403, register("sem-e-lifted@example.com").response.status)

        actions.lift(user.id)
        assertEquals(409, register("sem-e-lifted@example.com").response.status, "the duplicate rule applies while the row exists")

        jdbcTemplate.execute("TRUNCATE TABLE users CASCADE")
        assertEquals(201, register("sem-e-lifted@example.com").response.status, "the address is accepted once the old row is gone")
        assertEquals(1, userCount())
    }

    // ---- (f) repeated ban ----

    @Test
    fun `banning the same user repeatedly leaves exactly one open BAN row and one denylist row`() {
        val user = support.registerVerifiedUser("sem-f-repeat@example.com")

        val first = actions.ban(user.id)
        val second = actions.ban(user.id)
        val third = actions.ban(user.id)

        assertEquals(first.id, second.id)
        assertEquals(first.id, third.id)
        assertEquals(1, openRows(user.id, "BAN"))
        assertEquals(1, count("SELECT COUNT(*) FROM user_sanctions WHERE user_id = ?", user.id))
        assertEquals(1, rows("banned_emails"))
    }
}
