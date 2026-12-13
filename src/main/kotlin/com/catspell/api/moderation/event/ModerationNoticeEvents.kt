package com.catspell.api.moderation.event

import com.catspell.api.moderation.model.SanctionReasonCode
import java.time.Instant
import java.util.UUID

/** The moderation outcome a user is told about (ADM-06). Lifting a sanction is deliberately not a notice kind (D-08). */
enum class NoticeKind { PHOTO_REMOVED, WARNING, SUSPENSION, BAN }

/**
 * Published inside the admin action's transaction and delivered after commit by [ModerationNoticeListener] (D-11).
 * Ids and precomputed strings only: no JPA entity, no email address (the listener resolves it), and no report or reporter
 * field, so a notice cannot name or hint at who reported the user (D-09).
 *
 * [referenceId] is the id of the row the admin action created (warning, sanction or removed photo), quoted in the notice so
 * the user can reference it when contesting. [reasonText] is the admin's free text, used by the email only. [endsAt] is set
 * for a suspension only.
 */
data class ModerationNoticeEvent(
    val userId: UUID,
    val kind: NoticeKind,
    val referenceId: UUID,
    val reasonLabel: String,
    val reasonText: String,
    val endsAt: Instant?
)

/** Human label of a reason code for notices. Exhaustive `when`: adding a code breaks the build until it is labelled. */
fun SanctionReasonCode.noticeLabel(): String = when (this) {
    SanctionReasonCode.HARASSMENT -> "Harassment"
    SanctionReasonCode.SPAM -> "Spam"
    SanctionReasonCode.FAKE_PROFILE -> "Fake profile"
    SanctionReasonCode.INAPPROPRIATE_CONTENT -> "Inappropriate content"
    SanctionReasonCode.TERMS_VIOLATION -> "Terms of service violation"
    SanctionReasonCode.OTHER -> "Other"
}
