package com.catspell.api.moderation.triage

import com.catspell.api.admin.report.ReportClaimPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/** D-06 / T-22-08: the claim TTL cutoff and its fail-fast validation. Plain unit test, no Spring context. */
class ReportClaimPolicyTest {

    private val now = Instant.parse("2030-01-15T10:00:00Z")

    @Test
    fun `the default TTL of 240 minutes puts the cutoff exactly 240 minutes before now`() {
        val policy = ReportClaimPolicy(240)

        assertEquals(now.minus(Duration.ofMinutes(240)), policy.staleCutoff(now))
    }

    @Test
    fun `a custom TTL moves the cutoff accordingly`() {
        assertEquals(now.minus(Duration.ofMinutes(5)), ReportClaimPolicy(5).staleCutoff(now))
    }

    @Test
    fun `a zero or negative TTL is refused without echoing the value`() {
        listOf(0L to "0", -5L to "5").forEach { (ttl, digits) ->
            val failure = assertThrows(IllegalArgumentException::class.java) { ReportClaimPolicy(ttl) }

            assertFalse(failure.message!!.contains(digits), "the message must not contain the supplied value $ttl: ${failure.message}")
        }
    }
}
