package com.catspell.api.admin.photo

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Operator photo review queue (ADM-02). The access boundary is the admin JWT filter chain: a caller without a live admin
 * session is rejected with the generic 401 before any parameter is read. Read-only, and reads are not audited. No response
 * names a reporter (Phase 22 D-14); a row carries only the open-report count. Removal from the queue reuses the Phase 21
 * route `POST /api/admin/photos/{type}/{photoId}/remove`; no queue-scoped removal route exists.
 */
@RestController
@RequestMapping("/api/admin/photos")
class AdminPhotoReviewController(
    private val queryService: PhotoReviewQueueQueryService
) {

    @GetMapping("/review-queue")
    fun listReviewQueue(
        @RequestParam(required = false) photoType: String?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) cursor: String?
    ): ResponseEntity<PhotoReviewQueuePage> = ResponseEntity.ok(queryService.list(photoType, limit, cursor))
}
