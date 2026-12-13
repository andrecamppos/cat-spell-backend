package com.catspell.api.moderation.model

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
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

/**
 * Suspend a user (D-01, D-02, D-03). The duration is a whole number of days, 1 to 365 inclusive: the bounds are fixed
 * constants (not configuration) so an operator can never type an effectively permanent suspension. A value outside the
 * range, missing, not a number or beyond the 32-bit range is a 400 before any row is written.
 */
data class SuspendUserRequest(
    @field:NotNull
    val reasonCode: SanctionReasonCode? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null,

    @field:NotNull
    @field:Min(1)
    @field:Max(365)
    val durationDays: Int? = null
)

/** The suspension row that was appended and the instant it ends (injected clock plus the requested days). */
data class SuspendUserResponse(val sanctionId: UUID, val endsAt: Instant)
