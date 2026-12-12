package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.chat.model.SendMessageRequest
import com.catspell.api.chat.service.ChatService
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.support.AbstractSubscribableChannel
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Acceptance matrix for SANC-02 to SANC-05 (D-04, D-05, D-08): for BOTH a suspension and a ban, every surface a viewer
 * can use to see or reach the sanctioned user answers exactly as it answers for an absent user, and nothing the viewer
 * receives hints at the sanction (SANC-04 prohibition, scanned with [FORBIDDEN_TOKENS]). A suspension restores
 * everything with the same ids; a ban restores access and candidacy only, never the matches.
 *
 * Not @Transactional: the gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionVisibilityMatrixIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var chatService: ChatService
    @Autowired lateinit var matchRepository: MatchRepository

    // SimpMessagingTemplate publishes on this channel, so a missing frame or push is observed directly at the broker.
    @Autowired @Qualifier("brokerChannel") lateinit var brokerChannel: AbstractSubscribableChannel

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    private val capturedDestinations = CopyOnWriteArrayList<String>()

    /** Every body (and every service-level error message) the viewer R received while a sanction was active. */
    private val observed = CopyOnWriteArrayList<String>()

    private val captureInterceptor = object : ChannelInterceptor {
        override fun preSend(message: Message<*>, channel: MessageChannel): Message<*> {
            SimpMessageHeaderAccessor.getDestination(message.headers)?.let { capturedDestinations.add(it) }
            return message
        }
    }

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
        capturedDestinations.clear()
        observed.clear()
        brokerChannel.addInterceptor(captureInterceptor)
    }

    @AfterEach
    fun removeBrokerCapture() {
        brokerChannel.removeInterceptor(captureInterceptor)
        capturedDestinations.clear()
    }

    private enum class Ending { EXPIRE, LIFT }

    /**
     * R is the viewer. S1 is matched with R and has a conversation with one undelivered message; S2 (cat) and S3 (human)
     * are unswiped feed candidates. X (matched, with a conversation) and Y (unswiped candidate) are healthy controls.
     */
    private class Fixture(
        val r: SanctionTestSupport.TestUser,
        val s1: SanctionTestSupport.TestUser,
        val s2: SanctionTestSupport.TestUser,
        val s3: SanctionTestSupport.TestUser,
        val x: SanctionTestSupport.TestUser,
        val y: SanctionTestSupport.TestUser,
        val matchS1: UUID,
        val matchX: UUID,
        val convS1: UUID,
        val convX: UUID,
        val s1MessageId: UUID,
        val matchedAtS1: Timestamp
    )

    // ---- viewer helpers (every response is recorded for the hint scan) ----

    private fun viewer(builder: MockHttpServletRequestBuilder): MvcResult {
        val result = mockMvc.perform(builder).andReturn()
        observed.add(result.response.contentAsString)
        return result
    }

    private fun auth(token: String) = "Bearer $token"

    private fun json(result: MvcResult): JsonNode = objectMapper.readTree(result.response.contentAsString)

    /** The response body as a map without the per-request `instance` path, so two bodies can be compared for equality. */
    private fun comparableBody(result: MvcResult): Map<*, *> {
        val body = objectMapper.readValue(result.response.contentAsString, Map::class.java).toMutableMap()
        body.remove("instance")
        return body
    }

    private fun assertSameAsAbsent(label: String, actual: MvcResult, absent: MvcResult) {
        assertEquals(404, absent.response.status, "$label: the absent control is a 404")
        assertEquals(absent.response.status, actual.response.status, "$label: status")
        assertEquals(comparableBody(absent), comparableBody(actual), "$label: status, title, detail and key set equal the absent body")
    }

    private fun feedIds(f: Fixture): Set<UUID> {
        val result = viewer(get("/api/discovery/feed").param("pageSize", "50").header("Authorization", auth(f.r.token)))
        assertEquals(200, result.response.status, "feed")
        val cards = json(result)["cards"]
        return (0 until cards.size()).map { UUID.fromString(cards[it]["userId"].asText()) }.toSet()
    }

    private fun matchesByOther(f: Fixture): Map<UUID, UUID> {
        val result = viewer(get("/api/matches").header("Authorization", auth(f.r.token)))
        assertEquals(200, result.response.status, "matches list")
        val matches = json(result)["matches"]
        return (0 until matches.size()).associate {
            UUID.fromString(matches[it]["otherUser"]["userId"].asText()) to UUID.fromString(matches[it]["matchId"].asText())
        }
    }

    private fun conversationIds(f: Fixture): Set<UUID> {
        val result = viewer(get("/api/conversations").header("Authorization", auth(f.r.token)))
        assertEquals(200, result.response.status, "conversation list")
        val convs = json(result)["conversations"]
        return (0 until convs.size()).map { UUID.fromString(convs[it]["conversationId"].asText()) }.toSet()
    }

    private fun ownerProfile(f: Fixture, catId: String) =
        viewer(get("/api/discovery/cats/$catId/owner").header("Authorization", auth(f.r.token)))

    private fun userProfile(f: Fixture, userId: UUID) =
        viewer(get("/api/discovery/users/$userId/profile").header("Authorization", auth(f.r.token)))

    private fun swipe(f: Fixture, body: Map<String, String>) = viewer(
        post("/api/discovery/swipe").header("Authorization", auth(f.r.token))
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
    )

    private fun swipeCat(f: Fixture, catId: String) = swipe(f, mapOf("catId" to catId, "action" to "LIKE"))

    private fun swipeUser(f: Fixture, userId: UUID) = swipe(f, mapOf("targetUserId" to userId.toString(), "action" to "LIKE"))

    private fun history(f: Fixture, conversationId: UUID) =
        viewer(get("/api/conversations/$conversationId/messages").header("Authorization", auth(f.r.token)))

    private fun unmatch(f: Fixture, userId: UUID) =
        viewer(delete("/api/matches/$userId").header("Authorization", auth(f.r.token)))

    /** Sends as R through the service; a refusal is recorded like a body (its message is what the controller would answer). */
    private fun sendAsR(f: Fixture, conversationId: UUID, content: String): UUID {
        val sent = chatService.sendMessage(f.r.id, SendMessageRequest(conversationId = conversationId, content = content))
        observed.add(objectMapper.writeValueAsString(sent))
        return sent.messageId
    }

    private fun assertSendRefused(f: Fixture, conversationId: UUID, label: String) {
        val ex = assertThrows<ResourceNotFoundException>(label) {
            chatService.sendMessage(f.r.id, SendMessageRequest(conversationId = conversationId, content = "blocked $label"))
        }
        observed.add(ex.message ?: "")
    }

    private fun messageCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages", Int::class.java) ?: 0

    private fun swipeCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM swipes", Int::class.java) ?: 0

    private fun matchedAt(matchId: UUID): Timestamp =
        jdbcTemplate.queryForObject("SELECT matched_at FROM matches WHERE id = ?", Timestamp::class.java, matchId)!!

    private fun notificationsTo(userId: UUID): Int = capturedDestinations.count { it == "/user/$userId/queue/notifications" }

    // ---- fixture ----

    private fun buildFixture(tag: String): Fixture {
        val r = support.setupUser("vm-$tag-r@example.com", "Vm${tag}R", "FEMALE", "VmCat${tag}R")
        val s1 = support.setupUser("vm-$tag-s1@example.com", "Vm${tag}S1", "MALE", "VmCat${tag}S1")
        val x = support.setupUser("vm-$tag-x@example.com", "Vm${tag}X", "MALE", "VmCat${tag}X")
        val matchS1 = support.matchPair(r, s1)
        val matchX = support.matchPair(r, x)
        val s1Message = chatService.sendMessage(s1.id, SendMessageRequest(matchId = matchS1, content = "from S1 before"))
        val xMessage = chatService.sendMessage(x.id, SendMessageRequest(matchId = matchX, content = "from X before"))
        val s2 = support.setupUser("vm-$tag-s2@example.com", "Vm${tag}S2", "MALE", "VmCat${tag}S2")
        val s3 = support.setupHumanUser("vm-$tag-s3@example.com", "Vm${tag}S3", "MALE")
        val y = support.setupUser("vm-$tag-y@example.com", "Vm${tag}Y", "MALE", "VmCat${tag}Y")
        return Fixture(
            r, s1, s2, s3, x, y, matchS1, matchX,
            convS1 = s1Message.conversationId, convX = xMessage.conversationId,
            s1MessageId = s1Message.messageId, matchedAtS1 = matchedAt(matchS1)
        )
    }

    private fun applySanction(type: SanctionType, f: Fixture) {
        listOf(f.s1, f.s2, f.s3).forEach { if (type == SanctionType.SUSPENSION) actions.suspend(it.id) else actions.ban(it.id) }
    }

    private fun restore(type: SanctionType, ending: Ending, f: Fixture) {
        listOf(f.s1, f.s2, f.s3).forEach {
            if (ending == Ending.EXPIRE) {
                check(type == SanctionType.SUSPENSION) { "only a suspension can expire" }
                actions.expire(it.id)
            } else {
                assertEquals(1, actions.lift(it.id), "one open sanction lifted for ${it.email}")
            }
        }
    }

    // ---- the matrix ----

    private fun runMatrix(type: SanctionType, ending: Ending) {
        val tag = "${type.name.take(1).lowercase()}${ending.name.take(1).lowercase()}"
        val f = buildFixture(tag)
        val expectedCode = if (type == SanctionType.SUSPENSION) "ACCOUNT_SUSPENDED" else "ACCOUNT_BANNED"

        // Visible baseline, so every later disappearance is caused by the sanction and not by the fixture.
        assertEquals(setOf(f.s2.id, f.s3.id, f.y.id), feedIds(f), "baseline feed")
        assertEquals(setOf(f.s1.id, f.x.id), matchesByOther(f).keys, "baseline matches")
        assertEquals(setOf(f.convS1, f.convX), conversationIds(f), "baseline conversations")
        observed.clear()

        applySanction(type, f)
        capturedDestinations.clear()

        // (1) feed: the controls stay, the sanctioned candidates are gone.
        val feed = feedIds(f)
        assertTrue(f.y.id in feed, "control Y stays in the feed")
        assertFalse(f.s2.id in feed || f.s3.id in feed || f.s1.id in feed, "no sanctioned user in the feed")

        // (2) owner and user profile routes equal the absent-resource answer.
        val absentOwner = ownerProfile(f, UUID.randomUUID().toString())
        val absentUser = userProfile(f, UUID.randomUUID())
        assertSameAsAbsent("owner route S2", ownerProfile(f, f.s2.catId!!), absentOwner)
        assertSameAsAbsent("user route S2", userProfile(f, f.s2.id), absentUser)
        assertSameAsAbsent("user route S3", userProfile(f, f.s3.id), absentUser)
        assertEquals(200, ownerProfile(f, f.y.catId!!).response.status, "control Y owner route")
        assertEquals(200, userProfile(f, f.y.id).response.status, "control Y user route")

        // (3) swipes by cat and by user equal the absent-target answer and store nothing.
        val swipesBefore = swipeCount()
        val absentCatSwipe = swipeCat(f, UUID.randomUUID().toString())
        val absentUserSwipe = swipeUser(f, UUID.randomUUID())
        assertSameAsAbsent("swipe by cat S2", swipeCat(f, f.s2.catId!!), absentCatSwipe)
        assertSameAsAbsent("swipe by user S2", swipeUser(f, f.s2.id), absentUserSwipe)
        assertSameAsAbsent("swipe by user S3", swipeUser(f, f.s3.id), absentUserSwipe)
        assertEquals(swipesBefore, swipeCount(), "no swipes row written for a sanctioned target")

        // (4) lists: the healthy peer stays, the sanctioned peer is gone.
        val matches = matchesByOther(f)
        assertTrue(f.x.id in matches, "control X stays in the matches list")
        assertFalse(f.s1.id in matches, "S1 absent from the matches list")
        val conversations = conversationIds(f)
        assertTrue(f.convX in conversations, "control X conversation stays")
        assertFalse(f.convS1 in conversations, "S1 conversation absent")

        // (5) history and send.
        assertEquals(200, history(f, f.convX).response.status, "control X history")
        // A conversation the viewer is a participant of answers the same pretend-not-exist 404 a blocked or ended one does;
        // a random conversation id is a different case (400 "not a participant"), so it is not the comparison here.
        val hiddenHistory = history(f, f.convS1)
        assertEquals(404, hiddenHistory.response.status, "history S1")
        assertEquals("Conversation not found", comparableBody(hiddenHistory)["detail"])
        val messagesBefore = messageCount()
        assertSendRefused(f, f.convS1, "send into the S1 conversation")
        assertEquals(messagesBefore, messageCount(), "no message row written")
        assertEquals(0, capturedDestinations.size, "no broker frame for the refused send")
        sendAsR(f, f.convX, "to control X")
        assertEquals(messagesBefore + 1, messageCount(), "sending to the healthy peer still works")
        capturedDestinations.clear()

        // (6) unmatch answers like an absent match; a suspension leaves the row active.
        val absentUnmatch = unmatch(f, UUID.randomUUID())
        val sanctionedUnmatch = unmatch(f, f.s1.id)
        assertSameAsAbsent("unmatch S1", sanctionedUnmatch, absentUnmatch)
        assertEquals("Match not found", comparableBody(sanctionedUnmatch)["detail"])
        val matchRow = matchRepository.findByUserPair(f.r.id, f.s1.id)!!
        if (type == SanctionType.SUSPENSION) {
            assertNull(matchRow.endedAt, "a suspension never touches the match row")
        } else {
            assertEquals("BAN", matchRow.endedReason, "a ban ended the match")
        }

        // (7) reconnect: only the healthy peer's message is previewed; nothing about S1 reaches R.
        capturedDestinations.clear()
        assertEquals(1, chatService.deliverUnreadMessages(f.r.id), "only X's undelivered message is pushed, S1's is not")
        assertEquals(1, notificationsTo(f.r.id), "exactly one notification reaches R")
        assertEquals(
            true,
            jdbcTemplate.queryForObject("SELECT delivered FROM messages WHERE id = ?", Boolean::class.java, f.s1MessageId),
            "a sanctioned sender's message is marked delivered, never pushed (A1)"
        )

        // (8) the sanctioned user's own surfaces answer with the matching code (never scanned: they are S1's, not R's).
        val me = mockMvc.perform(get("/api/auth/me").header("Authorization", auth(f.s1.token))).andReturn()
        assertEquals(403, me.response.status, "S1 pre-sanction token")
        assertEquals(expectedCode, json(me)["code"].asText())
        val login = support.login(f.s1.email)
        assertEquals(403, login.response.status, "S1 login")
        assertEquals(expectedCode, json(login)["code"].asText())
        val refresh = mockMvc.perform(
            post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("refreshToken" to f.s1.refreshToken)))
        ).andReturn()
        assertEquals(403, refresh.response.status, "S1 refresh")
        assertEquals(expectedCode, json(refresh)["code"].asText())

        // The hint scan: nothing R received mentions the sanction. The scanner must also be live (it catches S1's own body).
        assertTrue(observed.size >= 20, "the matrix recorded the viewer-facing bodies (${observed.size})")
        observed.forEach { body ->
            val lower = body.lowercase()
            FORBIDDEN_TOKENS.forEach { token ->
                assertFalse(lower.contains(token), "viewer-facing body contains '$token': $body")
            }
        }
        assertTrue(
            FORBIDDEN_TOKENS.any { me.response.contentAsString.lowercase().contains(it) },
            "the forbidden-token scan is not vacuous: the sanctioned user's own body trips it"
        )

        // ---- restoration ----
        restore(type, ending, f)
        observed.clear()
        for (user in listOf(f.s1, f.s2, f.s3)) {
            assertEquals(200, support.login(user.email).response.status, "${user.email} can log in again")
        }

        val feedAfter = feedIds(f)
        assertTrue(f.s2.id in feedAfter && f.s3.id in feedAfter && f.y.id in feedAfter, "S2, S3 and Y are feed candidates again")
        assertEquals(200, ownerProfile(f, f.s2.catId!!).response.status, "owner route S2 restored")
        assertEquals(200, userProfile(f, f.s2.id).response.status, "user route S2 restored")
        assertEquals(200, userProfile(f, f.s3.id).response.status, "user route S3 restored")

        if (type == SanctionType.SUSPENSION) {
            assertRestoredAfterSuspension(f)
        } else {
            assertStillEndedAfterBan(f)
        }
    }

    /** D-05: the same match, conversation and history come back; every surface works again. */
    private fun assertRestoredAfterSuspension(f: Fixture) {
        assertEquals(f.matchS1, matchesByOther(f)[f.s1.id], "the SAME match id returns")
        assertEquals(f.matchedAtS1, matchedAt(f.matchS1), "matchedAt unchanged")
        assertNull(matchRepository.findByUserPair(f.r.id, f.s1.id)!!.endedAt)
        assertTrue(f.convS1 in conversationIds(f), "the SAME conversation is listed again")

        val messages = json(history(f, f.convS1))["messages"]
        assertTrue((0 until messages.size()).any { messages[it]["content"].asText() == "from S1 before" }, "pre-suspension history intact")

        val before = messageCount()
        sendAsR(f, f.convS1, "after the suspension")
        assertEquals(before + 1, messageCount(), "sending works again in the same conversation")

        assertEquals(200, swipeCat(f, f.s2.catId!!).response.status, "swipe by cat restored")
        assertEquals(200, swipeUser(f, f.s3.id).response.status, "swipe by user restored")

        // A fresh message from S1 is previewed to R on reconnect again.
        chatService.sendMessage(f.s1.id, SendMessageRequest(conversationId = f.convS1, content = "from S1 after"))
        capturedDestinations.clear()
        assertEquals(1, chatService.deliverUnreadMessages(f.r.id), "reconnect preview works again")
        assertEquals(1, notificationsTo(f.r.id))

        val unmatched = unmatch(f, f.s1.id)
        assertTrue(unmatched.response.status in 200..299, "unmatch works again (${unmatched.response.status})")
        assertEquals("UNMATCH", matchRepository.findByUserPair(f.r.id, f.s1.id)!!.endedReason)
    }

    /** D-04: lifting a ban restores access and candidacy only; the ended match and its conversation stay gone. */
    private fun assertStillEndedAfterBan(f: Fixture) {
        val match = matchRepository.findByUserPair(f.r.id, f.s1.id)!!
        assertNotNull(match.endedAt, "the match stays ended")
        assertEquals("BAN", match.endedReason)
        assertFalse(f.s1.id in matchesByOther(f), "S1 stays out of the matches list")
        assertTrue(f.x.id in matchesByOther(f), "control X still listed")
        assertFalse(f.convS1 in conversationIds(f), "the conversation stays hidden")
        assertEquals(404, history(f, f.convS1).response.status, "history stays hidden")
        assertSendRefused(f, f.convS1, "send after the ban was lifted")
        assertEquals(200, userProfile(f, f.s1.id).response.status, "S1 is a profile target again")
        assertTrue(f.s1.id in feedIds(f), "S1 is a feed candidate again")
    }

    @Test
    fun `a suspension hides every surface like an absent user and an expiry restores them with the same ids`() {
        runMatrix(SanctionType.SUSPENSION, Ending.EXPIRE)
    }

    @Test
    fun `a suspension hides every surface like an absent user and a lift restores them with the same ids`() {
        runMatrix(SanctionType.SUSPENSION, Ending.LIFT)
    }

    @Test
    fun `a ban hides every surface like an absent user and a lift restores access but never the matches`() {
        runMatrix(SanctionType.BAN, Ending.LIFT)
    }

    companion object {
        /** Lower-case fragments no viewer-facing body may contain while a sanction is active (SANC-04 prohibition). */
        private val FORBIDDEN_TOKENS = listOf("suspen", "banned", "sanction", "restrict", "account_")
    }
}
