package com.catspell.api.common.security

import com.catspell.api.chat.model.ConversationParticipantRepository
import com.catspell.api.chat.session.StompSessionTerminator
import com.catspell.api.moderation.service.AccountAccessGate
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessagingException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class WebSocketAuthInterceptor(
    private val jwtService: JwtService,
    private val conversationParticipantRepository: ConversationParticipantRepository,
    private val accountAccessGate: AccountAccessGate,
    private val stompSessionTerminator: StompSessionTerminator
) : ChannelInterceptor {

    /**
     * Returns null to drop a frame. A restricted user's frame is dropped by returning null and never by throwing: with
     * setPreserveReceiveOrder(true) the inbound channel is wrapped in an OrderedMessageChannelDecorator, which swallows an
     * exception thrown from preSend and would let the frame through (D-03). The existing authentication failures keep
     * throwing, unchanged.
     */
    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java)
            ?: return message

        when (accessor.command) {
            StompCommand.CONNECT -> {
                handleConnect(accessor)
                if (dropIfRestricted(accessor)) return null
            }
            // Before the participant lookup so no chat data is read for a restricted user.
            StompCommand.SEND -> if (dropIfRestricted(accessor)) return null
            StompCommand.SUBSCRIBE -> {
                if (dropIfRestricted(accessor)) return null
                handleSubscribe(accessor)
            }
            else -> {}
        }

        return message
    }

    /** True when the frame's authenticated user is restricted; the session is then closed best-effort and the frame dropped. */
    private fun dropIfRestricted(accessor: StompHeaderAccessor): Boolean {
        val name = accessor.user?.name ?: return false
        val userId = try {
            UUID.fromString(name)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (!accountAccessGate.isRestricted(userId)) return false
        accessor.sessionId?.let { stompSessionTerminator.closeSession(it) }
        return true
    }

    private fun handleConnect(accessor: StompHeaderAccessor) {
        val authHeader = accessor.getFirstNativeHeader("Authorization")
            ?: throw MessagingException("Authentication failed")

        if (!authHeader.startsWith("Bearer ")) {
            throw MessagingException("Authentication failed")
        }

        val token = authHeader.substring(7)
        try {
            val userId = jwtService.extractUserId(token)
            accessor.user = UsernamePasswordAuthenticationToken(
                userId.toString(), null, emptyList()
            )
        } catch (e: Exception) {
            throw MessagingException("Authentication failed")
        }
    }

    private fun handleSubscribe(accessor: StompHeaderAccessor) {
        val destination = accessor.destination ?: return
        val chatPrefix = "/topic/chat/"

        if (destination.startsWith(chatPrefix)) {
            val conversationIdStr = destination.substring(chatPrefix.length)
            val conversationId = try {
                UUID.fromString(conversationIdStr)
            } catch (e: IllegalArgumentException) {
                throw MessagingException("Invalid conversation ID")
            }

            val userId = (accessor.user as? UsernamePasswordAuthenticationToken)?.name
                ?: throw MessagingException("Not authenticated")

            val isParticipant = conversationParticipantRepository.existsByConversationIdAndUserId(
                conversationId, UUID.fromString(userId)
            )

            if (!isParticipant) {
                throw MessagingException("Not a participant")
            }
        }
    }
}
