package com.catspell.api.chat.session

import com.catspell.api.push.presence.PresenceRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import java.util.UUID

/**
 * Best-effort close of live STOMP sessions for a restricted account (D-03). Never throws: a failed close is logged and the
 * caller (the committing thread, or the interceptor dropping a frame) carries on, because the per-frame gate check is the
 * guaranteed floor. The close reason is a fixed string, never sanction details.
 */
@Component
class StompSessionTerminator(
    private val stompSessionRegistry: StompSessionRegistry,
    private val presenceRegistry: PresenceRegistry
) {

    fun closeSession(sessionId: String) {
        try {
            stompSessionRegistry.find(sessionId)?.close(CloseStatus.POLICY_VIOLATION.withReason(CLOSE_REASON))
        } catch (e: Exception) {
            log.warn("Failed to close STOMP session {}: {}", sessionId, e.toString())
        }
    }

    fun closeAllFor(userId: UUID) {
        presenceRegistry.sessionIdsOf(userId).forEach { closeSession(it) }
    }

    companion object {
        const val CLOSE_REASON = "ACCOUNT_RESTRICTED"
        private val log = LoggerFactory.getLogger(StompSessionTerminator::class.java)
    }
}
