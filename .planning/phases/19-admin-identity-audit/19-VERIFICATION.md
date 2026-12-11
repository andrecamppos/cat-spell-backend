---
phase: 19-admin-identity-audit
verified: 2026-12-11T12:30:00Z
status: passed
score: 5/5 must-haves verified
behavior_unverified: 0
overrides_applied: 0
covered_files:
  - ".env.example"
  - ".planning/phases/19-admin-identity-audit/19-01-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-01-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-02-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-02-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-03-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-03-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-04-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-04-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-05-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-05-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-06-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-06-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-07-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-07-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-08-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-08-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-09-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-09-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-10-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-10-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-11-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-11-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-12-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-12-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-13-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-13-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-14-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-14-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-15-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-15-SUMMARY.md"
  - ".planning/phases/19-admin-identity-audit/19-16-PLAN.md"
  - ".planning/phases/19-admin-identity-audit/19-16-SUMMARY.md"
  - "src/main/kotlin/com/catspell/api/admin/account/Admin.kt"
  - "src/main/kotlin/com/catspell/api/admin/account/AdminAccountController.kt"
  - "src/main/kotlin/com/catspell/api/admin/account/AdminAccountDtos.kt"
  - "src/main/kotlin/com/catspell/api/admin/account/AdminAccountService.kt"
  - "src/main/kotlin/com/catspell/api/admin/account/AdminRepository.kt"
  - "src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLog.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLogRepository.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMeta.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMetaResolver.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AuditController.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AuditDtos.kt"
  - "src/main/kotlin/com/catspell/api/admin/audit/AuditQueryService.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminAuthController.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminAuthDtos.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminChallengeIssuer.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminLockoutPolicy.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordController.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordDtos.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordFlowService.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordService.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/TotpSecretCipher.kt"
  - "src/main/kotlin/com/catspell/api/admin/auth/TotpService.kt"
  - "src/main/kotlin/com/catspell/api/admin/bootstrap/AdminBootstrapRunner.kt"
  - "src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt"
  - "src/main/kotlin/com/catspell/api/admin/config/AdminClockConfig.kt"
  - "src/main/kotlin/com/catspell/api/admin/config/AdminCorsPolicy.kt"
  - "src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt"
  - "src/main/kotlin/com/catspell/api/admin/security/AdminAccessDeniedHandler.kt"
  - "src/main/kotlin/com/catspell/api/admin/security/AdminChallengePurpose.kt"
  - "src/main/kotlin/com/catspell/api/admin/security/AdminJwtAuthenticationFilter.kt"
  - "src/main/kotlin/com/catspell/api/admin/security/AdminJwtService.kt"
  - "src/main/kotlin/com/catspell/api/admin/security/AdminPrincipal.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminRefreshToken.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminRefreshTokenRepository.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminSession.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminSessionController.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminSessionDtos.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminSessionRepository.kt"
  - "src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt"
  - "src/main/kotlin/com/catspell/api/common/config/SecurityConfig.kt"
  - "src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt"
  - "src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt"
  - "src/main/kotlin/com/catspell/api/common/security/ClientIpResolver.kt"
  - "src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt"
  - "src/main/kotlin/com/catspell/api/common/security/RateLimitFilter.kt"
  - "src/main/kotlin/com/catspell/api/invite/controller/InviteAdminController.kt"
  - "src/main/kotlin/com/catspell/api/invite/model/IssueInviteRequest.kt"
  - "src/main/kotlin/com/catspell/api/waitlist/controller/WaitlistAdminController.kt"
  - "src/main/kotlin/com/catspell/api/waitlist/model/WaitlistDtos.kt"
  - "src/main/resources/application-dev.yml"
  - "src/main/resources/application.yml"
  - "src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql"
covered_digest: "v3:sha256:f88467f2a13b7d9c90398127e74afca2909e9d547e2ed14c61e7d17b46d222e7"
---

# Phase 19: Admin Identity & Audit Verification Report

