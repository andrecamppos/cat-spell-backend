package com.catspell.api.admin.session

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminJwtService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.HexFormat

/**
 * Issues an admin session with its first refresh token and access token (ADM-09). The session is capped at
 * [SESSION_CAP] from login; the refresh token expires with the session and is stored only as its SHA-256 hex. Rotation
 * is added by plan 19-14.
 *
 * Joins the caller's transaction ([Propagation.MANDATORY]) so the session, the refresh token and the audit row of the
 * completed second step commit together. The raw refresh token is never logged or audited.
 */
@Service
class AdminSessionService(
    private val sessionRepository: AdminSessionRepository,
    private val refreshTokenRepository: AdminRefreshTokenRepository,
    private val jwtService: AdminJwtService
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
