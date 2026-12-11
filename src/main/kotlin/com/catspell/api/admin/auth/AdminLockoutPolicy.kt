package com.catspell.api.admin.auth

import com.catspell.api.admin.account.Admin
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Per-account lockout arithmetic shared by the password and TOTP steps (ADM-08, D-12): [MAX_FAILURES] failures inside
 * a [WINDOW] lock the account for [LOCK_DURATION]. The window is half-open, `[first failure, first failure + WINDOW)`,
 * and every comparison is Instant based on the instant the caller passes in (the injected Clock), never wall time.
 *
 * Callers must hold the admin row lock (`findByEmailForUpdate`) so concurrent attempts serialize on the counters.
 */
@Component
class AdminLockoutPolicy {

    /** True while [now] is strictly before `lockedUntil`. */
    fun isLocked(admin: Admin, now: Instant): Boolean {
        val until = admin.lockedUntil ?: return false
        return now.isBefore(until)
    }

    /** Resets the counters once an expired lock is observed (`now` not before `lockedUntil`). */
    fun clearIfExpired(admin: Admin, now: Instant) {
        val until = admin.lockedUntil ?: return
        if (!now.isBefore(until)) clear(admin)
    }

    /**
     * Counts one failure. A failure at or after `windowStart + WINDOW` (or with no window) starts a new window with a
     * count of one. Returns true when this failure reached [MAX_FAILURES] and locked the account.
     */
    fun recordFailure(admin: Admin, now: Instant): Boolean {
        val windowStart = admin.failureWindowStartedAt
        if (windowStart == null || !now.isBefore(windowStart.plus(WINDOW))) {
            admin.failureWindowStartedAt = now
            admin.failedAttempts = 1
        } else {
            admin.failedAttempts += 1
        }
        if (admin.failedAttempts >= MAX_FAILURES) {
            admin.lockedUntil = now.plus(LOCK_DURATION)
            return true
        }
        return false
    }

    /** A completed second step zeroes the counters; the password step alone never calls this. */
    fun recordSuccess(admin: Admin) = clear(admin)

    private fun clear(admin: Admin) {
        admin.failedAttempts = 0
        admin.failureWindowStartedAt = null
        admin.lockedUntil = null
    }

    companion object {
        const val MAX_FAILURES = 5
        val WINDOW: Duration = Duration.ofMinutes(15)
        val LOCK_DURATION: Duration = Duration.ofMinutes(30)
    }
}
