package com.catspell.api.profile.service

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Off-by-default startup trigger for the medium rendition backfill. Runs on a single daemon thread
 * after the application is ready, so a slow or failing pass never delays or kills the app.
 */
@Component
@ConditionalOnProperty(name = ["app.photos.medium-backfill.enabled"], havingValue = "true")
class PhotoMediumBackfillRunner(
    private val backfillService: PhotoRenditionBackfillService
) {
    private val log = LoggerFactory.getLogger(PhotoMediumBackfillRunner::class.java)

    @EventListener(ApplicationReadyEvent::class)
    fun onReady() {
        val thread = Thread({
            try {
                backfillService.backfillAll()
            } catch (t: Throwable) {
                log.error("Medium rendition backfill aborted", t)
            }
        }, "photo-medium-backfill")
        thread.isDaemon = true
        thread.start()
    }
}
