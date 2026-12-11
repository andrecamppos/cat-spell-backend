package com.catspell.api.admin.session

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminJwtService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.HexFormat

/** Sealed outcome of a refresh. A refusal is a value, never a throw, so its evidence commits (ADM-12). */
sealed interface RefreshResult {
    data class Success(val tokens: AdminSessionTokens) : RefreshResult
    data object Failed : RefreshResult
}

/**
 * Issues an admin session with its first refresh token and access token (ADM-09). The session is capped at
 * [SESSION_CAP] from login; the refresh token expires with the session and is stored only as its SHA-256 hex. Rotation
 * and logout live here too (plan 19-14).
 *
 * Joins the caller's transaction ([Propagation.MANDATORY]) so the session, the refresh token and the audit row of the
 * completed second step commit together. The raw refresh token is never logged or audited.
 */
@Service
class AdminSessionService(
    private val sessionRepository: AdminSessionRepository,
    private val refreshTokenRepository: AdminRefreshTokenRepository,
    private val jwtService: AdminJwtService,
    private val clock: Clock
) {

    private val random = SecureRandom()

    @Transactional(propagation = Propagation.MANDATORY)
    fun issue(admin: Admin, meta: AdminRequestMeta, now: Instant): AdminSessionTokens {
        val session = sessionRepository.save(
            AdminSession(
                adminId = requireNotNull(admin.id),
                createdAt = now,
                expiresAt = now.plus(SESSION_CAP),
                ip = meta.ip,
                userAgent = meta.userAgent
            )
        )
        val sessionId = requireNotNull(session.id)

        val rawRefresh = newRefreshToken()
        refreshTokenRepository.save(
            AdminRefreshToken(
                sessionId = sessionId,
                tokenHash = hashToken(rawRefresh),
                createdAt = now,
                expiresAt = session.expiresAt
            )
        )

        val access = jwtService.issueAccess(requireNotNull(admin.id), sessionId, session.expiresAt)
        return AdminSessionTokens(
            accessToken = access.token,
            accessTokenExpiresAt = access.expiresAt,
            refreshToken = rawRefresh,
            refreshTokenExpiresAt = session.expiresAt,
            sessionExpiresAt = session.expiresAt,
            sessionId = sessionId
        )
    }

    /**
     * Rotates a refresh token (D-14). The order matters: the atomic [AdminRefreshTokenRepository.claim] runs first and
     * the token row is read only afterwards, because a JPQL read returns an already-managed entity without refreshing
     * its columns (a read before the claim would show a stale `used_at` to a concurrent loser). Everything else
     * follows from a successful claim: the session must still be live (admin enabled, session unrevoked and unexpired,
     * the same lookup the request filter uses), the new token expires with the session (the 8-hour cap is never
     * extended) and the access token is capped at the session expiry by [AdminJwtService.issueAccess].
     *
     * Every refusal returns [RefreshResult.Failed] and never throws, because the controller throws the generic 401
     * only after this transaction committed; throwing here would roll back the revocation and the reuse evidence.
     */
    @Transactional
    fun refresh(rawRefreshToken: String, meta: AdminRequestMeta): RefreshResult {
        val now = clock.instant()
        val hash = hashToken(rawRefreshToken)

        if (refreshTokenRepository.claim(hash, now) == 0) return RefreshResult.Failed

        val token = refreshTokenRepository.findByTokenHash(hash) ?: return RefreshResult.Failed
        val session = sessionRepository.findById(token.sessionId).orElse(null) ?: return RefreshResult.Failed
        val sessionId = requireNotNull(session.id)
        if (sessionRepository.findLiveAdminEmail(session.adminId, sessionId, now) == null) return RefreshResult.Failed

        val rawRefresh = newRefreshToken()
        refreshTokenRepository.save(
            AdminRefreshToken(
                sessionId = sessionId,
                tokenHash = hashToken(rawRefresh),
                createdAt = now,
                expiresAt = session.expiresAt
            )
        )
        val access = jwtService.issueAccess(session.adminId, sessionId, session.expiresAt)
        return RefreshResult.Success(
            AdminSessionTokens(
                accessToken = access.token,
                accessTokenExpiresAt = access.expiresAt,
                refreshToken = rawRefresh,
                refreshTokenExpiresAt = session.expiresAt,
                sessionExpiresAt = session.expiresAt,
                sessionId = sessionId
            )
        )
    }

    private fun newRefreshToken(): String {
        val bytes = ByteArray(REFRESH_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        val SESSION_CAP: Duration = Duration.ofHours(8)
        private const val REFRESH_BYTES = 32

        /** SHA-256 hex of a raw refresh token; shared with rotation in plan 19-14. */
        fun hashToken(raw: String): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))
    }
}
