package com.catspell.api.admin.security

/**
 * What a short-lived admin challenge token (D-13) may be exchanged for. A challenge token is never an access token:
 * it carries a different audience and is accepted only by the endpoint that lists its purpose.
 */
enum class AdminChallengePurpose {
    /** Password verified, the admin must set a new password before anything else. */
    PASSWORD_CHANGE,

    /** Password verified, the admin has no confirmed second factor yet and must enroll one. */
    TOTP_ENROLL,

    /** Password verified, the admin must present a TOTP code to obtain a session. */
    TOTP
}
