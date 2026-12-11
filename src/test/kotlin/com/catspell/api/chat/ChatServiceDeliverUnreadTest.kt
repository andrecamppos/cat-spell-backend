package com.catspell.api.chat

import com.catspell.api.chat.model.Conversation
import com.catspell.api.chat.model.ConversationParticipant
import com.catspell.api.chat.model.ConversationParticipantRepository
import com.catspell.api.chat.model.ConversationRepository
import com.catspell.api.chat.model.Message
import com.catspell.api.chat.model.MessageRepository
import com.catspell.api.chat.service.ChatService
import com.catspell.api.moderation.service.InteractionPolicy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.messaging.simp.SimpMessagingTemplate
import java.util.UUID

/**
 * Pins WR-02 / D-04: deliverUnreadMessages resolves hidden conversations BEFORE reading
 * undelivered rows, suppresses hidden-conversation messages, and pushes only visible ones. Phase 20 (A1) adds sender-based
 * suppression for restricted senders and a zero result for a restricted recipient.
 */
class ChatServiceDeliverUnreadTest {

    private val conversationRepository = mockk<ConversationRepository>()
    private val participantRepository = mockk<ConversationParticipantRepository>()
    private val messageRepository = mockk<MessageRepository>(relaxed = true)
    private val messagingTemplate = mockk<SimpMessagingTemplate>(relaxed = true)

    private val interactionPolicy = mockk<InteractionPolicy>().apply {
        every { restrictedAmong(any()) } returns emptySet()
        every { isRestricted(any()) } returns false
    }

    private val service = ChatService(
        conversationRepository, participantRepository, messageRepository,
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), messagingTemplate, interactionPolicy, mockk(relaxed = true)
    )

    private val userId = UUID.randomUUID()
    private val hiddenConvId = UUID.randomUUID()
    private val visibleConvId = UUID.randomUUID()

    private fun participation(convId: UUID): ConversationParticipant {
        val conv = mockk<Conversation> { every { id } returns convId }
        return mockk { every { conversation } returns conv }
    }

    private fun message(convId: UUID, senderId: UUID = UUID.randomUUID()): Message {
        val conv = mockk<Conversation> { every { id } returns convId }
        return mockk(relaxed = true) {
            every { conversation } returns conv
            every { id } returns UUID.randomUUID()
            every { sender } returns mockk { every { id } returns senderId }
            every { content } returns "hello"
        }
    }

    @Test
    fun `hidden ids are resolved before undelivered messages are read`() {
        val hiddenMsg = message(hiddenConvId)
        val visibleMsg = message(visibleConvId)
        every { participantRepository.findByUserId(userId) } returns
            listOf(participation(hiddenConvId), participation(visibleConvId))
        every { conversationRepository.findHiddenConversationIdsForUser(userId) } returns listOf(hiddenConvId)
        every {
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), userId)
        } returns listOf(hiddenMsg, visibleMsg)
        every { messageRepository.save(any<Message>()) } answers { firstArg() }

        val count = service.deliverUnreadMessages(userId)

        verifyOrder {
            conversationRepository.findHiddenConversationIdsForUser(userId)
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), userId)
        }
        assertEquals(1, count)
        verify { hiddenMsg.delivered = true }
        verify { visibleMsg.delivered = true }
        verify(exactly = 1) { messagingTemplate.convertAndSendToUser(userId.toString(), "/queue/notifications", any<Any>()) }
        verify {
            messagingTemplate.convertAndSendToUser(userId.toString(), "/queue/notifications",
                match<Any> { (it as com.catspell.api.chat.model.ChatNotification).conversationId == visibleConvId })
        }
    }

    @Test
    fun `no participations returns zero without reading hidden or undelivered`() {
        every { participantRepository.findByUserId(userId) } returns emptyList()

        assertEquals(0, service.deliverUnreadMessages(userId))

        verify(exactly = 0) { conversationRepository.findHiddenConversationIdsForUser(any()) }
        verify(exactly = 0) {
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), any())
        }
        verify(exactly = 0) { messagingTemplate.convertAndSendToUser(any(), any(), any<Any>()) }
    }

    @Test
    fun `message from a restricted sender is marked delivered and not pushed while a healthy sender is pushed`() {
        val restrictedSender = UUID.randomUUID()
        val suppressedMsg = message(visibleConvId, restrictedSender)
        val healthyMsg = message(visibleConvId)
        every { participantRepository.findByUserId(userId) } returns listOf(participation(visibleConvId))
        every { conversationRepository.findHiddenConversationIdsForUser(userId) } returns emptyList()
        every {
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), userId)
        } returns listOf(suppressedMsg, healthyMsg)
        every { interactionPolicy.restrictedAmong(any()) } returns setOf(restrictedSender)
        every { messageRepository.save(any<Message>()) } answers { firstArg() }

        val count = service.deliverUnreadMessages(userId)

        assertEquals(1, count)
        verify { suppressedMsg.delivered = true }
        verify { healthyMsg.delivered = true }
        verify(exactly = 1) { messagingTemplate.convertAndSendToUser(userId.toString(), "/queue/notifications", any<Any>()) }
        verify(exactly = 1) { messageRepository.saveAll(listOf(suppressedMsg)) }
    }

    @Test
    fun `restricted recipient returns zero without reading hidden or undelivered rows or saving`() {
        every { participantRepository.findByUserId(userId) } returns listOf(participation(visibleConvId))
        every { interactionPolicy.isRestricted(userId) } returns true

        assertEquals(0, service.deliverUnreadMessages(userId))

        verify(exactly = 0) { conversationRepository.findHiddenConversationIdsForUser(any()) }
        verify(exactly = 0) {
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), any())
        }
        verify(exactly = 0) { messageRepository.save(any<Message>()) }
        verify(exactly = 0) { messageRepository.saveAll(any<Iterable<Message>>()) }
        verify(exactly = 0) { messagingTemplate.convertAndSendToUser(any(), any(), any<Any>()) }
    }

    @Test
    fun `hidden ids are still read before undelivered rows when the policy is present`() {
        every { participantRepository.findByUserId(userId) } returns listOf(participation(visibleConvId))
        every { conversationRepository.findHiddenConversationIdsForUser(userId) } returns emptyList()
        every {
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), userId)
        } returns listOf(message(visibleConvId))
        every { messageRepository.save(any<Message>()) } answers { firstArg() }

        service.deliverUnreadMessages(userId)

        verifyOrder {
            interactionPolicy.isRestricted(userId)
            conversationRepository.findHiddenConversationIdsForUser(userId)
            messageRepository.findByConversationIdInAndDeliveredFalseAndSenderIdNotOrderByCreatedAtAsc(any(), userId)
            interactionPolicy.restrictedAmong(any())
        }
    }
}
