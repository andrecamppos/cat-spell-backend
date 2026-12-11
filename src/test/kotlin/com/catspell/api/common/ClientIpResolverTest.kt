package com.catspell.api.common

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.catspell.api.common.security.ClientIpResolver
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.mock.web.MockHttpServletRequest

/**
 * The extracted client-IP resolver keeps exactly the trust rules RateLimitFilter always applied (T-17-30, T-17-33,
 * D-15, D-17): X-Forwarded-For is honoured only from a trusted peer, the rightmost non-trusted hop wins, and anything
 * unparseable falls back to the peer. Pure JUnit, no Spring context.
 */
class ClientIpResolverTest {

    companion object {
        private const val LOGGER_NAME = "ClientIpResolverTest.resolver"
        private const val TRUSTED_PEER = "127.0.0.1"
        private const val UNTRUSTED_PEER = "203.0.113.170"
        private const val FORGED_HEADER_VALUE = "10.77.77.77"
    }

    private val testLogger = LoggerFactory.getLogger(LOGGER_NAME) as Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun attachAppender() {
        appender.start()
        testLogger.addAppender(appender)
    }

    @AfterEach
    fun detachAppender() {
        testLogger.detachAppender(appender)
        appender.stop()
    }

    private fun resolver() = ClientIpResolver(setOf(TRUSTED_PEER, "::1", "10.0.0.0/8"), testLogger)

    private fun request(remoteAddr: String, vararg forwardedFor: String): MockHttpServletRequest {
        val request = MockHttpServletRequest("GET", "/api/admin/waitlist")
        request.remoteAddr = remoteAddr
        forwardedFor.forEach { request.addHeader("X-Forwarded-For", it) }
        return request
    }

    private fun warnEvents(): List<ILoggingEvent> = appender.list.filter { it.level == Level.WARN }

    @Test
    fun `an untrusted peer with X-Forwarded-For resolves to its own remoteAddr`() {
        assertEquals(UNTRUSTED_PEER, resolver().resolve(request(UNTRUSTED_PEER, FORGED_HEADER_VALUE)))
    }

    @Test
    fun `a trusted peer resolves to the rightmost non-trusted hop across all header lines`() {
        assertEquals("203.0.113.5", resolver().resolve(request(TRUSTED_PEER, "203.0.113.5, 10.0.0.1")))
        assertEquals(
            "203.0.113.6",
            resolver().resolve(request(TRUSTED_PEER, "198.51.100.1, 203.0.113.6", "10.0.0.2")),
            "the rightmost non-trusted hop across both lines wins"
        )
    }

    @Test
    fun `a trusted peer falls back to the peer when every hop is trusted, a hop is not an IP literal or no header was sent`() {
        assertEquals(TRUSTED_PEER, resolver().resolve(request(TRUSTED_PEER, "10.0.0.1, 10.0.0.2")))
        assertEquals(TRUSTED_PEER, resolver().resolve(request(TRUSTED_PEER, "203.0.113.5, not-an-ip")))
        assertEquals(TRUSTED_PEER, resolver().resolve(request(TRUSTED_PEER)))
    }

    @Test
    fun `hops written with a port or brackets canonicalize to the bare address`() {
        assertEquals("203.0.113.5", resolver().resolve(request(TRUSTED_PEER, "203.0.113.5:4711")))
        assertEquals("2001:db8:0:0:0:0:0:1", resolver().resolve(request(TRUSTED_PEER, "[2001:db8::1]:443")))
    }

    @Test
    fun `the untrusted-peer WARN is logged once per resolver and never contains the header value`() {
        val resolver = resolver()

        resolver.resolve(request(UNTRUSTED_PEER, FORGED_HEADER_VALUE))
        resolver.resolve(request(UNTRUSTED_PEER, FORGED_HEADER_VALUE))
        resolver.resolve(request("203.0.113.171", FORGED_HEADER_VALUE))

        val warnings = warnEvents()
        assertEquals(1, warnings.size, "only the first untrusted forwarded request may warn, got $warnings")
        val message = warnings.single().formattedMessage
        assertTrue(message.contains(UNTRUSTED_PEER), "the WARN must name the peer, got: $message")
        assertTrue(message.contains("rate-limit.trusted-proxies"), "the WARN must name the config key, got: $message")
        assertTrue(!message.contains(FORGED_HEADER_VALUE), "the WARN must never log the header value, got: $message")
    }

    @Test
    fun `constructing the resolver with an invalid trusted-proxies entry throws`() {
        assertThrows(IllegalArgumentException::class.java) { ClientIpResolver(setOf("not-an-address"), testLogger) }
        assertThrows(IllegalArgumentException::class.java) { ClientIpResolver(setOf("10.0.0.0/99"), testLogger) }
    }
}
