package com.catspell.api.moderation.model

/**
 * Lifecycle of a report in the admin triage queue (ADM-03). The set is closed (D-02): dismissing a report is a RESOLVED
 * report with outcome [ReportOutcome.DISMISSED], never a fourth status. Stored by `.name` in `reports.status`.
 */
enum class ReportStatus {
    OPEN,
    IN_REVIEW,
    RESOLVED
}
