package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.chat.model.MessageRepository
import com.catspell.api.chat.model.SendMessageRequest
import com.catspell.api.chat.service.ChatService
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.match.model.MatchRepository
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
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.support.AbstractSubscribableChannel
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SANC-04 (chat and match half) and SANC-05: a restricted peer is pretend-not-exist for messaging, history, the
 * conversation and match lists, unmatch and reconnect previews (D-05, D-08). A suspension keeps every row, so the same
 * conversation and match come back when it ends; a ban ended the match (D-04) and lifting it restores nothing. Not
 * @Transactional: the gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionChatMatchEnforcementIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var chatService: ChatService
    @Autowired lateinit var matchRepository: MatchRepository
    @Autowired lateinit var messageRepository: MessageRepository

    // SimpMessagingTemplate publishes on this channel, so a missing frame or push is observed directly at the broker.
    @Autowired @Qualifier("brokerChannel") lateinit var brokerChannel: AbstractSubscribableChannel

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    private val capturedDestinations = CopyOnWriteArrayList<String>()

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
        brokerChannel.addInterceptor(captureInterceptor)
    }

    @AfterEach
    fun removeBrokerCapture() {
        brokerChannel.removeInterceptor(captureInterceptor)
        capturedDestinations.clear()
    }

    // ---- helpers ----

    private fun notificationsTo(userId: UUID): Int = capturedDestinations.count { it == "/user/$userId/queue/notifications" }

    private fun chatFrames(): Int = capturedDestinations.count { it.startsWith("/topic/chat/") }

    private fun delivered(messageId: UUID): Boolean =
        jdbcTemplate.queryForObject("SELECT delivered FROM messages WHERE id = ?", Boolean::class.java, messageId)!!

    private fun messageCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages", Int::class.java) ?: 0

    private fun conversationRows(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversations", Int::class.java) ?: 0

    private fun swipeRows(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM swipes", Int::class.java) ?: 0

    /** Conversation ids in the order the endpoint returns them. */
    private fun conversationOrder(token: String): List<UUID> {
        val result = mockMvc.perform(get("/api/conversations").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andReturn()
        val convs = objectMapper.readTree(result.response.contentAsString)["conversations"]
        return (0 until convs.size()).map { UUID.fromString(convs[it]["conversationId"].asText()) }
    }

    /** Other-user ids in the order GET /api/matches returns them. */
    private fun matchOrder(token: String): List<UUID> {
        val result = mockMvc.perform(get("/api/matches").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andReturn()
        val matches = objectMapper.readTree(result.response.contentAsString)["matches"]
        return (0 until matches.size()).map { UUID.fromString(matches[it]["otherUser"]["userId"].asText()) }
    }

    private fun matchIdsByOther(token: String): Map<UUID, UUID> {
        val result = mockMvc.perform(get("/api/matches").header("Authorization", "Bearer $token"))
            .andExpect(status().isOk).andReturn()
        val matches = objectMapper.readTree(result.response.contentAsString)["matches"]
        return (0 until matches.size()).associate {
            UUID.fromString(matches[it]["otherUser"]["userId"].asText()) to UUID.fromString(matches[it]["matchId"].asText())
        }
    }

    private fun matchedAt(matchId: UUID): java.sql.Timestamp =
        jdbcTemplate.queryForObject("SELECT matched_at FROM matches WHERE id = ?", java.sql.Timestamp::class.java, matchId)!!

    private fun user(tag: String, n: String, gender: String = "FEMALE") =
        support.setupUser("scm-$tag-$n@example.com", "Scm$tag$n", gender, "ScmCat$tag$n")

    // ---- (a) send is rejected without side effects ----

    @Test
    fun `messages to or from a suspended user are rejected with the pretend-not-exist 404 and write nothing`() {
        val a = user("a", "A")
        val b = user("a", "B", "MALE")
        val matchId = support.matchPair(a, b)
        val first = chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "before"))
        val convId = first.conversationId
        val messagesBefore = messageCount()

        actions.suspend(b.id)
        capturedDestinations.clear()

        val byConversation = assertThrows<ResourceNotFoundException> {
            chatService.sendMessage(a.id, SendMessageRequest(conversationId = convId, content = "to B"))
        }
        assertEquals("Conversation not found", byConversation.message)
        assertThrows<ResourceNotFoundException> {
            chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "to B by match"))
        }
        assertThrows<ResourceNotFoundException> {
            chatService.sendMessage(b.id, SendMessageRequest(conversationId = convId, content = "from B"))
        }
        assertThrows<ResourceNotFoundException> {
            chatService.sendMessage(b.id, SendMessageRequest(matchId = matchId, content = "from B by match"))
        }

        assertEquals(messagesBefore, messageCount(), "no message row written")
        assertEquals(0, chatFrames(), "no /topic/chat frame")
        assertEquals(0, notificationsTo(a.id), "no notification for A")
        assertEquals(0, notificationsTo(b.id), "no notification for B")
    }

    // ---- (b) history hidden, then restored ----

    @Test
    fun `history answers 404 while the peer is suspended and returns intact after the suspension ends`() {
        val a = user("b", "A")
        val b = user("b", "B", "MALE")
        val matchId = support.matchPair(a, b)
        val first = chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "pre-suspension"))
        val convId = first.conversationId

        mockMvc.perform(get("/api/conversations/$convId/messages").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isOk)

        actions.suspend(b.id)
        mockMvc.perform(get("/api/conversations/$convId/messages").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.detail").value("Conversation not found"))

        actions.expire(b.id)
        mockMvc.perform(get("/api/conversations/$convId/messages").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.messages[0].content").value("pre-suspension"))

        val again = chatService.sendMessage(a.id, SendMessageRequest(conversationId = convId, content = "after"))
        assertEquals(convId, again.conversationId, "same conversation is usable again")
        assertEquals(2, messageRepository.findAll().count { it.conversation.id == convId })
    }

    // ---- (c) list ordering edge ----

    @Test
    fun `conversation list omits a suspended peer and keeps the other conversations in their original order`() {
        val a = user("c", "A")
        val b = user("c", "B", "MALE")
        val c = user("c", "C", "MALE")
        val d = user("c", "D", "MALE")
        val convB = chatService.sendMessage(a.id, SendMessageRequest(matchId = support.matchPair(a, b), content = "b")).conversationId
        val convC = chatService.sendMessage(a.id, SendMessageRequest(matchId = support.matchPair(a, c), content = "c")).conversationId
        val convD = chatService.sendMessage(a.id, SendMessageRequest(matchId = support.matchPair(a, d), content = "d")).conversationId

        assertEquals(listOf(convD, convC, convB), conversationOrder(a.token), "baseline order")

        actions.suspend(c.id)
        assertEquals(listOf(convD, convB), conversationOrder(a.token), "middle peer omitted, relative order kept")

        actions.lift(c.id)
        assertEquals(listOf(convD, convC, convB), conversationOrder(a.token), "lifting restores the original order")
    }

    // ---- (d) ban ends the match; lift restores nothing ----

    @Test
    fun `banned peer conversation is hidden and stays hidden after the ban is lifted`() {
        val a = user("d", "A")
        val b = user("d", "B", "MALE")
        val matchId = support.matchPair(a, b)
        val convId = chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "hi")).conversationId
        assertTrue(convId in conversationOrder(a.token))

        actions.ban(b.id)
        assertFalse(convId in conversationOrder(a.token), "conversation absent after ban")
        mockMvc.perform(get("/api/conversations/$convId/messages").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isNotFound)
        assertEquals("BAN", matchRepository.findByUserPair(a.id, b.id)!!.endedReason)

        actions.lift(b.id)
        assertFalse(convId in conversationOrder(a.token), "conversation stays hidden after lift (D-04)")
        mockMvc.perform(get("/api/conversations/$convId/messages").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isNotFound)
        assertNotNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt, "match stays ended")
    }

    // ---- (e) reconnect previews from a restricted sender ----

    @Test
    fun `reconnect does not push a restricted senders message and still pushes a healthy one`() {
        val s = user("e", "S")
        val h = user("e", "H")
        val b = user("e", "B", "MALE")
        val sb = support.matchPair(s, b)
        val hb = support.matchPair(h, b)
        val fromS = chatService.sendMessage(s.id, SendMessageRequest(matchId = sb, content = "from S"))
        val fromH = chatService.sendMessage(h.id, SendMessageRequest(matchId = hb, content = "from H"))

        actions.suspend(s.id)
        capturedDestinations.clear()
        val pushed = chatService.deliverUnreadMessages(b.id)

        assertEquals(1, pushed, "only the healthy sender is pushed")
        assertEquals(1, notificationsTo(b.id), "one notification for B")
        assertTrue(delivered(fromS.messageId), "suppressed message marked delivered (A1)")
        assertTrue(delivered(fromH.messageId), "healthy message marked delivered after push")
        assertTrue(messageRepository.existsById(fromS.messageId), "suppressed message stays in history")

        actions.expire(s.id)
        val fresh = chatService.sendMessage(s.id, SendMessageRequest(conversationId = fromS.conversationId, content = "back"))
        capturedDestinations.clear()
        val pushedAfter = chatService.deliverUnreadMessages(b.id)

        assertEquals(1, pushedAfter, "only the new message pushes; the suppressed one never resurfaces")
        assertEquals(1, notificationsTo(b.id))
        assertTrue(delivered(fresh.messageId))
        assertTrue(delivered(fromS.messageId))
    }

    // ---- (f) reconnect of a restricted recipient ----

    @Test
    fun `reconnect of a restricted recipient returns zero and leaves every message undelivered`() {
        val s = user("f", "S")
        val b = user("f", "B", "MALE")
        val sb = support.matchPair(s, b)
        val msg = chatService.sendMessage(s.id, SendMessageRequest(matchId = sb, content = "hi"))

        actions.suspend(b.id)
        capturedDestinations.clear()

        assertEquals(0, chatService.deliverUnreadMessages(b.id))
        assertEquals(0, notificationsTo(b.id), "nothing pushed")
        assertFalse(delivered(msg.messageId), "message stays undelivered")

        actions.expire(b.id)
        assertEquals(1, chatService.deliverUnreadMessages(b.id), "pushes once the suspension has ended")
    }

    // ---- (g) dormant matches vanish and return as the same rows ----

    @Test
    fun `a suspended peer match vanishes from the list and returns with the same id and matchedAt when it ends`() {
        val a = user("g", "A")
        val b = user("g", "B", "MALE")
        val c = user("g", "C", "MALE")
        val matchB = support.matchPair(a, b)
        val matchC = support.matchPair(a, c)
        val matchedAtBefore = matchedAt(matchB)
        assertEquals(listOf(c.id, b.id), matchOrder(a.token), "baseline order is newest first")

        actions.suspend(b.id)
        assertEquals(listOf(c.id), matchOrder(a.token), "only C remains")
        assertNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt, "match never touched while suspended")

        actions.expire(b.id)
        val after = matchIdsByOther(a.token)
        assertEquals(matchB, after[b.id], "the SAME match id returns")
        assertEquals(matchC, after[c.id])
        assertEquals(matchedAtBefore, matchedAt(matchB), "matchedAt unchanged")
        assertEquals(listOf(c.id, b.id), matchOrder(a.token), "original order restored")
        assertNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt)
    }

    // ---- (h) a suspension deletes nothing ----

    @Test
    fun `a suspension leaves swipes, conversation and message rows unchanged`() {
        val a = user("h", "A")
        val b = user("h", "B", "MALE")
        val matchId = support.matchPair(a, b)
        chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "hi"))
        val swipes = swipeRows()
        val conversations = conversationRows()
        val messages = messageCount()

        actions.suspend(b.id)

        assertEquals(swipes, swipeRows(), "swipe rows untouched")
        assertEquals(conversations, conversationRows(), "conversation rows untouched")
        assertEquals(messages, messageCount(), "message rows untouched")
        assertNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt)
    }

    // ---- (i) unmatch of a dormant match ----

    @Test
    fun `unmatch of a suspended peer answers 404 and leaves the match active until the suspension ends`() {
        val a = user("i", "A")
        val b = user("i", "B", "MALE")
        support.matchPair(a, b)

        actions.suspend(b.id)
        mockMvc.perform(delete("/api/matches/${b.id}").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.detail").value("Match not found"))
        assertNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt, "match row stays active")

        actions.expire(b.id)
        mockMvc.perform(delete("/api/matches/${b.id}").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().is2xxSuccessful)
        val ended = matchRepository.findByUserPair(a.id, b.id)!!
        assertNotNull(ended.endedAt)
        assertEquals("UNMATCH", ended.endedReason)
    }

    // ---- (j) ban is permanent; only a fresh mutual like returns the match ----

    @Test
    fun `a banned peer match stays ended after lift and only a fresh mutual like reactivates it`() {
        val a = user("j", "A")
        val b = user("j", "B", "MALE")
        val matchId = support.matchPair(a, b)

        actions.ban(b.id)
        assertFalse(b.id in matchOrder(a.token), "banned peer omitted")
        assertEquals("BAN", matchRepository.findByUserPair(a.id, b.id)!!.endedReason)

        actions.lift(b.id)
        assertFalse(b.id in matchOrder(a.token), "lifting restores nothing (D-04)")
        assertNotNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt, "match stays ended")

        val fresh = support.login(b.email)
        val bAgain = b.copy(token = objectMapper.readTree(fresh.response.contentAsString)["accessToken"].asText())
        assertEquals(matchId, support.matchPair(a, bAgain), "a fresh mutual like reactivates the same row")
        assertTrue(b.id in matchOrder(a.token), "match is back after the fresh like")
        assertNull(matchRepository.findByUserPair(a.id, b.id)!!.endedAt)
    }

    // ---- (k) a ban over an open suspension ----

    @Test
    fun `a ban applied over an open suspension leaves the match ended with reason BAN`() {
        val a = user("k", "A")
        val b = user("k", "B", "MALE")
        support.matchPair(a, b)

        actions.suspend(b.id)
        assertFalse(b.id in matchOrder(a.token), "dormant while suspended")
        actions.ban(b.id)

        val ended = matchRepository.findByUserPair(a.id, b.id)!!
        assertNotNull(ended.endedAt)
        assertEquals("BAN", ended.endedReason)
        assertFalse(b.id in matchOrder(a.token))
    }
}
