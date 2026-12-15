package com.catspell.api.admin.report

import java.util.UUID

/**
 * A reporter's identity as the audited reveal returns it. This and [RevealReporterResponse] are the only types in the
 * codebase that carry reporter identity; they are returned only by the per-report reveal route (RPT-03, D-13, D-14).
 * [displayName] is null when the reporter never created a profile.
 */
data class RevealedReporter(
    val userId: UUID,
    val email: String,
    val displayName: String?
)

/**
 * Answer of the reveal route: the report id and the reporter, or a null reporter when the reporter's account was deleted
 * (D-15). The request body reuses [ReportActionRequest] (mandatory reason).
 */
data class RevealReporterResponse(
    val reportId: UUID,
    val reporter: RevealedReporter?
)
