package com.catspell.api.moderation.service

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.UserWarning
import com.catspell.api.moderation.model.UserWarningRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Appends warnings (D-06). Every caller must go through `AdminModerationActions`: the user existence check and the audit
 * row live there, not here. A warning never touches sanctions (D-07): no sanction row, no token revocation and no
 * escalation however many warnings a user has collected.
 */
@Service
class WarningService(
    private val userWarningRepository: UserWarningRepository,
    private val clock: Clock
) {

    @Transactional
    fun warn(
        userId: UUID,
        adminId: UUID,
        reasonCode: SanctionReasonCode,
        reasonText: String,
        reportId: UUID? = null
    ): UserWarning {
        require(reasonText.isNotBlank()) { "reasonText must not be blank" }
        require(reasonText.length <= MAX_REASON_TEXT) { "reasonText must be at most $MAX_REASON_TEXT characters" }
        return userWarningRepository.save(
            UserWarning(
                userId = userId,
                adminId = adminId,
                reasonCode = reasonCode,
                reasonText = reasonText,
                reportId = reportId,
                createdAt = clock.instant()
            )
        )
    }

    private companion object {
        const val MAX_REASON_TEXT = 1000
    }
}
