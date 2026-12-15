package com.catspell.api.admin.report

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * Body of every single-report triage action that carries only a reason (claim and its later siblings). The field is
 * nullable with a default so a missing value becomes a validation 400, not a deserialization failure. The reason is
 * mandatory free text (D-16). Nothing here or in the response types names a reporter (D-14).
 */
data class ReportActionRequest(
    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** The report after a state change: its status and the current claim, if any. Carries no reporter data (D-14). */
data class ReportStateResponse(
    val reportId: UUID,
    val status: String,
    val claimedByAdminId: UUID?,
    val claimedAt: Instant?
)
