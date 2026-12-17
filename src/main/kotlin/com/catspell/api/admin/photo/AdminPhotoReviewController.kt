package com.catspell.api.admin.photo

import com.catspell.api.admin.action.AdminPhotoReviewActions
import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.moderation.model.PhotoKind
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Optional body of the approve route (D-08): a free-text reason of at most 1000 characters; blank counts as absent. */
data class ApprovePhotoRequest(
    @field:Size(max = 1000)
    val reason: String? = null
)

/** Answer of the approve route: the photo, its new review status and whether this call changed it (false: already approved). */
data class ApprovePhotoResponse(val photoId: UUID, val status: String, val applied: Boolean)

/**
 * Operator photo review queue (ADM-02). The access boundary is the admin JWT filter chain: a caller without a live admin
 * session is rejected with the generic 401 before any parameter or body is read. Reads are not audited. Approve is audited
 * with an optional reason (D-08). No response names a reporter (Phase 22 D-14); a queue row carries only the open-report
 * count. Removal from the queue reuses the Phase 21 route `POST /api/admin/photos/{type}/{photoId}/remove`; no queue-scoped
 * removal route exists.
 */
@RestController
@RequestMapping("/api/admin/photos")
class AdminPhotoReviewController(
    private val queryService: PhotoReviewQueueQueryService,
    private val adminPhotoReviewActions: AdminPhotoReviewActions,
    private val metaResolver: AdminRequestMetaResolver
) {

    @GetMapping("/review-queue")
    fun listReviewQueue(
        @RequestParam(required = false) photoType: String?,
        @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) cursor: String?
    ): ResponseEntity<PhotoReviewQueuePage> = ResponseEntity.ok(queryService.list(photoType, limit, cursor))

    @PostMapping("/{type}/{photoId}/approve")
    fun approve(
        @PathVariable type: String,
        @PathVariable photoId: UUID,
        @Valid @RequestBody(required = false) body: ApprovePhotoRequest?,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<ApprovePhotoResponse> {
        val kind = PhotoKind.fromPathSegment(type) ?: throw IllegalArgumentException("Unknown photo type")
        val result = adminPhotoReviewActions.approve(
            principal = principal,
            kind = kind,
            photoId = photoId,
            reason = body?.reason,
            meta = metaResolver.from(request)
        )
        return ResponseEntity.ok(ApprovePhotoResponse(result.photoId, "APPROVED", result.applied))
    }
}
