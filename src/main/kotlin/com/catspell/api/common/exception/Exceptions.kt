package com.catspell.api.common.exception

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.service.ActiveRestriction
import java.time.Instant

class DuplicateEmailException(message: String = "Email already registered") : RuntimeException(message)

class InvalidCredentialsException(message: String = "Invalid credentials") : RuntimeException(message)

class InvalidTokenException(message: String = "Invalid or expired token") : RuntimeException(message)

class EmailNotVerifiedException(message: String = "Email address not verified") : RuntimeException(message)

// A sanctioned account (or a denied email on register) is refused with 403 ACCOUNT_SUSPENDED / ACCOUNT_BANNED. The reason
// code and end date are nullable because a denied email has no sanction row to quote. Never carries free-text reasons.
class AccountRestrictedException(
    val type: SanctionType,
    val reasonCode: SanctionReasonCode? = null,
    val endsAt: Instant? = null
) : RuntimeException("Account restricted") {
    constructor(restriction: ActiveRestriction) : this(restriction.type, restriction.reasonCode, restriction.endsAt)
}

class UnderMinimumAgeException(message: String = "You must be at least 18 years old to sign up") : RuntimeException(message)

class InvalidCurrentPasswordException(message: String = "Current password is incorrect") : RuntimeException(message)

class ResourceNotFoundException(message: String) : RuntimeException(message)

class PhotoLimitExceededException(message: String = "Maximum 6 photos allowed") : RuntimeException(message)

class InvalidPhotoTypeException(message: String = "Only JPEG and PNG photos are allowed") : RuntimeException(message)

class CatLimitExceededException(message: String = "Maximum 5 cats allowed") : RuntimeException(message)

class CatPhotoLimitExceededException(message: String = "Maximum 10 photos per cat allowed") : RuntimeException(message)

class ProfileIncompleteException(
    val missingFields: List<String> = emptyList(),
    message: String = "Complete your profile to use discovery"
) : RuntimeException(message)

class DuplicateSwipeException(message: String = "Already swiped on this profile") : RuntimeException(message)

class SelfSwipeException(message: String = "Cannot swipe on yourself") : RuntimeException(message)

class SelfBlockException(message: String = "Cannot block yourself") : RuntimeException(message)

class SelfReportException(message: String = "Cannot report yourself") : RuntimeException(message)

// Single generic invite failure: invalid, consumed, and missing-when-gated codes all throw THIS one
// exception so the responses are byte-indistinguishable (D-10, INV-04 enumeration safety).
class InviteRequiredException(message: String = "A valid invite is required to sign up") : RuntimeException(message)

// Generic admin 401 (D-03): unknown account, wrong password or code, locked account, invalid refresh. One type and one
// body so no failure reveals which check failed.
class AdminAuthException(message: String = "Not authorized") : RuntimeException(message)

// Waitlist conversion of an entry that is not CONFIRMED (still PENDING, already INVITED, or lost a race) → 409 (D-10).
class WaitlistEntryNotConvertibleException(message: String = "Waitlist entry is not awaiting an invite") : RuntimeException(message)

// The invite email for a waitlist conversion failed; the conversion is rolled back so the entry stays retryable → 502.
// The underlying failure (timeout, rejection, or the sender's own exception) is chained as the cause for diagnosis;
// the client-facing message stays generic.
class WaitlistInviteDeliveryException(
    message: String = "Invite email could not be delivered",
    cause: Throwable? = null
) : RuntimeException(message, cause)

// Admin account-management conflict (self-action, last active admin, duplicate email, unchanged state) → 409 with a
// machine-readable code the operator panel can switch on.
class AdminConflictException(val code: String, message: String) : RuntimeException(message)
