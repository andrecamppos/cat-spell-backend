---
phase: 19-admin-identity-audit
plan: 14
subsystem: api
tags: [spring-boot, refresh-token-rotation, reuse-detection, session, audit, admin]
status: complete

requires:
  - phase: 19-admin-identity-audit
    provides: "19-09 AdminRefreshTokenRepository.claim; 19-10 AdminSessionService.issue and the two-step login; 19-11 and 19-12 session-revoking password and account actions; 19-04 AdminJwtService.issueAccess cap"
provides:
  - "POST /api/admin/auth/refresh: atomic single-use rotation on the same session, new token expiring with the session, access exp capped at the session expiry"
  - "Reuse detection: a replayed rotated token revokes only its session (REFRESH_REUSE) and writes one ADMIN_REFRESH_REUSE_DETECTED row"
  - "POST /api/admin/auth/logout: current session revoked (LOGOUT), ADMIN_LOGOUT audited once, 204"
  - "AdminSessionService.refresh / logout, sealed RefreshResult, AdminRefreshRequest, AdminSessionController"
affects: [19-15, 19-16, operator-panel]

actuals:
  tokens: 10700
  tasks: 3
  commits: 3
plan_head_before: b39bcca238189d25e71e49c67dd13bf647694d21
plan_head_after: d18b55fd03cedfc11a5ab69907c738b2752d224d

tech-stack:
  added: []
  patterns:
    - "Claim first, read after: the conditional UPDATE runs before any read of the token row so a concurrent loser never sees a stale used_at"
    - "Refusals are a sealed value; the controller throws the generic 401 after the service transaction committed so reuse evidence persists"
    - "Evidence written only when the revoking UPDATE reports 1 row, so replays and double logouts add no further rows"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminSessionIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionDtos.kt

key-decisions:
  - "Revocation of refresh on disable, password change, TOTP reset, password reset and logout relies on session revoked_at plus findLiveAdminEmail; refresh rows are never deleted"
  - "A token whose claim succeeded but whose session is no longer live stays consumed (used_at set): a later replay finds a revoked session, so the revoke returns 0 and no spurious reuse row is written"
  - "Reuse of an unrevoked session whose admin was disabled out-of-band would revoke it and audit once; the normal disable path already revoked the session so it never reaches that branch"

requirements-completed: [ADM-09, ADM-12]

coverage:
  - id: D1
    description: "Refresh rotates a token end to end after a real two-step login; hashed storage; unchanged session expiry; no audit row on success"
    status: verified
    evidence: "AdminSessionIntegrationTest tests 1-4 (4 generations)"
  - id: D2
    description: "Reuse revokes only its session with one audit row; family isolation; ten concurrent rounds yield one 200 and one 401 and a revoked session"
    status: verified
    evidence: "AdminSessionIntegrationTest reuse, isolation, concurrency tests"
  - id: D3
    description: "8-hour cap exact: 7:59:59 succeeds and is capped, 8:00:00 refused; access exp = min(now+15m, session expiry); 14-minute chain never exceeds the cap"
    status: verified
    evidence: "AdminSessionIntegrationTest cap boundary, access expiry and chain tests"
  - id: D4
    description: "Disable, enable, self password change, TOTP reset, password reset and direct revocation all end refresh with zero new token rows"
    status: verified
    evidence: "AdminSessionIntegrationTest state-change tests"
  - id: D5
    description: "Unknown, malformed, max-length, expired, revoked-session and reused tokens answer a byte-identical 401; only reuse writes a row"
    status: verified
    evidence: "AdminSessionIntegrationTest uniform failure test"
  - id: D6
    description: "Logout revokes only the current session, audits once, kills bearer and refresh at once; second and tokenless logouts are 401 with no row"
    status: verified
    evidence: "AdminSessionIntegrationTest logout tests"
  - id: D7
    description: "Refresh validation is 400 with no side effects; no token or challenge is stored in any admin column"
    status: verified
    evidence: "AdminSessionIntegrationTest validation and evidence-sweep tests"
  - id: D8
    description: "claim returns 1 once then 0, 0 at expires_at == now, 1 at one millisecond after"
    status: verified
    evidence: "AdminSessionIntegrationTest claim contract test"

duration: 45min
completed: 2026-12-11
---

# Phase 19 Plan 14: Refresh and Logout Summary

**Rotating single-use refresh tokens with session-family revocation on reuse, an exact 8-hour cap, and an audited current-session logout, all driven through real two-step logins.**

## Accomplishments

- `POST /api/admin/auth/refresh` claims the presented token with one conditional UPDATE, then reads the row, requires the live admin/session lookup the request filter uses, and issues a new pair on the same session. The new refresh token expires at the session expiry and the access token is capped by `issueAccess`, so a session never outlives 8 hours.
- A replay of an already-rotated token revokes that session only (reason `REFRESH_REUSE`) and writes one `ADMIN_REFRESH_REUSE_DETECTED` FAILURE row naming the admin and the session; unknown and expired tokens write nothing. Ten concurrent two-thread rounds always gave one 200 and one 401, a revoked session, one reuse row, and a dead winner token.
- `POST /api/admin/auth/logout` revokes the current session (reason `LOGOUT`), writes `ADMIN_LOGOUT` once and returns 204; the bearer and the refresh token are dead immediately and the admin's other sessions are untouched.
- 22 integration tests in `AdminSessionIntegrationTest`, including the repository-level `claim` contract (once, equal-to-now, one millisecond later).

## Task Commits

1. Task 1 (tracer): rotate a refresh token end to end - `a021528`
2. Task 2: reuse detection, concurrency, cap and state changes - `eb02ea6`
3. Task 3: logout, validation and evidence sweep - `d18b55f`

## Deviations from Plan

None - plan executed exactly as written.

Notes: the plan-commit ledger was created after the first commit (from its parent) rather than before it; the base is the same HEAD (`b39bcca`).

## Threat Flags

None. No new surface beyond the two planned routes. T-19-52 (a leaked old token can burn a victim's session) is accepted as in the plan.

## Known Stubs

None.

## Self-Check: PASSED

Created files exist (`AdminSessionController.kt`, `AdminSessionIntegrationTest.kt`); commits `a021528`, `eb02ea6`, `d18b55f` are ancestors of HEAD; targeted packs (AdminSession, AdminChainBoundary, AdminLogin) green.

Full suite (detached `./gradlew test`, run after the final code commit `d18b55f`): 785 tests, 0 failures, 0 errors, 1 skipped (FcmSmokeTest), read from the Gradle XML reports (763 before this plan plus 22 new). Caveat: the Gradle wrapper process was lost when the session was interrupted, so no `BUILD SUCCESSFUL` line was captured; the verdict rests on the per-class XML reports, all written after the last test finished. A first full run was lost when the Podman containers were stopped mid-run and was discarded.
