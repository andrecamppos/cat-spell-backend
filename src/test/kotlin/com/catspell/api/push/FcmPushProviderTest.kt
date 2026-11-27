package com.catspell.api.push

import com.catspell.api.push.service.FcmPushProvider
import com.catspell.api.push.service.PushPayload
import com.catspell.api.push.service.PushSendStatus
import com.google.firebase.messaging.FirebaseMessaging
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

class FcmPushProviderTest {

    private val firebase = mockk<FirebaseMessaging>()
    private val provider = FcmPushProvider(firebase)

    private fun field(target: Any, name: String): Any? {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)
    }

    private fun androidNotification(message: Any): Any {
        val android = field(message, "androidConfig")!!
        return field(android, "notification")!!
    }

    private fun messagePayload(conv: UUID) = PushPayload(
        title = "t", body = "b",
        data = mapOf("type" to "message", "conversationId" to conv.toString(), "messageId" to "m", "senderId" to "s"),
        collapseKey = conv.toString()
    )

    @Test
    fun `message with collapseKey builds without throwing`() {
        assertDoesNotThrow { provider.buildMessage("tok", messagePayload(UUID.randomUUID())) }
    }

    @Test
    fun `message push uses messages channel and conversation tag`() {
        val conv = UUID.randomUUID()
        val n = androidNotification(provider.buildMessage("tok", messagePayload(conv)))
        assertEquals("messages", field(n, "channelId"))
        assertEquals(conv.toString(), field(n, "tag"))
    }

    @Test
    fun `match push uses matches channel and match tag`() {
        val matchId = UUID.randomUUID()
        val payload = PushPayload("t", "b", mapOf("type" to "match", "matchId" to matchId.toString()))
        val n = androidNotification(provider.buildMessage("tok", payload))
        assertEquals("matches", field(n, "channelId"))
        assertEquals(matchId.toString(), field(n, "tag"))
    }

    @Test
    fun `build failure yields ERROR result instead of throwing`() {
        // Empty token: Message.build() throws IllegalArgumentException (no target specified).
        val payload = PushPayload("t", "b", mapOf("type" to "match"))
        val result = provider.send("", payload, dryRun = false)
        assertEquals(PushSendStatus.ERROR, result.status)
    }
}
