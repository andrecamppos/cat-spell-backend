# Phase 19: Admin Identity & Audit - Context

**Gathered:** 2026-12-10
**Status:** Ready for planning

<domain>
## Phase Boundary

Operators sign in with their own credentials (separate `admins` table, own JWT key/issuer/audience) plus a TOTP second factor, hold a 15-minute access token and a rotating refresh token (8h absolute cap), and every admin login and mutation writes an append-only audit row in the same transaction. The shared `X-Admin-Token` is retired; invite and waitlist operator endpoints move to admin JWT at the same URLs. Requirements: ADM-01, ADM-08, ADM-09, ADM-10, ADM-11, ADM-12, ADM-13.

Already locked upstream (REQUIREMENTS / STATE): migrations start at V26; single admin role (`role` column defaulting to `ADMIN`); audit `details` is TEXT not jsonb.

</domain>

<decisions>
## Implementation Decisions

### TOTP enrollment & recovery
- **D-01:** TOTP enrolls at first login. After password success with no confirmed secret, the server generates the secret, returns an `otpauth://` URI, and the admin confirms with a first valid code. Secret is stored AES-GCM encrypted at rest (key from env). No TOTP secret in env.
- **D-02:** No recovery codes. A lost authenticator is fixed by another admin's audited "reset TOTP" action; for a sole admin, an env-triggered bootstrap reset path (planner decides the mechanism, must be idempotent and audited).
- **D-03:** Standard RFC 6238 (SHA-1, 6 digits, 30s), accept ±1 step for clock skew. Store the last-used time step per admin and reject any code at or before it (replay protection).

### Admin lifecycle management
- **D-04:** Minimal management API under `/api/admin/admins`: create, list, disable/enable, reset another admin's TOTP, reset another admin's password. All audited with mandatory reason.
- **D-05:** Disabling takes effect on the very next request: the admin JWT filter loads the admin row (or a short, explicitly invalidated cache) and rejects disabled admins; disabling also revokes their refresh tokens.
- **D-06:** Cannot disable yourself and cannot disable the last active admin (409).
- **D-07:** New admin gets a creator-set temporary password and must change it before TOTP enrollment/session issuance (`must_change_password` flag). Self-service password change requires the current password, revokes that admin's refresh tokens, and is not reason-gated.

### Audit scope, reason & immutability
- **D-08:** Mandatory `reason` on every admin mutation except own session/password ops (login, refresh, logout, own password change). Covers invite issue, waitlist convert, admin create/disable/enable/TOTP-reset/password-reset, and all future moderation actions. Existing invite/waitlist request bodies gain a required `reason`.
- **D-09:** `admin_audit_log` row fields: actor admin id (nullable for failed logins), attempted email for failed logins, action, target type/id, reason, outcome (SUCCESS/FAILURE), IP (via the trusted-proxy-aware resolver), user agent, TEXT `details`. Written in the same transaction as the mutation; failed-login rows are written even though the login "fails".
- **D-10:** Append-only enforced by a DB trigger rejecting UPDATE, DELETE and TRUNCATE, verified by a Testcontainers test. No REVOKE-based role split (no separate migration role locally).
- **D-11:** Audit list (ADM-13) filters: actor, action, target, outcome, date range. Newest first, keyset pagination, bounded page size.

### Lockout & login contract
- **D-12:** Lockout: 5 failures within a 15-minute window locks the account for 30 minutes, auto-unlock. Password and TOTP failures both count. Per-account counter on top of the existing per-IP rate limit. Another admin can unlock early (audited, in the D-04 API).
- **D-13:** Two-step login: `POST /api/admin/auth/login` (email+password) returns a 5-minute signed challenge token (purpose claim, not usable as access token); `POST /api/admin/auth/totp` (challenge + code) returns the session. Forced password change and TOTP enrollment are challenge-gated states of the same flow. Unknown email and wrong password return the same error (enumeration-safe).
- **D-14:** Endpoints live under `/api/admin/auth/*` (login, totp, refresh, logout, change-password). Refresh token is returned in the JSON body (no cookie, no CSRF). Refresh rotates, tokens stored hashed, 8h absolute cap from login, reuse of a rotated token revokes the session family.
- **D-15:** Admin CORS is a config-driven allowlist (`ADMIN_ALLOWED_ORIGINS`), deny-by-default when empty, mirroring `WaitlistCorsPolicy`.
- **D-16:** First admin bootstrapped idempotently from env (email + password); created with `must_change_password` so the env password is not the long-term credential. Restart creates no duplicate.

