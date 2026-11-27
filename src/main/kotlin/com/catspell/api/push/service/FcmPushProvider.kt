package com.catspell.api.push.service

import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.AndroidNotification
import com.google.firebase.messaging.Aps
import com.google.firebase.messaging.ApnsConfig
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.MessagingErrorCode
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

@Component
@ConditionalOnProperty(name = ["push.enabled"], havingValue = "true")
class FcmPushProvider(
    private val firebaseMessaging: FirebaseMessaging
) : PushProvider {

    private val log = LoggerFactory.getLogger(FcmPushProvider::class.java)

    override fun send(token: String, payload: PushPayload): PushResult =
        send(token, payload, dryRun = false)

    fun send(token: String, payload: PushPayload, dryRun: Boolean): PushResult {
        return try {
            val message = buildMessage(token, payload)
            val messageId = firebaseMessaging.send(message, dryRun)
            PushResult(PushSendStatus.SUCCESS, messageId = messageId)
        } catch (e: FirebaseMessagingException) {
            if (e.messagingErrorCode == MessagingErrorCode.UNREGISTERED) {
                PushResult(PushSendStatus.UNREGISTERED, errorDetail = e.message)
            } else {
                log.warn("FCM send failed: {}", e.message)
                PushResult(PushSendStatus.ERROR, errorDetail = e.message)
            }
        } catch (e: Exception) {
            // Build/validation failures (e.g. IllegalArgumentException) must not escape as exceptions.
            log.warn("FCM message build/send failed: {}", e.javaClass.simpleName)
            PushResult(PushSendStatus.ERROR, errorDetail = e.message)
        }
    }

    internal fun buildMessage(token: String, payload: PushPayload): Message {
        val builder = Message.builder()
            .setToken(token)
            .setNotification(
                Notification.builder()
                    .setTitle(payload.title)
                    .setBody(payload.body)
                    .build()
            )
            .putAllData(payload.data)

        // System-drawn notifications (app backgrounded/killed) need an explicit channel and a stable tag.
        val androidNotification = AndroidNotification.builder().apply {
            when (payload.data["type"]) {
                "message" -> {
                    setChannelId(CHANNEL_MESSAGES)
                    payload.data["conversationId"]?.let { setTag(it) }
                }
                "match" -> {
                    setChannelId(CHANNEL_MATCHES)
                    payload.data["matchId"]?.let { setTag(it) }
                }
            }
        }.build()
        val androidConfig = AndroidConfig.builder().setNotification(androidNotification)
        payload.collapseKey?.let { androidConfig.setCollapseKey(it) }
        builder.setAndroidConfig(androidConfig.build())

        payload.collapseKey?.let { collapseKey ->
            builder.setApnsConfig(
                ApnsConfig.builder()
                    .putHeader("apns-collapse-id", collapseKey)
                    .setAps(Aps.builder().build())
                    .build()
            )
        }

        return builder.build()
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_MATCHES = "matches"
    }
}