**Phase Goal:** Operators sign in with their own credentials and a TOTP second factor, hold short-lived rotating sessions, and every admin login and mutation leaves a tamper-resistant audit record, with the shared `X-Admin-Token` gone.
**Verified:** 2026-12-11T12:30:00Z
**Status:** passed
**Re-verification:** No, initial verification

## Goal Achievement

### Observable Truths (ROADMAP success criteria)

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | First admin bootstrapped idempotently from env; password + TOTP required; password alone, wrong code or replayed code gives no session | VERIFIED | `AdminBootstrapRunner.bootstrapFirstAdmin` gates on `count() > 0` then `insertFirstAdminIfNone` (`WHERE NOT EXISTS ... ON CONFLICT DO NOTHING`), audit row only when `inserted == 1`. `AdminAuthService.login` returns only a `Challenge`; `verifyTotp` is the sole caller of `sessionService.issue`. Replay guard is the conditional UPDATE `claimTotpStep` (`totpLastUsedStep < :step`). Tests green: `AdminBootstrapIntegrationTest` (14), `AdminLoginIntegrationTest` (27), "a used code cannot be replayed, an earlier step is refused and a later step is accepted". |
| 2 | App JWT rejected on every admin route and admin JWT on every user route; failed logins rate-limited then lock out | VERIFIED | Separate `AdminJwtService` (own key `app.admin.jwt-secret`, startup check differs from `jwt.secret`, iss `catspell-admin`, aud `catspell-admin-api`/`-challenge`, HS512 pinned). Order-1 chain `/api/admin/**` in `AdminSecurityConfig`; user chain is order 2 and `denyAll()`s `/api/admin/**`. User `JwtService` verifies with the user key, so an admin token fails signature on user routes (and on `WebSocketAuthInterceptor`). `RateLimitFilter` has `ADMIN_AUTH` (5/min/IP) and `ADMIN_API` families. `AdminLockoutPolicy`: 5 failures in 15 min lock 30 min, shared by password and TOTP steps. Tests: `AdminTokenIsolationIntegrationTest` (6, route sweep both directions), `AdminChainBoundaryIntegrationTest` (9), `AdminRateLimitIntegrationTest` (7), `AdminLockoutIntegrationTest` (8). |
| 3 | 15-minute access token plus rotating refresh token, 8-hour absolute cap; disabling an admin fails the very next request | VERIFIED | `ACCESS_TTL` 15 min, `SESSION_CAP` 8 h. Refresh token stored as SHA-256 hex, claimed atomically (`claim` before read), new token expires at the session expiry (never extended), access `exp = min(now+15m, sessionExpiry)`. Reuse revokes the session and writes one `ADMIN_REFRESH_REUSE_DETECTED` row. `AdminJwtAuthenticationFilter` does a live `findLiveAdminEmail` lookup on every request (no cache); `disable` also revokes sessions. Tests: `AdminSessionIntegrationTest` (22), "disabling an admin cuts the unexpired token on the very next request and revokes every session", "refreshing every 14 minutes never extends past 8 hours and the crossing refresh is refused". |
| 4 | Invite and waitlist operator endpoints work at their URLs with an admin JWT; `X-Admin-Token` grants nothing anywhere | VERIFIED | `InviteAdminController` (`/api/admin/invites`) and `WaitlistAdminController` (`/api/admin/waitlist`, `/{id}/invite`) take `@AuthenticationPrincipal AdminPrincipal`. `AdminTokenFilter`, `AdminTokenGuard`, `TestAdminToken.kt` and `AdminTokenGuardStartupTest.kt` are deleted; `grep` of `src/main`, `.env.example`, `docker-compose.yml` for `admin-token`/`X-Admin-Token`/`INVITE_ADMIN_TOKEN` finds nothing (the only hits are negative tests and the cutover note in `docs/CONFIGURATION.md`). Sweep test runs with the legacy property set and asserts 401 on every protected admin route. |
| 5 | Every admin login (success or failure) and mutation writes an append-only audit row in the same transaction; reasonless actions rejected; audit list and filter; rows cannot be updated or deleted | VERIFIED | `AdminAuditService.record` is `Propagation.MANDATORY`. Failure evidence commits because services return sealed `Failed` values and controllers throw 401 after commit. Every mutation (`create/disable/enable/resetTotp/resetPassword/unlock`, `issueInvite`, `convertWaitlistEntry`) records one row with a `@NotBlank` `reason` DTO field. V26 has `BEFORE UPDATE OR DELETE` row trigger and `BEFORE TRUNCATE` statement trigger raising an exception; the repository exposes no update/delete. `GET /api/admin/audit` filters by actor, action, targetType, targetId, outcome, from/to with keyset pagination on the identity id. Tests: `AdminAuditMigrationTest` (5), `AdminAuditIntegrationTest` (6), `AdminAuditListIntegrationTest` (17), `AdminOperatorActionsIntegrationTest` (15), `AdminAccountLifecycleIntegrationTest` (18). |

