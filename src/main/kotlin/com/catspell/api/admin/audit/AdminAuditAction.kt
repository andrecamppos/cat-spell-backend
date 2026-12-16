package com.catspell.api.admin.audit

/** Result of an audited operation, stored as `outcome` in admin_audit_log. */
enum class AdminAuditOutcome {
    SUCCESS,
    FAILURE
}

/**
 * Every audited admin action. Phase 19 added the account and operator actions, Phase 21 the moderation actions and
 * Phase 22 the report triage actions and Phase 23 the photo review action. Stored by `.name` in `admin_audit_log.action`.
 */
enum class AdminAuditAction {
    ADMIN_LOGIN_SUCCESS,
    ADMIN_LOGIN_FAILED,
    ADMIN_ACCOUNT_LOCKED,
    ADMIN_TOTP_FAILED,
    ADMIN_TOTP_ENROLLED,
    ADMIN_PASSWORD_CHANGED,
    ADMIN_LOGOUT,
    ADMIN_REFRESH_REUSE_DETECTED,
    ADMIN_BOOTSTRAP_CREATED,
    ADMIN_TOTP_RESET_ENV,
    ADMIN_CREATED,
    ADMIN_DISABLED,
    ADMIN_ENABLED,
    ADMIN_TOTP_RESET,
    ADMIN_PASSWORD_RESET,
    ADMIN_UNLOCKED,
    INVITE_ISSUED,
    WAITLIST_CONVERTED,
    USER_WARNED,
    USER_SUSPENDED,
    USER_BANNED,
    SANCTIONS_LIFTED,
    PHOTO_REMOVED,
    REPORT_CLAIMED,
    REPORT_RELEASED,
    REPORT_TAKEN_OVER,
    REPORT_RESOLVED,
    REPORT_DISMISSED,
    REPORTER_REVEALED,
    PHOTO_APPROVED
}
