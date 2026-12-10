package com.catspell.api.admin

import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.common.exception.AdminAuthException
import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.Base64
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey

/**
 * Pins the admin token lifetimes to exact seconds (strict boundary), the exp precision rule and the claim layout,
 * and proves that every foreign or malformed token fails with the one generic exception. No Spring context.
 */
class AdminJwtServiceTest {

    private val adminKeyBytes = ByteArray(64) { 11 }
    private val userKeyBytes = ByteArray(64) { 13 }
    private val adminKey: SecretKey = Keys.hmacShaKeyFor(adminKeyBytes)
    private val clock = MutableClock(ADMIN_TEST_ANCHOR)
    private val service = AdminJwtService(b64(adminKeyBytes), b64(userKeyBytes), clock)

    private val adminId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val anchor = ADMIN_TEST_ANCHOR
    private val farSessionEnd = anchor.plus(Duration.ofHours(8))

    @BeforeEach
    fun resetClock() = clock.reset()

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun claimsOf(token: String): Claims =
        Jwts.parser().verifyWith(adminKey).clock { Date.from(anchor) }.build().parseSignedClaims(token).payload

    private fun forged(
        key: SecretKey = adminKey,
        issuer: String = AdminJwtService.ISSUER,
        audience: String = AdminJwtService.AUDIENCE_API
    ): String = Jwts.builder()
        .subject(adminId.toString())
        .issuer(issuer)
        .audience().add(audience).and()
        .claim("sid", sessionId.toString())
        .claim("role", "ADMIN")
        .issuedAt(Date.from(anchor))
        .expiration(Date.from(anchor.plus(Duration.ofMinutes(15))))
        .signWith(key, Jwts.SIG.HS512)
        .compact()

    @Test
    fun `issued access claims carry the documented layout and a 900 second lifetime`() {
        val issued = service.issueAccess(adminId, sessionId, farSessionEnd)
        val claims = claimsOf(issued.token)

        assertEquals("catspell-admin", claims.issuer)
        assertEquals(setOf("catspell-admin-api"), claims.audience)
        assertEquals("ADMIN", claims["role"])
        assertEquals(listOf("pwd", "otp"), claims["amr"])
        assertEquals(adminId.toString(), claims.subject)
        assertEquals(sessionId.toString(), claims["sid"])
        assertTrue(claims.id.isNotBlank())
        assertEquals(900L, (claims.expiration.time - claims.issuedAt.time) / 1000)
        assertEquals(anchor.plusSeconds(900), issued.expiresAt)
    }

    @Test
    fun `access token is accepted at 899 seconds and rejected at 900 and 901 seconds`() {
        val token = service.issueAccess(adminId, sessionId, farSessionEnd).token

        clock.set(anchor.plusSeconds(899))
        val claims = service.parseAccess(token)
        assertEquals(adminId, claims.adminId)
        assertEquals(sessionId, claims.sessionId)

        clock.set(anchor.plusSeconds(900))
        assertThrows(AdminAuthException::class.java) { service.parseAccess(token) }
        clock.set(anchor.plusSeconds(901))
        assertThrows(AdminAuthException::class.java) { service.parseAccess(token) }
    }

    @Test
    fun `exp is capped by the session expiry truncated down to the second`() {
        val capped = service.issueAccess(adminId, sessionId, anchor.plusSeconds(450).plusMillis(900))
        assertEquals(anchor.plusSeconds(450), capped.expiresAt)
        assertEquals(450L, claimsOf(capped.token).expiration.toInstant().epochSecond - anchor.epochSecond)

        val uncapped = service.issueAccess(adminId, sessionId, anchor.plus(Duration.ofMinutes(20)))
        assertEquals(anchor.plusSeconds(900), uncapped.expiresAt)
    }

    @Test
    fun `sub-second clock time never rounds exp up past the session cap`() {
        clock.set(anchor.plusMillis(700))
        val issued = service.issueAccess(adminId, sessionId, anchor.plusSeconds(100).plusMillis(999))

        // now truncates to anchor, session end truncates to anchor + 100, so exp = anchor + 100.
        assertEquals(anchor.plusSeconds(100), issued.expiresAt)
    }

