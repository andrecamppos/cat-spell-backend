package com.catspell.api.moderation.model

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * Warn a user (D-01, D-03). Every field is nullable with a default so a missing value becomes a validation 400, not a
 * deserialization failure. The reason is mandatory free text (D-05).
 */
data class WarnUserRequest(
    @field:NotNull
    val reasonCode: SanctionReasonCode? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** The id of the warning row that was appended. */
data class WarnUserResponse(val warningId: UUID)
