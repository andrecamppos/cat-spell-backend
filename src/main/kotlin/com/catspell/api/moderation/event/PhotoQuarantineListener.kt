package com.catspell.api.moderation.event

import com.catspell.api.moderation.service.PhotoQuarantineService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Moves a removed photo's objects into quarantine, but only AFTER the removal committed and off the request thread
 * (`@Async`, enabled on CatSpellApplication), so a storage outage never fails or rolls back the removal (D-15). A failure
 * is swallow-logged by kind and photo id only; the row stays PENDING and the sweeper finishes it.
 *
 * Do not register an Executor bean for this: it would replace the default executor of every `@Async` listener (D-11).
 */
@Component
class PhotoQuarantineListener(
    private val quarantineService: PhotoQuarantineService
) {

    private val log = LoggerFactory.getLogger(PhotoQuarantineListener::class.java)

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onQuarantineRequested(event: PhotoQuarantineRequestedEvent) {
        try {
            quarantineService.quarantine(event.kind, event.photoId)
        } catch (e: Exception) {
            log.warn("Photo quarantine deferred to sweeper: kind={} photoId={}", event.kind, event.photoId)
        }
    }
}
