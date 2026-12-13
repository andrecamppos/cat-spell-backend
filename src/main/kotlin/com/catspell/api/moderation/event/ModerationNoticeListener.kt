package com.catspell.api.moderation.event

import com.catspell.api.auth.model.UserRepository
import com.catspell.api.email.service.EmailSender
import com.catspell.api.email.service.ModerationNoticeEmailRenderer
import com.catspell.api.email.service.sendLogged
import com.catspell.api.moderation.service.ModerationAppealContact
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
    private val appealContact: ModerationAppealContact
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
            log.warn("Moderation notice failed: kind={}", event.kind)
        }
    }
}
