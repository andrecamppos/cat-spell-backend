package com.catspell.api.push.service

import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.push.model.DeviceTokenRepository
import com.catspell.api.push.presence.PresenceRegistry
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Core Phase 9 send-decision + fan-out logic. Turns a "match created" / "message sent" fact plus
 * presence state into zero-or-more [PushSendService.send] calls with the correct payloads.
 *
 * - Match (D-02): push every matched user with NO live STOMP session; suppress online users.
 * - Message (D-04): send when the recipient is offline OR online-but-not-viewing that conversation.
 * - Message payload (D-01/D-05/D-06): sender name + preview, deep-link data, collapseKey = conversationId.
 * - Sanctions (Phase 20, D-10): nothing is pushed to or about a restricted (suspended or banned) user. The check runs
 *   before any presence or device lookup; device tokens are never touched, so pushes resume when the sanction ends.
 *   A gate failure propagates to the listener's try/catch, which skips the push (fail closed).
 * - Moderation notices (Phase 21, D-12): [notifyModerationNotice] is the one deliberate exemption from the restricted-account
 *   gate. A user who was just suspended or banned must still learn why and how to contest, and the device tokens were kept
 *   precisely so this can happen. It does not touch match or message suppression.
 */
@Service
class PushNotificationService(
    private val presenceRegistry: PresenceRegistry,
    private val deviceTokenRepository: DeviceTokenRepository,
    private val pushSendService: PushSendService,
    private val accountAccessGate: AccountAccessGate
) {

    fun notifyMatch(userIds: List<UUID>, matchId: UUID) {
        // D-10: no match push to or about a restricted participant, checked before any presence lookup.
        if (userIds.any { accountAccessGate.isRestricted(it) }) return

        val payload = PushPayload(
            title = "It's a match!",
            body = "You have a new match on Cat Spell",
            data = mapOf("type" to "match", "matchId" to matchId.toString())
        )
        userIds
            .filterNot { presenceRegistry.isOnline(it) } // D-02: suppress online matched users
            .forEach { pushToAllDevices(it, payload) }
    }

    fun notifyMessage(
        recipientId: UUID,
        conversationId: UUID,
        messageId: UUID,
        senderId: UUID,
        senderName: String,
        preview: String
    ) {
        // D-10: a restricted recipient gets nothing, and a restricted sender's in-flight push is skipped.
        if (accountAccessGate.isRestricted(recipientId) || accountAccessGate.isRestricted(senderId)) return

        // D-04: send only when offline, or online but not currently viewing this conversation.
        val shouldSend = !presenceRegistry.isOnline(recipientId) ||
            !presenceRegistry.isViewingConversation(recipientId, conversationId)
        if (!shouldSend) return

        val payload = PushPayload(
            title = senderName,
            body = preview,
            data = mapOf(
                "type" to "message",
                "conversationId" to conversationId.toString(),
                "messageId" to messageId.toString(),
                "senderId" to senderId.toString()
            ),
            collapseKey = conversationId.toString() // D-05/D-06: collapse per conversation
        )
        pushToAllDevices(recipientId, payload)
    }

    /**
     * Pushes a moderation notice to every active device of [userId]. Deliberately has NO restricted-account check (D-12): the
     * notice for a suspension or ban must reach the sanctioned user. Presence is ignored too; a notice is never suppressed.
     */
    fun notifyModerationNotice(userId: UUID, payload: PushPayload) {
        pushToAllDevices(userId, payload)
    }

    private fun pushToAllDevices(userId: UUID, payload: PushPayload) {
        deviceTokenRepository.findAllByUserIdAndActiveTrue(userId).forEach { device ->
            // PushSendService already prunes UNREGISTERED tokens; do not re-implement here.
            pushSendService.send(device.token, payload)
        }
    }
}
