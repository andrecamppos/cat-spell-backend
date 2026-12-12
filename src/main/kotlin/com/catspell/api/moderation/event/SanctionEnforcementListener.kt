package com.catspell.api.moderation.event

import com.catspell.api.chat.session.StompSessionTerminator
import com.catspell.api.moderation.service.AccountAccessGate
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/**
 * Evicts the gate entry once a sanction change has committed (D-02). Deliberately synchronous on the committing thread
 * and never inside the transaction: the eviction must finish before the service call returns, and evicting earlier would
 * let a concurrent reader re-cache the pre-commit state. fallbackExecution covers a publish outside any transaction.
 * A suspension or ban then closes the user's live STOMP sessions; a lift passes closeSessions = false.
 */
@Component
class SanctionEnforcementListener(
    private val gate: AccountAccessGate,
    private val terminator: StompSessionTerminator
) {

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onSanctionChanged(event: SanctionChangedEvent) {
        gate.invalidate(event.userId)
        // Eviction first so the gate is already correct before any reconnect attempt; the close is best-effort (D-03).
        if (event.closeSessions) {
            terminator.closeAllFor(event.userId)
        }
    }
}