**Score:** 5/5 truths verified (0 present-but-behavior-unverified). Every behavior-dependent truth (rotation, reuse revocation, replay, lockout, disable-next-request, trigger immutability) is covered by a passing named integration test.

### Required Artifacts

| Artifact | Status | Details |
|----------|--------|---------|
| `V26__create_admin_identity_and_audit.sql` | VERIFIED | `admins` (lowercase CHECK, unique email, ADMIN-only role CHECK), `admin_sessions`, `admin_refresh_tokens` (unique hash), `admin_audit_log` plus immutability triggers and four indexes |
| `admin/security/AdminJwtService.kt`, `AdminJwtAuthenticationFilter.kt` | VERIFIED | Separate key, issuer and audiences, strict exp, live lookup per request; filter is not a bean, constructed only inside the order-1 chain |
| `admin/config/AdminSecurityConfig.kt`, `common/config/SecurityConfig.kt` | VERIFIED | Order 1 admin chain, user chain order 2 with `/api/admin/**` denyAll backstop |
| `admin/auth/*` (login, TOTP, lockout, cipher, password flow) | VERIFIED | Substantive and wired; TOTP secret AES-256-GCM at rest; RFC 6238 hand-rolled with constant-time compare |
| `admin/session/*` | VERIFIED | Issue, atomic rotation, reuse detection, logout |
| `admin/audit/*` | VERIFIED | MANDATORY-propagation writer, query service via Criteria API with bound parameters, controller GET only |
| `admin/bootstrap/AdminBootstrapRunner.kt` | VERIFIED | Idempotent bootstrap and request-id-keyed TOTP recovery |
| `admin/account/*`, `admin/action/AdminOperatorActions.kt` | VERIFIED | All 6 account mutations and 2 operator actions audited with mandatory reason |
| `RateLimitFilter.kt` admin families | VERIFIED | `ADMIN_AUTH` and `ADMIN_API`, preflights never consume tokens |
| Legacy `AdminTokenFilter`/`AdminTokenGuard` | REMOVED (as required) | Files absent; no `src/main` reference |

### Key Link Verification

| From | To | Status | Details |
|------|----|--------|---------|
| `AdminAuthController` -> `AdminAuthService.login/verifyTotp` -> `AdminSessionService.issue` | WIRED | Session created only after a claimed TOTP step |
| `AdminSecurityConfig` -> `AdminJwtAuthenticationFilter` -> `AdminSessionRepository.findLiveAdminEmail` | WIRED | Live lookup on every request |
| `InviteAdminController`/`WaitlistAdminController` -> `AdminOperatorActions` -> `AdminAuditService.record` | WIRED | One transaction, principal from the token, never the body |
| `AdminAccountService.disable` -> `revokeAllForAdmin` | WIRED | Session revocation in the same transaction as the disable |
| `RateLimitFilter` -> `ClientIpResolver` <- `AdminRequestMetaResolver` | WIRED | Same resolver for throttle and audit IP |
| `AuditController` -> `AuditQueryService` -> `AdminAuditLog` | WIRED | Real DB query, no static return |

