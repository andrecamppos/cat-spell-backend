package com.catspell.api.moderation.sanction

import org.awaitility.Awaitility
import org.springframework.messaging.converter.MappingJackson2MessageConverter
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaders
import org.springframework.messaging.simp.stomp.StompSession
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter
import org.springframework.web.socket.WebSocketHttpHeaders
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.messaging.WebSocketStompClient
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * STOMP client fixtures for the Phase 20 realtime enforcement tests. A plain per-test class (not a bean) built with the
 * server port. Every client it creates is stopped by [close] so no socket outlives the test.
 */
class StompTestSupport(private val port: Int) : AutoCloseable {

    private val clients = mutableListOf<WebSocketStompClient>()

    private fun newClient(): WebSocketStompClient {
        val client = WebSocketStompClient(StandardWebSocketClient())
        client.messageConverter = MappingJackson2MessageConverter()
        synchronized(clients) { clients.add(client) }
        return client
    }

    private fun handler() = object : StompSessionHandlerAdapter() {
        override fun handleException(
            session: StompSession, command: StompCommand?, headers: StompHeaders, payload: ByteArray, exception: Throwable
        ) {
            // frames that the server drops produce no client-side effect worth failing on
        }

        override fun handleTransportError(session: StompSession, exception: Throwable) {
            // a forced close surfaces here; the tests observe it through isConnected
        }
    }

    /** Opens a STOMP session with the bearer token; throws when the connect does not complete within five seconds. */
    fun connect(token: String): StompSession {
        val headers = StompHeaders()
        headers.add("Authorization", "Bearer $token")
        return newClient().connectAsync("ws://localhost:$port/ws", WebSocketHttpHeaders(), headers, handler())
            .get(5, TimeUnit.SECONDS)
    }

    /** Like [connect] but returns null when the connect fails, is refused or times out. */
    fun tryConnect(token: String): StompSession? =
        try {
            connect(token)
        } catch (_: Exception) {
            null
        }

    /** True once the session reports disconnected, polling for up to [seconds]. */
    fun awaitClosed(session: StompSession, seconds: Long = 5): Boolean =
        try {
            Awaitility.await().atMost(Duration.ofSeconds(seconds)).pollInterval(Duration.ofMillis(50))
                .until { !session.isConnected }
            true
        } catch (_: org.awaitility.core.ConditionTimeoutException) {
            false
        }

    /** True when the session never drops during [millis]; the negative control for a close that must not happen. */
    fun staysConnected(session: StompSession, millis: Long = 1500): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (System.nanoTime() < deadline) {
            if (!session.isConnected) return false
            Thread.sleep(50)
        }
        return session.isConnected
    }

    fun send(session: StompSession, destination: String, body: Any) {
        val headers = StompHeaders()
        headers.destination = destination
        session.send(headers, body)
    }

    override fun close() {
        synchronized(clients) {
            clients.forEach { runCatching { it.stop() } }
            clients.clear()
        }
    }
}
