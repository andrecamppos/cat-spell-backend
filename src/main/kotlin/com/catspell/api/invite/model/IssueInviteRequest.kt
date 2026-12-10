package com.catspell.api.invite.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

// The referrer is still optional: operator/bootstrap codes omit it (NO @NotBlank/@NotNull on it, D-11 of the invite
// phase). The reason is mandatory (D-08): non-blank, at most 1000 characters. It is nullable with a default so a
// missing field becomes a validation 400 with violations rather than a deserialization error.
data class IssueInviteRequest(
    val referrerUserId: UUID? = null,
    @field:NotBlank(message = "reason is required")
    @field:Size(max = 1000, message = "reason must be at most 1000 characters")
    val reason: String? = null
)
