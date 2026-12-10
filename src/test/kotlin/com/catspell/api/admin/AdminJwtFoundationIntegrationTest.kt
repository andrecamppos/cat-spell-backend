package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.session.AdminSessionRepository
import com.catspell.api.common.exception.AdminAuthException
import com.catspell.api.common.security.JwtService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Duration
import java.time.temporal.ChronoUnit

/**
 * Tracer for plan 19-04: an admin token minted for a seeded admin and session parses only with the admin key and is
 * resolved to a live session row by the repository. Also proves ADM-01 at the key level in both directions.
 */
@SpringBootTest
@Import(AdminTestConfig::class)
class AdminJwtFoundationIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var adminJwtService: AdminJwtService
    @Autowired lateinit var userJwtService: JwtService
    @Autowired lateinit var sessions: AdminSessionRepository

    @BeforeEach
    fun resetClock() {
        support.resetClock()
    }

    @Test
    fun `seeded admin and session produce a token that parses and resolves to the live admin email`() {
        val seed = support.authenticated("ops@example.com")

        val claims = adminJwtService.parseAccess(seed.token)

        assertEquals(seed.admin.id, claims.adminId)
        assertEquals(seed.session.id, claims.sessionId)
        assertEquals(
            "ops@example.com",
            sessions.findLiveAdminEmail(claims.adminId, claims.sessionId, support.clock.instant())
        )
        assertEquals("Bearer ${seed.token}", support.bearer(seed.token))
    }

    @Test
    fun `user and admin tokens are rejected by each other's service`() {
        val seed = support.authenticated()
        val userToken = userJwtService.generateAccessToken(requireNotNull(seed.admin.id), "ops@example.com")

        assertThrows(AdminAuthException::class.java) { adminJwtService.parseAccess(userToken) }
        assertThrows(Exception::class.java) { userJwtService.validateToken(seed.token) }
    }

    @Test
    fun `challenge and access tokens are not interchangeable`() {
        val seed = support.authenticated()
        val challenge = adminJwtService.issueChallenge(requireNotNull(seed.admin.id), AdminChallengePurpose.TOTP)

        assertThrows(AdminAuthException::class.java) { adminJwtService.parseAccess(challenge) }
        assertThrows(AdminAuthException::class.java) {
            adminJwtService.parseChallenge(seed.token, AdminChallengePurpose.values().toSet())
        }
    }

    @Test
    fun `live lookup returns null once the admin is disabled, the session revoked or the session expired`() {
        val disabled = support.authenticated("disabled@example.com")
        val revoked = support.authenticated("revoked@example.com")
        val expired = support.authenticated("expired@example.com")
        jdbcTemplate.update("UPDATE admins SET enabled = false WHERE id = ?", disabled.admin.id)
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ?", revoked.session.id)

        val now = support.clock.instant()
        for (seed in listOf(disabled, revoked)) {
            val claims = adminJwtService.parseAccess(seed.token)
            assertNull(sessions.findLiveAdminEmail(claims.adminId, claims.sessionId, now))
        }

        support.clock.advance(Duration.ofHours(8).plus(1, ChronoUnit.SECONDS))
        // The access token (15 minutes) is long expired at this point, but the repository answer is what matters:
        // the session row is past its expiry, so even a well-formed claim set resolves to no live admin.
        assertNull(
            sessions.findLiveAdminEmail(
                requireNotNull(expired.admin.id), requireNotNull(expired.session.id), support.clock.instant()
            )
        )
    }
}