    @Test
    fun `issuing for a session that is not in the future fails`() {
        assertThrows(AdminAuthException::class.java) { service.issueAccess(adminId, sessionId, anchor) }
        assertThrows(AdminAuthException::class.java) { service.issueAccess(adminId, sessionId, anchor.minusSeconds(5)) }
        // Less than one whole second left truncates to the issue second, which is also "over".
        assertThrows(AdminAuthException::class.java) {
            service.issueAccess(adminId, sessionId, anchor.plusMillis(900))
        }
    }

    @Test
    fun `challenge lives exactly 300 seconds and only accepts allowed purposes`() {
        val token = service.issueChallenge(adminId, AdminChallengePurpose.TOTP)
        val all = AdminChallengePurpose.entries.toSet()

        clock.set(anchor.plusSeconds(299))
        val claims = service.parseChallenge(token, setOf(AdminChallengePurpose.TOTP))
        assertEquals(adminId, claims.adminId)
        assertEquals(AdminChallengePurpose.TOTP, claims.purpose)
        assertEquals(300L, claims.expiresAt.epochSecond - claims.issuedAt.epochSecond)

        assertThrows(AdminAuthException::class.java) {
            service.parseChallenge(token, setOf(AdminChallengePurpose.PASSWORD_CHANGE, AdminChallengePurpose.TOTP_ENROLL))
        }

        clock.set(anchor.plusSeconds(300))
        assertThrows(AdminAuthException::class.java) { service.parseChallenge(token, all) }
    }

    @Test
    fun `challenge token carries its own audience and purpose claim`() {
        val claims = claimsOf(service.issueChallenge(adminId, AdminChallengePurpose.PASSWORD_CHANGE))

        assertEquals("catspell-admin", claims.issuer)
        assertEquals(setOf("catspell-admin-challenge"), claims.audience)
        assertEquals("PASSWORD_CHANGE", claims["purpose"])
        assertFalse(claims.containsKey("sid"))
    }

    @Test
    fun `tampered, unsigned, wrong-key, wrong-issuer and wrong-audience tokens are all rejected generically`() {
        // Sanity: the same builder with the right key, issuer and audience is accepted.
        service.parseAccess(forged())

        val good = forged()
        val parts = good.split(".")
        val flipped = if (parts[2].first() == 'A') 'B' else 'A'
        val tampered = parts[0] + "." + parts[1] + "." + flipped + parts[2].drop(1)
        val unsigned = Jwts.builder()
            .subject(adminId.toString())
            .issuer(AdminJwtService.ISSUER)
            .audience().add(AdminJwtService.AUDIENCE_API).and()
            .claim("sid", sessionId.toString())
            .claim("role", "ADMIN")
            .expiration(Date.from(anchor.plus(Duration.ofMinutes(15))))
            .compact()

        val bad = listOf(
            tampered,
            unsigned,
            forged(key = Keys.hmacShaKeyFor(ByteArray(64) { 21 })),
            forged(issuer = "catspell-user"),
            forged(audience = "catspell-admin-challenge"),
            forged(audience = "some-other-audience"),
            "not.a.jwt",
            ""
        )
        for (token in bad) {
            assertThrows(AdminAuthException::class.java) { service.parseAccess(token) }
        }
        assertThrows(AdminAuthException::class.java) {
            service.parseChallenge(tampered, AdminChallengePurpose.entries.toSet())
        }
    }

    @Test
    fun `a token with a malformed session id or a non-admin role is rejected`() {
        fun withClaims(sid: String, role: String) = Jwts.builder()
            .subject(adminId.toString())
            .issuer(AdminJwtService.ISSUER)
            .audience().add(AdminJwtService.AUDIENCE_API).and()
            .claim("sid", sid)
            .claim("role", role)
            .issuedAt(Date.from(anchor))
            .expiration(Date.from(anchor.plus(Duration.ofMinutes(15))))
            .signWith(adminKey, Jwts.SIG.HS512)
            .compact()

        assertThrows(AdminAuthException::class.java) { service.parseAccess(withClaims("not-a-uuid", "ADMIN")) }
        assertThrows(AdminAuthException::class.java) { service.parseAccess(withClaims(sessionId.toString(), "USER")) }
    }
}
