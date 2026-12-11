package com.catspell.api.chat.session

import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.WebSocketHandlerDecorator
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks the live [WebSocketSession] behind every STOMP session id so a committed sanction can close it (D-03). Registered
 * as a transport decorator because Spring exposes no public lookup from a STOMP session id to its socket. In-memory and
 * single-instance, like PresenceRegistry.
 */
@Component
class StompSessionRegistry : WebSocketHandlerDecoratorFactory {

    private val sessions = ConcurrentHashMap<String, WebSocketSession>()

    fun find(sessionId: String): WebSocketSession? = sessions[sessionId]

    override fun decorate(handler: WebSocketHandler): WebSocketHandler =
        object : WebSocketHandlerDecorator(handler) {
            override fun afterConnectionEstablished(session: WebSocketSession) {
                sessions[session.id] = session
                super.afterConnectionEstablished(session)
            }

            override fun afterConnectionClosed(session: WebSocketSession, closeStatus: CloseStatus) {
                sessions.remove(session.id)
                super.afterConnectionClosed(session, closeStatus)
            }
        }
}
