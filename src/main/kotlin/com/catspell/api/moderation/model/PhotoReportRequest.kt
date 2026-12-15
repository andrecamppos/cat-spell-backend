package com.catspell.api.moderation.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * Body of `POST /api/reports/photos`. [photoType] is the lowercase path-segment vocabulary `user` or `cat`
 * ([PhotoKind.fromPathSegment]). There is deliberately no reported-user field: the reported user is the photo's owner,
 * derived on the server (D-09).
 */
data class PhotoReportRequest(
    @field:NotBlank(message = "photoType is required")
    val photoType: String,

    val photoId: UUID,

    val category: ReportCategory,

    @field:NotBlank(message = "details is required")
    @field:Size(max = 1000, message = "details must be at most 1000 characters")
    val details: String,

    val alsoBlock: Boolean = false
)
