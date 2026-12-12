package com.catspell.api.moderation.sanction

import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.UserSanction
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Test helper over [SanctionService] for the Phase 20 enforcement tests. A plain per-test class (not a bean): build it in
 * @BeforeEach from autowired beans. [expire] moves a suspension's end into the past and evicts the gate entry, which is
 * how a test simulates a suspension that ran out without waiting for it.
 */
class SanctionActions(
    private val sanctionService: SanctionService,
    private val gate: AccountAccessGate,
    private val jdbcTemplate: JdbcTemplate,
    private val clock: Clock
) {

    val adminId: UUID = UUID.randomUUID()

    fun suspend(
        userId: UUID,
        duration: Duration = Duration.ofHours(1),
        reason: SanctionReasonCode = SanctionReasonCode.HARASSMENT
    ): UserSanction = sanctionService.suspend(userId, adminId, clock.instant().plus(duration), reason)

    fun ban(userId: UUID, reason: SanctionReasonCode = SanctionReasonCode.HARASSMENT): UserSanction =
        sanctionService.ban(userId, adminId, reason)

    fun lift(userId: UUID): Int = sanctionService.lift(userId, adminId)

    fun expire(userId: UUID) {
        jdbcTemplate.update(
            "UPDATE user_sanctions SET ends_at = ? WHERE user_id = ? AND type = 'SUSPENSION' AND lifted_at IS NULL",
            Timestamp.from(clock.instant().minusSeconds(1)),
            userId
        )
        gate.invalidate(userId)
    }
}
