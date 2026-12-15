package com.catspell.api.moderation.model

/**
 * What an admin recorded when closing a report (RPT-02, RPT-03). Outcomes are record-only labels (D-01): resolving a
 * report never runs a warning, sanction or photo removal; the admin does that through the Phase 21 routes first. DISMISSED
 * is the outcome of a RESOLVED report, never a fourth status (D-02). Stored by `.name` in `reports.outcome`; the column
 * has no CHECK so a later phase can add a value without a migration.
 */
enum class ReportOutcome {
    WARNED,
    SUSPENDED,
    BANNED,
    PHOTO_REMOVED,
    NO_ACTION,
    DISMISSED
}
