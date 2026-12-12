package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.chat.model.SendMessageRequest
import com.catspell.api.chat.service.ChatService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper

/**
 * Control for the Phase 20 sanction tests: before any sanction exists, every visibility surface shows everyone. Later
 * sanction tests start from this known-visible state, so a disappearance can only be caused by the sanction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionFixturesBaselineIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var chatService: ChatService

    private val support by lazy { SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate) }

    @Test
    fun `before any sanction cat owners see each other and a catless human in the feed`() {
        val a = support.setupUser("sb-feedA@example.com", "BaseA", "FEMALE", "BaseCatA")
        val b = support.setupUser("sb-feedB@example.com", "BaseB", "MALE", "BaseCatB")
        val human = support.setupHumanUser("sb-feedH@example.com", "BaseHuman", "MALE")

        val feedA = support.feedCardTypes(a.token)
        val feedB = support.feedCardTypes(b.token)
        assertTrue(b.id in feedA, "feed: B must be visible to A before any sanction")
        assertTrue(a.id in feedB, "feed: A must be visible to B before any sanction")
        assertEquals("CAT", feedA[b.id], "feed: B must be a CAT card for A")
        assertTrue(human.id in feedA, "feed: the catless human must be visible to cat owner A")
        assertEquals("HUMAN", feedA[human.id], "feed: the catless human must be a HUMAN card, not a CAT card")
        assertTrue(human.id in feedB, "feed: the catless human must be visible to cat owner B")
    }

    @Test
    fun `before any sanction a matched pair sees each other in the match list and conversation list`() {
        val a = support.setupUser("sb-chatA@example.com", "ChatBaseA", "FEMALE", "ChatBaseCatA")
        val b = support.setupUser("sb-chatB@example.com", "ChatBaseB", "MALE", "ChatBaseCatB")
        val matchId = support.matchPair(a, b)

        assertTrue(b.id in support.matchOtherUserIds(a.token), "match list: B must be listed for A before any sanction")
        assertTrue(a.id in support.matchOtherUserIds(b.token), "match list: A must be listed for B before any sanction")

        val sent = chatService.sendMessage(a.id, SendMessageRequest(matchId = matchId, content = "hello B"))

        assertTrue(sent.conversationId in support.conversationIds(a.token), "conversation list: A must list the conversation")
        assertTrue(sent.conversationId in support.conversationIds(b.token), "conversation list: B must list the conversation")
    }
}
