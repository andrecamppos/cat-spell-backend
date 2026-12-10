package com.catspell.api.admin.account

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * Operator-facing view of an admin (D-04). Deliberately carries no password hash, TOTP secret, challenge or recovery
 * material (ADM-12). [locked] is derived from [lockedUntil] against the injected clock, never stored.
 */
data class AdminSummary(
    val id: UUID,
    val email: String,
    val enabled: Boolean,
    val mustChangePassword: Boolean,
    val totpEnrolled: Boolean,
    val locked: Boolean,
    val lockedUntil: Instant?,
    val createdAt: Instant
)

/**
 * Create an admin with a creator-set temporary password (D-07). Every field is nullable with a default so a missing
 * value becomes a validation 400, not a deserialization failure. The email is deliberately not `@Email`-validated
 * here: it is trimmed and shape-checked in the service so a padded address ("  A@b.com ") is normalized, not refused.
 */
data class CreateAdminRequest(
    @field:NotBlank
    @field:Size(max = 255)
    val email: String? = null,

    @field:NotBlank
    @field:Size(max = 1024)
    val temporaryPassword: String? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** Reset another admin's password to a new temporary one (D-07); the target must change it at next login. */
data class ResetAdminPasswordRequest(
    @field:NotBlank
    @field:Size(max = 1024)
    val temporaryPassword: String? = null,

    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)

/** Body of disable, enable, reset-totp and unlock: only the mandatory reason (D-08). */
data class AdminActionRequest(
    @field:NotBlank
    @field:Size(max = 1000)
    val reason: String? = null
)
