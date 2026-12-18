---
phase: 19-admin-identity-audit
reviewed: 2026-12-11T00:00:00Z
depth: standard
files_reviewed: 56
files_reviewed_list:
  - .env.example
  - src/main/kotlin/com/catspell/api/admin/account/Admin.kt
  - src/main/kotlin/com/catspell/api/admin/account/AdminAccountController.kt
  - src/main/kotlin/com/catspell/api/admin/account/AdminAccountDtos.kt
  - src/main/kotlin/com/catspell/api/admin/account/AdminAccountService.kt
  - src/main/kotlin/com/catspell/api/admin/account/AdminRepository.kt
  - src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLog.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLogRepository.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMeta.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMetaResolver.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AuditController.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AuditDtos.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AuditQueryService.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthController.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthDtos.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminChallengeIssuer.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminLockoutPolicy.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordController.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordDtos.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordFlowService.kt
  - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordService.kt
  - src/main/kotlin/com/catspell/api/admin/auth/TotpSecretCipher.kt
  - src/main/kotlin/com/catspell/api/admin/auth/TotpService.kt
  - src/main/kotlin/com/catspell/api/admin/bootstrap/AdminBootstrapRunner.kt
  - src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt
  - src/main/kotlin/com/catspell/api/admin/config/AdminClockConfig.kt
  - src/main/kotlin/com/catspell/api/admin/config/AdminCorsPolicy.kt
  - src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt
  - src/main/kotlin/com/catspell/api/admin/security/AdminAccessDeniedHandler.kt
  - src/main/kotlin/com/catspell/api/admin/security/AdminChallengePurpose.kt
  - src/main/kotlin/com/catspell/api/admin/security/AdminJwtAuthenticationFilter.kt
  - src/main/kotlin/com/catspell/api/admin/security/AdminJwtService.kt
  - src/main/kotlin/com/catspell/api/admin/security/AdminPrincipal.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminRefreshToken.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminRefreshTokenRepository.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminSession.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminSessionDtos.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminSessionRepository.kt
  - src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt
  - src/main/kotlin/com/catspell/api/common/config/SecurityConfig.kt
  - src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt
  - src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt
  - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt
  - src/main/kotlin/com/catspell/api/common/security/ClientIpResolver.kt
  - src/main/kotlin/com/catspell/api/common/security/RateLimitFilter.kt
  - src/main/kotlin/com/catspell/api/invite/controller/InviteAdminController.kt
  - src/main/kotlin/com/catspell/api/invite/model/IssueInviteRequest.kt
  - src/main/kotlin/com/catspell/api/waitlist/controller/WaitlistAdminController.kt
  - src/main/kotlin/com/catspell/api/waitlist/model/WaitlistDtos.kt
  - src/main/resources/application.yml
  - src/main/resources/application-dev.yml
  - src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql
findings:
  critical: 0
  warning: 7
  info: 7
  total: 14
status: issues_found
---

# Phase 19: Code Review Report

**Reviewed:** 2026-12-11
**Depth:** standard
**Files Reviewed:** 56 (plus `AdminSessionController.kt`, `WaitlistService.kt` and `InviteService.kt`, read for cross-reference)
**Status:** issues_found

## Summary

The core mechanics hold up under adversarial tracing.
- Failure evidence commits because services return sealed results and the controllers throw the 401 after the transaction closes.
- The TOTP replay guard is a single conditional UPDATE.
- Refresh rotation claims the token atomically before reading it.
- The audit table is protected by row and statement triggers, and its repository exposes no update or delete.
- `AdminAuditService.record` is `MANDATORY`, so an orphan audit row cannot be written.
- The admin JWT uses a separate key, issuer and audience, and both key checks and per-request live session lookups are in place.
- The user and admin filters reject each other's tokens.

I found no data-loss or auth-bypass defect that I could prove, so there are no critical findings. The warnings cover race windows, design residuals around enrollment and lockout, secret exposure in config and dev logging, and unbounded immutable audit growth.

## Warnings

### WR-01: Only `disable` re-verifies that the acting admin is still active