### Claude's Discretion
- JWT claim layout, TOTP library vs hand-rolled (spike called out in STATE), exact table/column names, challenge-token implementation, how the env-triggered sole-admin TOTP reset works, cache vs per-request DB lookup for the disabled check, keyset cursor format, exact error codes.

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Milestone scope
- `.planning/REQUIREMENTS.md` — ADM-01, ADM-08..ADM-13 acceptance wording
- `.planning/ROADMAP.md` §Phase 19 — goal and 5 success criteria
- `.planning/STATE.md` §Decisions, §Blockers — V26 start, single role, TEXT details, Phase 19 spike items
- `.planning/notes/admin-moderation-design.md` — exploration decisions (separate admin identity)
- `.planning/research/SUMMARY.md`, `ARCHITECTURE.md`, `PITFALLS.md`, `STACK.md` — v2.3 research

### Existing code to replace or integrate
- `src/main/kotlin/com/catspell/api/common/security/AdminTokenFilter.kt` — legacy filter on `/api/admin/*`, retired by this phase
- `src/main/kotlin/com/catspell/api/common/security/AdminTokenGuard.kt` — legacy constant-time token check, retired
- `src/main/kotlin/com/catspell/api/common/config/SecurityConfig.kt` — `/api/admin/**` is `permitAll` today
- `src/main/kotlin/com/catspell/api/common/security/JwtService.kt`, `JwtAuthenticationFilter.kt` — user JWT; admin JWT must use a separate key/iss/aud and be rejected here
- `src/main/kotlin/com/catspell/api/common/security/RateLimitFilter.kt`, `common/ratelimit/RateLimitBuckets.kt`, `TrustedProxyMatcher.kt` — per-IP throttling and client IP resolution
- `src/main/kotlin/com/catspell/api/common/config/WaitlistCorsPolicy.kt` — CORS pattern to mirror
- `src/main/kotlin/com/catspell/api/invite/controller/InviteAdminController.kt`, `waitlist/controller/WaitlistAdminController.kt` — endpoints moving to admin JWT
- `src/main/kotlin/com/catspell/api/auth/model/RefreshToken.kt`, `auth/service/AuthService.kt` — user refresh rotation/theft pattern to mirror (separately)
- `src/main/resources/db/migration/` — last migration is V25; new ones start at V26

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `RateLimitFilter` / Caffeine-backed `RateLimitBuckets`: per-IP throttle for admin login.
- `TrustedProxyMatcher` and client-IP resolution: audit IP capture.
- `WaitlistCorsPolicy`: template for admin CORS.
- Hashed single-use token patterns (password reset, invites): reuse hashing approach for admin refresh tokens.
- Refresh-token rotation in `AuthService`: model for admin rotation logic.
- `ProblemDetailAuthenticationEntryPoint`, `GlobalExceptionHandler`: RFC 7807 errors.

### Established Patterns
- Filters registered via `FilterRegistrationBean` ahead of Spring Security; `/api/admin/**` is currently `permitAll` with the filter as the real boundary.
- Config via `@Value`, fail-fast on blank/short secrets (32-char minimum for the old admin token).
- Enumeration-safe identical responses; hashed-at-rest secrets; `AFTER_COMMIT` events for side effects.
- Flyway migrations with Testcontainers integration tests.

### Integration Points
- Replace `AdminTokenFilter` on `/api/admin/*` with an admin JWT filter; invite/waitlist controllers read the authenticated admin for audit.
- `JwtAuthenticationFilter` must reject admin tokens; admin filter must reject user tokens.
- Invite and waitlist admin mutations get the audit writer and a required `reason`.

</code_context>

<specifics>
## Specific Ideas

No specific requirements — open to standard approaches, following the decisions above.

</specifics>

<deferred>
## Deferred Ideas

- Recovery codes for TOTP (revisit if sole-admin lockouts happen)
- Role split (moderator/admin) — already in Future Requirements
- Refresh token in httpOnly cookie — revisit when the panel origin is known
- REVOKE-based audit protection with a separate migration role

</deferred>

---

*Phase: 19-Admin Identity & Audit*
*Context gathered: 2026-12-10*
