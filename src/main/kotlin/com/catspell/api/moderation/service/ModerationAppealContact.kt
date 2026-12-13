package com.catspell.api.moderation.service

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * The support address every moderation notice tells the user to write to when contesting a decision (D-10). Required at
 * startup: a blank or malformed value stops the application instead of sending notices with no way to appeal. The
 * failure messages never echo the configured value.
 */
@Component
class ModerationAppealContact(
    @Value("\${app.moderation.appeal-email}") val email: String
) {
    init {
        require(email.isNotBlank()) { "app.moderation.appeal-email is required" }
        require('@' in email) { "app.moderation.appeal-email must be an email address" }
    }
}