**File:** `src/main/kotlin/com/catspell/api/admin/account/AdminAccountService.kt:49-84, 119-131, 138-150, 157-175, 179-189` (also `src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt:37-66`)
**Issue:** The request filter checks the session and enabled flag, then the service transaction starts later. `disable` closes the gap with the `activeIds.none { it == principal.adminId }` check (line 105). `create`, `enable`, `resetTotp`, `resetPassword`, `unlock`, `issueInvite` and `convertWaitlistEntry` do not. A compromised admin who is being disabled can still complete one of these operations if it passed the filter just before the disable committed. The sharpest cases are `resetPassword` and `resetTotp` on another admin (account takeover) and `create` (a persistent new admin). The comment on line 104 states the intent but applies it to one method only.
**Fix:** Add a shared guard that row-locks the actor and throws if it is disabled. Call it first in every mutation.
```kotlin
private fun requireActorActive(principal: AdminPrincipal) {
    val actor = adminRepository.findByIdForUpdate(principal.adminId)
    if (actor == null || !actor.enabled) throw AdminAuthException()
}
```
Lock order matters. Take the actor lock before the target lock in a consistent order, or reuse the `lockActiveAdminIds` ordering, to avoid introducing a deadlock between two admins acting on each other.

### WR-02: Anyone holding only the password can enroll their own authenticator, and each password login rewrites the pending secret

**File:** `src/main/kotlin/com/catspell/api/admin/auth/AdminChallengeIssuer.kt:33-43`, `src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt:93`
**Issue:** For any admin with `totpConfirmedAt == null`, a correct password returns a `TOTP_ENROLL` challenge and the secret, so the second factor is not enforced until someone enrolls. That window reopens after every `resetTotp` and every env recovery. A phished or leaked password then lets the attacker enroll their own authenticator before the real owner does. There is also an availability problem. Every password-correct login generates a new secret and overwrites `totp_secret_enc`, so a second login, whether a retry or an attacker's, invalidates the QR code the legitimate admin just scanned. The legitimate admin's code then fails as `bad_code` and counts toward the lockout. D-01 accepts enrollment at first login, but it does not require an unauthenticated overwrite or an open window after resets.
**Fix:** Reuse the pending secret if one exists and was issued recently, and only generate a new one when it is absent or old. For stronger enrollment after a reset, add a one-time enrollment token or force a password change as part of `resetTotp`, so the old password alone cannot enroll.
```kotlin
// Idempotent within the challenge TTL; rotate only when no pending secret exists.
val secret = admin.totpSecretEnc?.let { totpSecretCipher.decrypt(it) }
    ?: totpService.generateSecret().also { admin.totpSecretEnc = totpSecretCipher.encrypt(it) }
```

### WR-03: `.env.example` ships publicly known admin signing and encryption keys that the app accepts as strong

**File:** `.env.example:12-13`, validated by `src/main/kotlin/com/catspell/api/admin/security/AdminJwtService.kt:156-175` and `src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt:24-25`
**Issue:** Decoded, `ADMIN_JWT_SECRET` is the ASCII phrase "dev-only-admin-jwt-signing-phrase-exactly-sixty-four-chars-wxyz!" (64 bytes) and `ADMIN_TOTP_ENCRYPTION_KEY` is the ASCII phrase "dev-only-admin-totp-key-32-chars" (32 bytes). The startup checks are length, base64 validity and distinctness from the user key. Both values pass, so a deployment that copies `.env.example` starts cleanly with keys that are in the public repository. The comment says "the application refuses to start without strong values", which is only true for missing or short values. Impact with the JWT key known: an attacker can forge challenge tokens. Forged access tokens still need a live session UUID. Impact with the TOTP key known: a database leak exposes every TOTP secret. The existing `jwt.secret` default in `application.yml` shows the same pattern.
**Fix:** Reject known dev values outside the `dev` profile, or leave blank placeholders in `.env.example`.
```kotlin
private val KNOWN_DEV_KEYS = setOf("ZGV2LW9ubHktYWRtaW4t...", /* .env.example values */)
check(adminSecret !in KNOWN_DEV_KEYS || devProfileActive) { "app.admin.jwt-secret is a published development value" }
```
A simpler option is to have `.env.example` carry empty values plus the `openssl rand -base64 64` instruction, and let `docker-compose` or a dev script generate them.

### WR-04: Unauthenticated callers can write unbounded rows into an audit table that cannot be pruned

