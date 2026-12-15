package com.catspell.api.admin.report

import com.catspell.api.moderation.model.ReportOutcome
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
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

/**
 * Resolve one claimed report with a recorded outcome (RPT-02, D-01). Every field is nullable with a default so a missing
 * value becomes a validation 400, not a deserialization failure. [outcomeRefId] is an optional link to the warning,
 * sanction or photo the admin created through the Phase 21 routes; it is validated server-side. No reporter field (D-14).
 */
data class ResolveReportRequest(
    @field:NotNull
    val outcome: ReportOutcome? = null,

    val outcomeRefId: UUID? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** The report after a resolve or dismiss: always RESOLVED, with the stored outcome. Carries no reporter data (D-14). */
data class ResolveReportResponse(
    val reportId: UUID,
    val status: String,
    val outcome: String,
    val outcomeRefId: UUID?,
    val resolvedAt: Instant
)

/**
 * Close many claimed reports with one outcome and one reason, all or nothing (D-03). The list is nullable with a default so
 * a missing value is a 400; its elements are nullable so a null element is rejected by the service, not by deserialization.
 * No reporter field (D-14).
 */
data class BulkResolveReportsRequest(
    @field:NotEmpty
    @field:Size(max = 100)
    val reportIds: List<UUID?>? = null,

    @field:NotNull
    val outcome: ReportOutcome? = null,

    val outcomeRefId: UUID? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** The reports a bulk call closed: how many, which (sorted ids) and the shared outcome. Carries no reporter data (D-14). */
data class BulkResolveReportsResponse(
    val resolvedCount: Int,
    val reportIds: List<UUID>,
    val outcome: String
)

/** The report after a state change: its status and the current claim, if any. Carries no reporter data (D-14). */
data class ReportStateResponse(
    val reportId: UUID,
    val status: String,
    val claimedByAdminId: UUID?,
    val claimedAt: Instant?
)