### Data-Flow Trace (Level 4)

| Artifact | Data | Source | Real Data | Status |
|----------|------|--------|-----------|--------|
| `AuditController.list` | `AuditPage.items` | Criteria query on `admin_audit_log` | Yes | FLOWING |
| `AdminAccountController.list` | `AdminSummary` | `AdminRepository.findAllByOrderByCreatedAtAsc` | Yes | FLOWING |
| `WaitlistAdminController.list` | entries | `WaitlistService.listByStatus` | Yes | FLOWING |

### Behavioral Spot-Checks and Test Evidence

Not run: the app needs Testcontainers (Podman) and the phase did not change after the recorded run. Evidence was recomputed from `build/test-results/test/*.xml` instead.

| Check | Result | Status |
|-------|--------|--------|
| Total suite from XML | 809 tests, 1 skipped, 0 failures, 0 errors (113 result files) | PASS (matches executor claim) |
| Skipped test | `FcmSmokeTest` only, unrelated to this phase | PASS |
| Phase-19 classes (33 files under `admin.*`, `InviteAdmin*`, `WaitlistAdmin*`) | all 0 failures, 0 errors | PASS |
| Staleness | no file under `src/` or `.env.example` is newer than the result XML; commits after the run touch only `.planning/` docs | PASS |

### Probe Execution

No probes declared by the phase plans and no `scripts/*/tests/probe-*.sh` exist. Step 7c: SKIPPED.

### Requirements Coverage

Every ID in the phase request appears in at least one PLAN `requirements:` frontmatter and is marked Complete in REQUIREMENTS.md. No orphaned IDs: the REQUIREMENTS.md traceability table maps exactly ADM-01, 08, 09, 10, 11, 12, 13 to Phase 19.

| Requirement | Source plans | Status | Evidence |
|-------------|--------------|--------|----------|
| ADM-01 | 19-01, 19-04, 19-05, 19-15, 19-16 | SATISFIED | Own `admins` table, own key, issuer and audiences; mutual rejection proven by the route sweep. See the explicit judgment below. |
| ADM-08 | 19-03, 19-08, 19-09, 19-12, 19-15, 19-16 | SATISFIED | Idempotent env bootstrap; per-IP `ADMIN_AUTH` bucket plus per-account lockout (5 failures, 30 min) |
| ADM-09 | 19-04, 19-05, 19-10, 19-11, 19-12, 19-14, 19-15, 19-16 | SATISFIED | 15 min access, hashed rotating refresh, 8 h absolute cap, live per-request check |
| ADM-10 | 19-02, 19-04, 19-08, 19-09, 19-10, 19-11, 19-15, 19-16 | SATISFIED | TOTP second step, conditional-UPDATE replay guard, AES-GCM secret at rest |
| ADM-11 | 19-06, 19-07, 19-15, 19-16 | SATISFIED | Legacy filter, guard and property removed; same URLs on admin JWT |
| ADM-12 | 19-01, 19-06, 19-09..19-12, 19-14..19-16 | SATISFIED | MANDATORY-propagation audit writer, same transaction, mandatory reason on all actions |
| ADM-13 | 19-13, 19-15, 19-16 | SATISFIED | Filterable keyset audit list, half-open date range, deterministic order |

#### ADM-01: separate-trust-domain judgment

ADM-01 was flagged as an interpretation. The requirement text is "own table, own JWT key, issuer and audience; an app JWT is rejected on admin routes and an admin JWT on user routes." It does not ask for a separate deployable or process. The implementation is a same-process, separate trust domain, and I judge that the requirement is met on every enumerated element:

