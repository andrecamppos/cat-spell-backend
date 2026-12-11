package com.catspell.api.admin.security

import com.catspell.api.common.exception.AdminAuthException
import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey

data class IssuedAccessToken(val token: String, val expiresAt: Instant)

data class AdminAccessClaims(val adminId: UUID, val sessionId: UUID, val issuedAt: Instant, val expiresAt: Instant)

data class AdminChallengeClaims(
    val adminId: UUID,
    val purpose: AdminChallengePurpose,
    val issuedAt: Instant,
    val expiresAt: Instant
)

/**
 * Admin access and challenge tokens (ADM-01, D-13, D-14), a separate trust domain from the app-user JWT: its own
 * HS512 key from `app.admin.jwt-secret` (never `jwt.secret`), issuer [ISSUER] and one audience per token kind.
 *
 * The key is decoded and validated in the initializer (not lazily) so a weak or missing secret stops startup. Every
 * failure message is fixed text; the secret value never reaches an exception message or a log line.
 *
 * Every invalid token (bad signature, wrong key, wrong audience, wrong issuer, expired, malformed claim) surfaces as
 * one generic [AdminAuthException]. Expiry is enforced here, not left to library defaults: a token is valid only while
 * the injected clock is strictly before its `exp`. A valid token is only a claim of identity; callers must still
 * resolve the live session row (`AdminSessionRepository.findLiveAdminEmail`).
 */
@Service
class AdminJwtService(
    @Value("\${app.admin.jwt-secret:}") adminSecret: String,
    @Value("\${jwt.secret}") userSecret: String,
    private val clock: Clock
) {

    private val key: SecretKey = buildKey(adminSecret, userSecret)

    // JJWT's parser clock (io.jsonwebtoken.Clock) driven by the injected java.time.Clock.
    private val parserClock = io.jsonwebtoken.Clock { Date.from(clock.instant()) }

    /**
     * Issues an access token for a live session. `exp` is the lesser of issue time plus [ACCESS_TTL] and the session's
     * absolute expiry, truncated down to the whole second, so a token never outlives the session cap. A session that is
     * already over cannot get a token.
     */
    fun issueAccess(adminId: UUID, sessionId: UUID, sessionExpiresAt: Instant): IssuedAccessToken {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val exp = minOf(now.plus(ACCESS_TTL), sessionExpiresAt.truncatedTo(ChronoUnit.SECONDS))
        if (!exp.isAfter(now)) throw AdminAuthException()
        val token = Jwts.builder()
            .subject(adminId.toString())
            .issuer(ISSUER)
            .audience().add(AUDIENCE_API).and()
            .claim(CLAIM_SESSION, sessionId.toString())
            .claim(CLAIM_ROLE, ROLE_ADMIN)
            .claim(CLAIM_AMR, listOf("pwd", "otp"))
            .id(UUID.randomUUID().toString())
            .issuedAt(Date.from(now))
            .expiration(Date.from(exp))
            .signWith(key, Jwts.SIG.HS512)
            .compact()
        return IssuedAccessToken(token, exp)
    }

    /** Verifies an access token and returns its claims; any problem throws a generic [AdminAuthException]. */
    fun parseAccess(token: String): AdminAccessClaims {
        try {
            val claims = verify(token, AUDIENCE_API)
            if (claims[CLAIM_ROLE] != ROLE_ADMIN) throw AdminAuthException()
            return AdminAccessClaims(
                adminId = UUID.fromString(claims.subject),
                sessionId = UUID.fromString(claims[CLAIM_SESSION] as String),
                issuedAt = claims.issuedAt.toInstant(),
                expiresAt = claims.expiration.toInstant()
            )
        } catch (_: Exception) {
            throw AdminAuthException()
        }
    }

    /** Issues a [CHALLENGE_TTL] challenge token that is valid only for [purpose] and never as an access token. */
    fun issueChallenge(adminId: UUID, purpose: AdminChallengePurpose): String {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        return Jwts.builder()
            .subject(adminId.toString())
            .issuer(ISSUER)
            .audience().add(AUDIENCE_CHALLENGE).and()
            .claim(CLAIM_PURPOSE, purpose.name)
            .id(UUID.randomUUID().toString())
            .issuedAt(Date.from(now))
            .expiration(Date.from(now.plus(CHALLENGE_TTL)))
            .signWith(key, Jwts.SIG.HS512)
            .compact()
    }

    /** Verifies a challenge token whose purpose is in [allowed]; any problem throws a generic [AdminAuthException]. */
    fun parseChallenge(token: String, allowed: Set<AdminChallengePurpose>): AdminChallengeClaims {
        try {
            val claims = verify(token, AUDIENCE_CHALLENGE)
            val purpose = AdminChallengePurpose.valueOf(claims[CLAIM_PURPOSE] as String)
            if (purpose !in allowed) throw AdminAuthException()
            return AdminChallengeClaims(
                adminId = UUID.fromString(claims.subject),
                purpose = purpose,
                issuedAt = claims.issuedAt.toInstant(),
                expiresAt = claims.expiration.toInstant()
            )
        } catch (_: Exception) {
            throw AdminAuthException()
        }
    }

    private fun verify(token: String, audience: String): Claims {
        val jws = Jwts.parser()
            .verifyWith(key)
            .requireIssuer(ISSUER)
            .requireAudience(audience)
            .clock(parserClock)
            .build()
            .parseSignedClaims(token)
        if (jws.header.algorithm != Jwts.SIG.HS512.id) throw AdminAuthException()
        val claims = jws.payload
        val exp = claims.expiration?.toInstant() ?: throw AdminAuthException()
        // Strict boundary: valid only while now < exp, so a token is rejected at exactly its expiry instant.
        if (!clock.instant().isBefore(exp)) throw AdminAuthException()
        return claims
    }

    companion object {
        const val ISSUER = "catspell-admin"
        const val AUDIENCE_API = "catspell-admin-api"
        const val AUDIENCE_CHALLENGE = "catspell-admin-challenge"
        val ACCESS_TTL: Duration = Duration.ofMinutes(15)
        val CHALLENGE_TTL: Duration = Duration.ofMinutes(5)

        private const val CLAIM_SESSION = "sid"
        private const val CLAIM_ROLE = "role"
        private const val CLAIM_AMR = "amr"
        private const val CLAIM_PURPOSE = "purpose"
        private const val ROLE_ADMIN = "ADMIN"
        private const val MIN_KEY_BYTES = 64

        private fun buildKey(adminSecret: String, userSecret: String): SecretKey {
            // Fixed messages only: the secret must never reach a log line or the startup failure.
            check(adminSecret.isNotBlank()) { "app.admin.jwt-secret is required" }
            val decoded = try {
                Base64.getDecoder().decode(adminSecret)
            } catch (_: IllegalArgumentException) {
                // Not chained on purpose: the decoder's message can name offending characters.
                throw IllegalStateException("app.admin.jwt-secret must be valid base64")
            }
            check(decoded.size >= MIN_KEY_BYTES) { "app.admin.jwt-secret must decode to at least 64 bytes" }
            val userDecoded = try {
                Base64.getDecoder().decode(userSecret)
            } catch (_: IllegalArgumentException) {
                null
            }
            val sameAsUserKey = adminSecret == userSecret ||
                (userDecoded != null && MessageDigest.isEqual(decoded, userDecoded))
            check(!sameAsUserKey) { "app.admin.jwt-secret must differ from jwt.secret" }
            return Keys.hmacShaKeyFor(decoded)
        }
    }
}