**File:** `src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt:59-62, 75-79, 119-121`, `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql:78-91`
**Issue:** Every login attempt for an unknown email, a disabled account or a locked account writes an audit row. Each row carries an attacker-chosen `attempted_email` up to 255 characters and a `user_agent` up to 512. The per-IP limit is 5 requests per minute, but it is per IP, so a distributed caller is not bound by it. The D-10 triggers make DELETE and TRUNCATE impossible, so there is no retention, archiving or partitioning path. Disk growth and index bloat on four audit indexes become permanent, and the table can only be shrunk by dropping triggers.
**Fix:** Pick a retention strategy now, before the table is large. Options are a partitioned table by month with detach and archive, or a documented procedure that disables the trigger inside a maintenance migration. Also consider collapsing repeated `unknown_account` and `locked` rows for the same IP and email inside a short window.

### WR-05: A sole admin can be locked out repeatedly, and the env recovery does not clear the lock

**File:** `src/main/kotlin/com/catspell/api/admin/auth/AdminLockoutPolicy.kt:34-47`, `src/main/kotlin/com/catspell/api/admin/account/AdminRepository.kt:59-69`
**Issue:** Five wrong passwords from anyone lock a known admin email for 30 minutes, and the attacker can repeat this indefinitely. For a deployment with one admin, "unlock by another admin" does not exist. `applyEnvTotpRecovery` clears TOTP state but not `failed_attempts`, `locked_until` or the failure window. The only remedy is to wait or edit the database. The per-IP limit slows a single source but not a rotating one.
**Fix:** Have `applyEnvTotpRecovery` also reset `failedAttempts`, `failureWindowStartedAt` and `lockedUntil`, or add an env-driven unlock mirroring the recovery request id. Consider making the lock key `(account, IP)` for the first failures so one source cannot lock out the owner.

### WR-06: The dev profile logs bound SQL parameters, which now include admin credentials and secrets

**File:** `src/main/resources/application-dev.yml:15-19`
**Issue:** `org.hibernate.type.descriptor.sql.BasicBinder: TRACE` and `org.hibernate.SQL: DEBUG` print every bound value. The setting itself is old, but this phase adds tables that carry `password_hash`, `totp_secret_enc`, `token_hash`, `attempted_email` and the bootstrap admin's hash. Combined with WR-03, where the dev encryption key is public, the logged pending TOTP ciphertext is decryptable by anyone who sees the dev logs. `org.springframework.security: DEBUG` also logs request and header detail. The admin code deliberately avoids logging secrets, and this configuration undoes that.
**Fix:** Drop `BasicBinder: TRACE` from the dev profile and enable it ad hoc when needed. At minimum, document that dev logs hold credentials and must never be shared or shipped.

### WR-07: A harmless concurrent refresh, or a replay after the cap, is treated as token theft

**File:** `src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt:96, 153-170`
**Issue:** Two parallel refreshes of the same token (two tabs, or a client retry after a lost response) behave this way. The loser blocks on the row lock until the winner commits. It then reads `used_at != null` and runs the reuse branch, which revokes the whole session, including the new token the winner just received. The operator is logged out and a `ADMIN_REFRESH_REUSE_DETECTED` row is written. The same branch fires when a used token is replayed after the 8-hour cap, because the session is not yet revoked, so the audit gets a false theft signal. D-14 asks for family revocation on reuse, but it does not require treating an overlap of a few hundred milliseconds as theft.
**Fix:** Add a short grace window. If `usedAt` is within a few seconds of `now`, return `Failed` without revoking. Skip the reuse branch when the session or token is already past `expiresAt`.
```kotlin
if (token.usedAt != null && Duration.between(token.usedAt, now) <= REUSE_GRACE) return RefreshResult.Failed
if (!now.isBefore(token.expiresAt)) return RefreshResult.Failed
```

## Info

### IN-01: Stale plan-number comments describe code as not yet written

