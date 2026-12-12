package com.catspell.api.moderation.service

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanction
import java.time.Instant
import java.util.UUID

/**
 * The single effective restriction of a user at an instant, derived from their open sanction rows. [endsAt] is null for
 * a ban. Expiry is lazy (D-07): nothing flips a status, a restriction simply stops being active once [endsAt] passes.
 */
data class ActiveRestriction(
    val sanctionId: UUID,
    val userId: UUID,
    val type: SanctionType,
    val reasonCode: SanctionReasonCode,
    val endsAt: Instant?
) {

    /** Strict boundary: a restriction whose end instant equals [now] is already expired. */
    fun isActiveAt(now: Instant): Boolean = endsAt == null || endsAt.isAfter(now)

    companion object {
        /**
         * Picks the strongest of several open rows as a total order: a BAN beats any suspension, otherwise the suspension
         * with the latest ends_at wins, ties broken by the newest starts_at and then the larger id. Null for no rows.
         */
        fun strongestOf(rows: List<UserSanction>): ActiveRestriction? {
            val strongest = rows.maxWithOrNull(
                compareBy<UserSanction>(
                    { it.type == SanctionType.BAN },
                    { it.endsAt ?: Instant.MAX },
                    { it.startsAt },
                    { it.id }
                )
            ) ?: return null
            return ActiveRestriction(
                sanctionId = strongest.id!!,
                userId = strongest.userId,
                type = strongest.type,
                reasonCode = strongest.reasonCode,
                endsAt = strongest.endsAt
            )
        }
    }
}
