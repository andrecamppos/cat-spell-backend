package com.catspell.api.admin.report

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * How old a report claim must be before any admin may take it over (D-06). `app.report.claim-ttl-minutes` is read with an
 * inline default because the test application.yml shadows the main one (same pattern as AccountAccessGate). A value of
 * zero or less would make every claim instantly stealable, so startup fails instead; the message never echoes the value.
 *
 * Stale means AT LEAST the TTL old: a claim made exactly [claimTtlMinutes] ago is already stale. The caller supplies `now`
 * from the injected Clock so the boundary is testable.
 */
@Component
class ReportClaimPolicy(
    @Value("\${app.report.claim-ttl-minutes:240}") val claimTtlMinutes: Long
) {

    init {
        require(claimTtlMinutes > 0) { "app.report.claim-ttl-minutes must be greater than zero" }
    }

    /** A claim made at or before the returned instant is stale. */
    fun staleCutoff(now: Instant): Instant = now.minus(Duration.ofMinutes(claimTtlMinutes))
}
