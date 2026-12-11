package com.catspell.api.admin.session

import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.security.AdminPrincipal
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
    private val auditService: AdminAuditService,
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

        if (refreshTokenRepository.claim(hash, now) == 0) return rejectUnclaimed(hash, now, meta)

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

    /**
     * Ends the caller's own session (D-08, D-09): not reason-gated and only the current session, so the admin's other
     * sessions keep working. The access token and the session's refresh tokens stop working at once because both are
     * gated on the unrevoked session. The row is written only when this call performed the revocation, so a concurrent
     * double logout leaves one row. No token text is audited.
     */
    @Transactional
    fun logout(principal: AdminPrincipal, meta: AdminRequestMeta) {
        val now = clock.instant()
        if (sessionRepository.revokeSession(principal.sessionId, now, REASON_LOGOUT) == 1) {
            auditService.record(
                action = AdminAuditAction.ADMIN_LOGOUT,
                outcome = AdminAuditOutcome.SUCCESS,
                actorAdminId = principal.adminId,
                meta = meta,
                targetType = "SESSION",
                targetId = principal.sessionId.toString()
            )
        }
    }

    /**
     * The claim matched nothing. The token row is read only now (the first read in this transaction, so its columns are
     * current): no row means an unknown token and an unused row means an expired one, neither names an account so
     * neither is audited. A row that is already used is reuse of a rotated token, a stolen-token signal (D-14): the
     * whole session family is revoked and the evidence is written once, only when this call performed the revocation,
     * so a second replay or the loser of a concurrent race that finds the session already revoked adds no second row.
     */
    private fun rejectUnclaimed(hash: String, now: Instant, meta: AdminRequestMeta): RefreshResult {
        val token = refreshTokenRepository.findByTokenHash(hash) ?: return RefreshResult.Failed
        if (token.usedAt == null) return RefreshResult.Failed

        val session = sessionRepository.findById(token.sessionId).orElse(null)
        if (sessionRepository.revokeSession(token.sessionId, now, REASON_REFRESH_REUSE) == 1) {
            auditService.record(
                action = AdminAuditAction.ADMIN_REFRESH_REUSE_DETECTED,
                outcome = AdminAuditOutcome.FAILURE,
                actorAdminId = session?.adminId,
                meta = meta,
                targetType = "SESSION",
                targetId = token.sessionId.toString(),
                details = "refresh_token_reuse"
            )
        }
        return RefreshResult.Failed
    }

    private fun newRefreshToken(): String {
        val bytes = ByteArray(REFRESH_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        val SESSION_CAP: Duration = Duration.ofHours(8)
        private const val REFRESH_BYTES = 32

        /** Revocation reasons; both fit the 32-character `revoked_reason` column. */
        private const val REASON_REFRESH_REUSE = "REFRESH_REUSE"
        private const val REASON_LOGOUT = "LOGOUT"

        /** SHA-256 hex of a raw refresh token; shared with rotation in plan 19-14. */
        fun hashToken(raw: String): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)))
    }
}