**File:** `src/main/kotlin/com/catspell/api/admin/auth/AdminAuthController.kt:16-18`, `src/main/kotlin/com/catspell/api/admin/session/AdminRefreshToken.kt:13-14`, `src/main/kotlin/com/catspell/api/admin/session/AdminRefreshTokenRepository.kt:10`, `src/main/kotlin/com/catspell/api/admin/session/AdminSessionDtos.kt:21`, `src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt:33-34, 186`, `src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordService.kt:8`, `src/main/kotlin/com/catspell/api/admin/auth/TotpService.kt:14-15`, `src/main/kotlin/com/catspell/api/admin/auth/TotpSecretCipher.kt:10-11`
**Issue:** The KDoc says "arrive in plans 19-11 and 19-14", "Declaration only in plan 19-09" and "plan 19-04 registers the bean", but the password, refresh, logout and bean-registration code all exist. The controller comment is also wrong about where the refresh and logout endpoints live (`AdminSessionController`).
**Fix:** Rewrite the comments to describe current behavior and drop the plan numbers.

### IN-02: `create` maps every `DataIntegrityViolationException` to "email exists"

**File:** `src/main/kotlin/com/catspell/api/admin/account/AdminAccountController.kt:41-46`, `src/main/kotlin/com/catspell/api/admin/account/AdminAccountService.kt:50`
**Issue:** The DTO limits the email to 255 characters before `trim().lowercase()`, and Unicode lowercasing can lengthen a string (for example "İ" becomes two characters). A value over 255 characters after lowercasing violates `VARCHAR(255)` and is reported as `ADMIN_EMAIL_EXISTS`, which is the wrong error. Any other integrity failure is mislabeled the same way.
**Fix:** After normalizing, `require(email.length <= 255)`. Inspect the constraint name (`uq_admins_email`) before choosing the 409.

### IN-03: Attacker-controlled text is returned to the operator panel unsanitized

**File:** `src/main/kotlin/com/catspell/api/admin/audit/AuditDtos.kt:8-21`, `src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt:59-62`
**Issue:** `attemptedEmail` (any string up to 255 characters, since login only checks `@NotBlank`), `userAgent`, `reason` and `details` flow from unauthenticated or semi-trusted input into the audit list response. This is not an API vulnerability, but a panel that renders these fields as HTML would carry stored XSS against admins.
**Fix:** Document that the panel must treat these fields as plain text. Optionally validate the login email shape before it is stored.

### IN-04: The waitlist invite email is sent before the audit row is written

**File:** `src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt:53-65`
**Issue:** `waitlistService.convertToInvite` performs the external email send inside the transaction, and the audit insert comes afterwards. If the audit insert fails, the conversion rolls back but the email carrying the code has already left. The code then fails at redemption, which is safe, but the operator sees a 500 and the recipient has a dead code. `WaitlistService` already documents this residual for timeouts, not for audit failure.
**Fix:** Acceptable if documented. To tighten it, write the audit row first with the entry id and keep the send as the last step in the transaction.

### IN-05: The admin JWT filter turns infrastructure errors into 401 without logging

**File:** `src/main/kotlin/com/catspell/api/admin/security/AdminJwtAuthenticationFilter.kt:45-52`
**Issue:** `catch (_: Exception)` covers the database lookup as well as token parsing, so a database outage looks like an invalid token and is invisible in logs. Operators get logged out and no trace exists to explain why.
**Fix:** Catch `AdminAuthException` as an auth failure, and let other exceptions propagate or log them once at WARN with the exception type only.

### IN-06: Sessions and refresh tokens are never purged

**File:** `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql:31-56`
**Issue:** Every successful login adds an `admin_sessions` row plus one `admin_refresh_tokens` row per rotation (roughly 32 per 8-hour session at a 15-minute cadence). Nothing deletes expired or revoked rows. Growth is slow but unbounded.
**Fix:** Add a scheduled cleanup for sessions past `expires_at` or `revoked_at` plus a retention period. The `ON DELETE CASCADE` already removes their tokens.

### IN-07: The audit trigger protects against application bugs, not against the app's own database role

**File:** `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql:79-91`
**Issue:** D-10 defers a REVOKE-based role split, so the app role owns the table and can run `ALTER TABLE ... DISABLE TRIGGER` or `DROP TRIGGER`. An SQL injection or a compromised application can silently edit history. The AdminAuditLog javadoc and the phase docs should say this so the "append-only" claim is not read as tamper-proof.
**Fix:** Record the limitation in the audit guide, and track the deferred role split (separate migration owner, app role with INSERT and SELECT only) as follow-up work.

---

_Reviewed: 2026-12-11_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