- Own table: `admins`, with no foreign key to `users` and no reuse of the `users` table.
- Own key: `app.admin.jwt-secret`, decoded and validated in the `AdminJwtService` initializer (at least 64 bytes, must differ from `jwt.secret` both as text and as decoded bytes). Startup fails otherwise.
- Own issuer and audience: `catspell-admin`, with distinct access and challenge audiences. The parser requires issuer and audience and pins HS512.
- Admin-to-user direction: the user `JwtService` verifies with the user key, so an admin token fails on every user route and on the STOMP handshake.
- User-to-admin direction: the order-1 chain authenticates only through `AdminJwtAuthenticationFilter`. The user filter explicitly skips `/api/admin/**`, and the user chain `denyAll()`s that prefix as a fail-closed backstop.
- Challenge tokens cannot act as access tokens (different audience, purpose-checked).

Caveat, not a gap: user-side isolation rests on key difference alone (user tokens carry no iss/aud). That is sound because the admin key is startup-enforced to differ. Both keys live in the same process and environment, so the separation is logical, not an operational or blast-radius boundary. If the developer meant "separate deployment", that is outside the requirement text and the phase plans.

### Anti-Patterns Found

None blocking. A `TBD|FIXME|XXX|TODO|HACK` scan over the phase's `src/main` files and V26 found no markers. No stubs, hardcoded empty returns or console-only implementations were found in the admin packages.

### Code Review Warnings (19-REVIEW.md): does any defeat a must-have?

0 critical, 7 warnings, all dispositions `open`. None makes a truth fail. They are recorded for the developer's decision, not as gaps.

| ID | Does it defeat a must-have? | Assessment |
|----|-----------------------------|------------|
| WR-01 (only `disable` re-checks the actor is active under lock) | No | SC3 says the disabled admin's next request fails, and that holds (per-request live lookup). WR-01 is an in-flight TOCTOU window for a request that already passed the filter. Worth closing, as it is the sharpest on `resetPassword`/`resetTotp`/`create`. |
| WR-02 (password alone can enroll TOTP when none is confirmed; each login rewrites the pending secret) | No, but the closest to SC1 | A session still needs a valid code, so "password alone produces no session" holds mechanically. Effectively, though, an admin with no confirmed TOTP has no real second factor until enrolled, and the window reopens after each `resetTotp`. This is the accepted decision D-01 ("TOTP enrolls at first login"). The overwrite-on-every-login behavior is an availability and griefing problem on top of that. Developer decision recommended. |
| WR-03 (`.env.example` ships keys that pass validation) | No | The file labels them "LOCAL DEVELOPMENT ONLY", and the keys are distinct from `jwt.secret`. Risk is a deployment copying the file. Cheap mitigation: blank placeholders or a denylist outside the dev profile. |
| WR-04 (unbounded audit growth from unauthenticated attempts) | No | Append-only is satisfied. Operational retention is not designed. |
| WR-05 (sole admin can be re-locked; env recovery does not clear the lock) | No | ADM-08 lockout works as specified. The recovery gap is an ops trade-off. |
| WR-06 (dev profile logs bound SQL parameters) | No | Dev-only config; it does expose credential-bearing columns in dev logs. |
| WR-07 (parallel refresh treated as token theft) | No | D-14 family revocation is implemented and tested. A concurrent double-refresh logs the operator out, which is fail-safe but unfriendly. |

IN-07 is worth reading alongside SC5: "tamper-resistant" is delivered as DB triggers, not as a privilege split. The app's own DB role can still drop the triggers (decision D-10 deferred the REVOKE-based role split). SC5 only requires that rows cannot be updated or deleted, which holds for the application and for any role without trigger-management rights. The audit guide should state the limit.

### Human Verification Required

None. Every truth is backed by a passing integration test, and no truth is present-but-behavior-unverified. The WR-01..WR-07 dispositions are product and security decisions for the developer, not verification gaps.

### Gaps Summary

No gaps. The phase goal is achieved in the codebase: operator identity, TOTP login, rotating capped sessions, an append-only audit trail written in the same transaction, and removal of the shared `X-Admin-Token`. All seven requirement IDs are accounted for with implementation evidence. Suite state confirmed independently from the result XML: 809 tests, 0 failures, 1 skipped (`FcmSmokeTest`, unrelated).

---

_Verified: 2026-12-11T12:30:00Z_
_Verifier: Claude (gsd-verifier)_
