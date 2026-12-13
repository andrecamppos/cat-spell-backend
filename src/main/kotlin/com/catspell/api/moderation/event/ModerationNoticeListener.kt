package com.catspell.api.moderation.event

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.email.service.EmailSender
import com.catspell.api.email.service.ModerationNoticeEmailRenderer
import com.catspell.api.email.service.sendLogged
import com.catspell.api.moderation.service.ModerationAppealContact
import com.catspell.api.push.service.PushNotificationService
import com.catspell.api.push.service.PushPayload
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Delivers the notice that tells a user about a moderation action (ADM-06, NOTE-02). Runs asynchronously and only AFTER the
 * admin action's transaction commits: `@Async` (enabled by `@EnableAsync` on CatSpellApplication) moves the I/O off the
 * request thread, and every send is swallow-logged so a mail or push outage never propagates back to, or rolls back, the
 * persisted action (D-11). Best effort by design: there is no outbox, no retry and no delivery status, so a failed send is
 * lost and only logged by notice kind. Logs carry the kind only: never the address, the reason text or an exception message.
 *
 * Do not register an Executor bean for this: it would replace the default executor of every `@Async` listener.
 */
@Component
class ModerationNoticeListener(
    private val userRepository: UserRepository,
    private val emailSender: EmailSender,
    private val emailRenderer: ModerationNoticeEmailRenderer,
    private val appealContact: ModerationAppealContact,
    private val pushNotificationService: PushNotificationService
) {

    private val log = LoggerFactory.getLogger(ModerationNoticeListener::class.java)

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onNotice(event: ModerationNoticeEvent) {
        try {
            val user = userRepository.findById(event.userId).orElse(null)
            if (user == null) {
                log.warn("Moderation notice skipped, user not found: kind={}", event.kind)
                return
            }
            emailSender.sendLogged(
                emailRenderer.render(user.email, event, appealContact.email),
                "moderation-notice"
            )
        } catch (e: Exception) {
            log.warn("Moderation notice email failed: kind={}", event.kind)
        }
        // Own try/catch: a failing email must not skip the push, and a failing push must not undo the email (D-11).
        try {
            pushNotificationService.notifyModerationNotice(event.userId, buildPushPayload(event))
        } catch (e: Exception) {
            log.warn("Moderation notice push failed: kind={}", event.kind)
        }
    }

    /**
     * The lock-screen push (A5): title is the fixed subject wording, body states the action, the reason LABEL and the appeal
     * address. It never includes the admin's free text. No channel and no collapse key: FcmPushProvider only maps channels
     * for the `message` and `match` types.
     */
    internal fun buildPushPayload(event: ModerationNoticeEvent): PushPayload {
        val action = when (event.kind) {
            NoticeKind.WARNING -> "You received a warning."
            NoticeKind.SUSPENSION -> "Your account was suspended" + (event.endsAt?.let { " until $it" } ?: "") + "."
            NoticeKind.BAN -> "Your account was banned."
            NoticeKind.PHOTO_REMOVED -> "A photo was removed from your profile."
        }
        return PushPayload(
            title = ModerationNoticeEmailRenderer.subjectFor(event.kind),
            body = "$action Reason: ${event.reasonLabel}. Details and how to contest were emailed to you; " +
                "questions: ${appealContact.email}.",
            data = mapOf("type" to "moderation_notice", "kind" to event.kind.name)
        )
    }
}
