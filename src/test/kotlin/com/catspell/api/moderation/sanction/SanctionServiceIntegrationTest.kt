package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.RefreshToken
import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.chat.model.Conversation
import com.catspell.api.chat.model.ConversationRepository
import com.catspell.api.chat.model.Message
import com.catspell.api.chat.model.MessageRepository
import com.catspell.api.discovery.model.Swipe
import com.catspell.api.discovery.model.SwipeRepository
import com.catspell.api.match.model.Match
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.push.model.DeviceToken
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.model.Platform
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Enforcement core integration tests (SANC-02, SANC-03, SANC-05, SANC-06). Not @Transactional on purpose: the gate
 * eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
class SanctionServiceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var refreshTokenRepository: RefreshTokenRepository
    @Autowired lateinit var userSanctionRepository: UserSanctionRepository

    @Autowired lateinit var matchRepository: MatchRepository
    @Autowired lateinit var swipeRepository: SwipeRepository
    @Autowired lateinit var conversationRepository: ConversationRepository
    @Autowired lateinit var messageRepository: MessageRepository
    @Autowired lateinit var deviceTokenRepository: DeviceTokenRepository
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var clock: Clock

    private lateinit var actions: SanctionActions
    private val adminId: UUID = UUID.randomUUID()

    @BeforeEach
    fun setUpActions() {
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    private fun newMatch(a: User, b: User, ended: Boolean = false): Match =
        matchRepository.save(
            Match(user1 = a, user2 = b).also { if (ended) { it.endedAt = Instant.now(); it.endedReason = "UNMATCH" } }
        )

    private fun newSwipe(from: User, to: User): Swipe =
        swipeRepository.save(Swipe(swiper = from, targetUser = to, action = "LIKE"))

    private fun newDeviceToken(user: User): DeviceToken =
        deviceTokenRepository.save(DeviceToken(userId = user.id!!, deviceId = "dev-${UUID.randomUUID()}", token = "tok", platform = Platform.ANDROID))

    private fun tokenSnapshot(user: User) =
        deviceTokenRepository.findAll().filter { it.userId == user.id }.map { Triple(it.id, it.active, it.token) }

    private fun newUser(): User = userRepository.save(User(email = "u-${UUID.randomUUID()}@example.com", passwordHash = "x"))

    private fun newToken(user: User): RefreshToken = refreshTokenRepository.save(
        RefreshToken(user = user, token = UUID.randomUUID().toString(), expiresAt = Instant.now().plus(7, ChronoUnit.DAYS))
    )

    private fun inOneHour(): Instant = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS)

    @Test
    fun `suspend is visible to the gate as soon as the call returns even when absence was cached`() {
        val user = newUser()
        assertNull(gate.restrictionOf(user.id!!))
        val endsAt = inOneHour()

        sanctionService.suspend(user.id!!, adminId, endsAt, SanctionReasonCode.HARASSMENT)

        val restriction = gate.restrictionOf(user.id!!)
        assertNotNull(restriction)
        assertEquals(SanctionType.SUSPENSION, restriction!!.type)
        assertEquals(SanctionReasonCode.HARASSMENT, restriction.reasonCode)
        assertEquals(endsAt, restriction.endsAt!!.truncatedTo(ChronoUnit.MILLIS))
    }

    @Test
    fun `suspend revokes every refresh token of the user and no other user's tokens`() {
        val target = newUser()
        val other = newUser()
        val targetTokens = listOf(newToken(target), newToken(target))
        val otherToken = newToken(other)

        sanctionService.suspend(target.id!!, adminId, inOneHour(), SanctionReasonCode.SPAM)

        targetTokens.forEach { assertTrue(refreshTokenRepository.findById(it.id!!).get().revoked) }
        assertEquals(false, refreshTokenRepository.findById(otherToken.id!!).get().revoked)
    }

    @Test
    fun `suspend with an end instant that is not in the future is rejected and changes nothing`() {
        val user = newUser()
        assertNull(gate.restrictionOf(user.id!!))

        assertThrows<IllegalArgumentException> {
            sanctionService.suspend(user.id!!, adminId, Instant.now().minusSeconds(1), SanctionReasonCode.SPAM)
        }

        assertEquals(0, userSanctionRepository.count())
        assertNull(gate.restrictionOf(user.id!!))
    }

    @Test
    fun `suspend with reason text over 1000 characters is rejected`() {
        val user = newUser()

        assertThrows<IllegalArgumentException> {
            sanctionService.suspend(user.id!!, adminId, inOneHour(), SanctionReasonCode.SPAM, reasonText = "x".repeat(1001))
        }

        assertEquals(0, userSanctionRepository.count())
    }

    @Test
    fun `two suspensions append two rows and the gate reports the later end`() {
        val user = newUser()
        val sooner = inOneHour()
        val later = sooner.plus(2, ChronoUnit.HOURS)

        sanctionService.suspend(user.id!!, adminId, later, SanctionReasonCode.SPAM)
        sanctionService.suspend(user.id!!, adminId, sooner, SanctionReasonCode.HARASSMENT)

        assertEquals(2, userSanctionRepository.count())
        assertEquals(later, gate.restrictionOf(user.id!!)!!.endsAt!!.truncatedTo(ChronoUnit.MILLIS))
    }

    @Test
    fun `ban ends every active match with reason BAN clears the pair swipes and revokes tokens`() {
        val banned = newUser()
        val friendA = newUser()
        val friendB = newUser()
        val oldFriend = newUser()
        val matchA = newMatch(banned, friendA)
        val matchB = newMatch(friendB, banned)
        val ended = newMatch(banned, oldFriend, ended = true)
        val endedAtBefore = ended.endedAt
        newSwipe(banned, friendA)
        newSwipe(friendA, banned)
        val token = newToken(banned)

        actions.ban(banned.id!!)

        listOf(matchA, matchB).forEach {
            val reloaded = matchRepository.findById(it.id!!).get()
            assertNotNull(reloaded.endedAt)
            assertEquals("BAN", reloaded.endedReason)
        }
        val endedReloaded = matchRepository.findById(ended.id!!).get()
        assertEquals("UNMATCH", endedReloaded.endedReason)
        assertEquals(endedAtBefore?.truncatedTo(ChronoUnit.MILLIS), endedReloaded.endedAt?.truncatedTo(ChronoUnit.MILLIS))
        assertEquals(0, swipeRepository.count())
        assertTrue(refreshTokenRepository.findById(token.id!!).get().revoked)
    }

    @Test
    fun `ban denies the account email in original upper-case and plus-tag spellings`() {
        val user = userRepository.save(User(email = "someone@example.com", passwordHash = "x"))

        actions.ban(user.id!!)

        assertTrue(bannedEmailService.isDenied("someone@example.com"))
        assertTrue(bannedEmailService.isDenied("SOMEONE@EXAMPLE.COM"))
        assertTrue(bannedEmailService.isDenied("someone+promo@example.com"))
    }

    @Test
    fun `banning an already banned user is idempotent`() {
        val user = newUser()

        val first = actions.ban(user.id!!)
        val second = actions.ban(user.id!!)

        assertEquals(first.id, second.id)
        assertEquals(1, userSanctionRepository.count())
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails", Int::class.java))
    }

    @Test
    fun `lifting a ban stamps the row releases the denylist clears the gate and never restores matches`() {
        val user = userRepository.save(User(email = "lifted@example.com", passwordHash = "x"))
        val friend = newUser()
        val match = newMatch(user, friend)
        val ban = actions.ban(user.id!!)
        assertNotNull(gate.restrictionOf(user.id!!))

        val lifted = actions.lift(user.id!!)

        assertEquals(1, lifted)
        val row = userSanctionRepository.findById(ban.id!!).get()
        assertNotNull(row.liftedAt)
        assertEquals(actions.adminId, row.liftedByAdminId)
        assertFalse(bannedEmailService.isDenied("lifted@example.com"))
        assertNull(gate.restrictionOf(user.id!!))
        val reloaded = matchRepository.findById(match.id!!).get()
        assertNotNull(reloaded.endedAt)
        assertEquals("BAN", reloaded.endedReason)
    }

    @Test
    fun `lift called twice lifts once and then nothing`() {
        val user = newUser()
        actions.ban(user.id!!)

        assertEquals(1, actions.lift(user.id!!))
        assertEquals(0, actions.lift(user.id!!))
        assertEquals(1, userSanctionRepository.count())
    }

    @Test
    fun `suspend leaves matches swipes conversations and messages untouched and expiry restores visibility`() {
        val user = newUser()
        val friend = newUser()
        val match = newMatch(user, friend)
        newSwipe(user, friend)
        val conversation = conversationRepository.save(Conversation(match = match))
        messageRepository.save(Message(conversation = conversation, sender = friend, content = "hi"))

        actions.suspend(user.id!!)

        val reloaded = matchRepository.findById(match.id!!).get()
        assertNull(reloaded.endedAt)
        assertNull(reloaded.endedReason)
        assertEquals(1, swipeRepository.count())
        assertEquals(1, conversationRepository.count())
        assertEquals(1, messageRepository.count())
        assertNotNull(gate.restrictionOf(user.id!!))

        actions.expire(user.id!!)

        assertNull(gate.restrictionOf(user.id!!))
        assertNull(matchRepository.findById(match.id!!).get().endedAt)
    }

    @Test
    fun `ban over an open suspension wins and one lift clears both rows`() {
        val user = newUser()
        actions.suspend(user.id!!)

        actions.ban(user.id!!)

        assertEquals(SanctionType.BAN, gate.restrictionOf(user.id!!)!!.type)
        assertEquals(2, actions.lift(user.id!!))
        assertNull(gate.restrictionOf(user.id!!))
    }

    @Test
    fun `lift ignores a suspension that already expired`() {
        val user = newUser()
        val suspension = actions.suspend(user.id!!)
        actions.expire(user.id!!)

        assertEquals(0, actions.lift(user.id!!))
        assertNull(userSanctionRepository.findById(suspension.id!!).get().liftedAt)
    }

    @Test
    fun `device tokens are unchanged by suspend ban and lift`() {
        val user = newUser()
        newDeviceToken(user)
        newDeviceToken(user)
        val before = tokenSnapshot(user).toSet()

        actions.suspend(user.id!!)
        assertEquals(before, tokenSnapshot(user).toSet())
        actions.ban(user.id!!)
        assertEquals(before, tokenSnapshot(user).toSet())
        actions.lift(user.id!!)
        assertEquals(before, tokenSnapshot(user).toSet())
    }
}
