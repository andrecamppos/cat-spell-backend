---
phase: 19-admin-identity-audit
plan: 10
subsystem: auth
tags: [admin-login, totp, replay-guard, session, refresh-token, enrollment, audit, kotlin, spring-security]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 row-locking repository with claimTotpStep and the session entity; 19-02 TotpService and TotpSecretCipher; 19-04 AdminJwtService (issueAccess, parseChallenge); 19-09 password step, AdminLockoutPolicy, AdminChallengeIssuer and the declared AdminRefreshToken mapping"
provides:
  - "POST /api/admin/auth/totp: the only place a session is created; returns access token (15 min), one-time raw refresh token and the 8-hour session expiry with Cache-Control no-store"
  - "AdminSessionService.issue(admin, meta, now) (MANDATORY propagation, SESSION_CAP 8h) and AdminSessionService.hashToken for rotation in plan 19-14"
  - "AdminSessionTokens / AdminSessionResponse (+ toResponse) shared with refresh in plan 19-14"
  - "AdminAuthService.verifyTotp returning sealed TotpResult (Success, Failed) so failure evidence commits"
  - "First-login TOTP enrollment confirmation (ADMIN_TOTP_ENROLLED) on the first valid code against the pending secret"
affects: [19-11, 19-12, 19-14, 19-15, 19-16]

requirements-completed: [ADM-09, ADM-10, ADM-12]

actuals:
  tokens: 14000
  tasks: 3
  commits: 3
plan_head_before: 8fdea799b07a7def7e975dffd865e0e8e73db6c4
plan_head_after: 770ef77f8bed58989b22949f8ba6d7e4fd5a52c6

tech-stack:
  added: []
  patterns:
    - "Row lock (findByIdForUpdate) plus conditional claimTotpStep UPDATE on one path: of two parallel requests with one code exactly one claims the step; the loser is a counted replay failure"
    - "After a bulk @Modifying claim the managed entity is aligned (admin.totpLastUsedStep = step) so the flush cannot write a stale column back"
    - "Challenge state is re-derived from the admin row (disabled, locked, must-change, enrolled vs enrolling); state refusals audit but never touch counters, code failures share the password counter"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionDtos.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionService.kt
    - src/test/kotlin/com/catspell/api/admin/AdminTotpEnrollmentIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthDtos.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt

key-decisions:
  - "Challenge purpose TOTP requires a confirmed secret and TOTP_ENROLL requires an unconfirmed one with a stored pending secret; any other combination is refused with details state_changed and no counter change"
  - "An unparseable, expired or wrong-purpose challenge and an unknown admin id write no audit row, because no account can be named from them"
  - "Enrollment audit row ADMIN_TOTP_ENROLLED carries target ADMIN / admin id; ADMIN_LOGIN_SUCCESS carries target SESSION / session id; neither carries a token, secret or code"

patterns-established:
  - "Second-step failures: sealed Failed result, controller throws the generic 401 after commit (same shape as the password step)"

duration: "about 55 min of active work (wall clock shows a 2h20m host stall during one verification loop)"
completed: 2026-12-10
status: complete

coverage:
  - id: D1
    description: "Password then current code yields a session body (Bearer, access 900s, refresh, 8h session expiry, no-store); access token authenticates against the chain; ADMIN_LOGIN_SUCCESS target SESSION; counters reset"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#password then a current code returns a session body with no-store"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#the session expires 8 hours after login and the access token 900 seconds after"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#the access token authenticates and the success is audited with counters reset"
        status: pass
    human_judgment: false
  - id: D2
    description: "Refresh token stored only as SHA-256 hex; raw refresh, access and challenge tokens appear in no column of any admin table"
    requirement: ADM-09
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#the refresh token is stored only as its sha256 hex and the raw value is in no admin table"
        status: pass
    human_judgment: false
  - id: D3
    description: "Replay, step window (-1/0/+1 accepted, -2/+2 refused), shared password/code lockout, locked account cannot finish the second step, and two parallel identical requests yield one session"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt (replay, window, shared lockout, parallel code, reset tests)"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLockoutIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "First-login enrollment confirms only on a valid code, next login asks for a code, an old pending secret stops working after a fresh enrollment login, secrets never audited"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminTotpEnrollmentIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Challenge misuse: 299s accepted and 300s refused, wrong purpose, disabled, reset, confirmed, must-change, random string and access-token-as-challenge refused; malformed codes are side-effect-free 400s"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt (challenge misuse and validation tests)"
        status: pass
    human_judgment: false
---

# Phase 19 Plan 10: Admin TOTP step and session issuance Summary

**Two-step admin login, step two: `POST /api/admin/auth/totp` verifies the authenticator code with an atomic row-locked replay guard, confirms first-login enrollment, applies the shared lockout counters and is the only place a session is issued (hashed refresh token, 15-minute access token, 8-hour cap).**

## Performance

- **Duration:** about 55 min of active work (wall clock shows a 2h20m host stall inside one verification loop)
- **Tasks:** 3
- **Files:** 3 created (2 main, 1 test), 4 modified (3 main, 1 test)

## Accomplishments

- A password alone, a wrong code or a replayed code never produces a session. A valid code returns `accessToken`, `tokenType: Bearer`, `accessTokenExpiresAt` (login + 900 s, whole seconds), the raw `refreshToken` once, and `sessionExpiresAt` (login + 8 h), all with `Cache-Control: no-store`.
- Replay safety: `findByIdForUpdate` plus the conditional `claimTotpStep`; two parallel requests with the same code and challenge yield exactly one 200, one 401, one session row, one refresh row, one `ADMIN_LOGIN_SUCCESS` and a failure count of 1.
- The accepted window is exact: steps now-1, now, now+1 accepted; now-2 and now+2 refused; an earlier step than the stored one is refused even inside the window.
- Wrong codes and replays share the password counter (3 bad passwords + 2 bad codes lock); a locked account cannot finish the second step with a correct code; a completed second step clears counters and the window start.
- First login with no confirmed TOTP: the first valid code against the pending secret sets `totp_confirmed_at` and writes `ADMIN_TOTP_ENROLLED`; a wrong code leaves it unconfirmed; the next login returns `TOTP_REQUIRED`; a second enrollment login replaces the pending secret and the old secret's code is refused.
- Challenge state is re-derived from the row: 299 s old accepted, 300 s refused; PASSWORD_CHANGE purpose, access token, random string refused with no audit row; disabled, reset, already-confirmed and must-change accounts refused with an `ADMIN_TOTP_FAILED` row (`account_disabled`, `state_changed`, `password_change_pending`) and no counter change.
- The refresh token is stored only as SHA-256 hex; scans of all four admin tables and the audit columns find no raw refresh, access or challenge token and no TOTP secret.

## Task Commits

1. **Task 1: Password then code then session (tracer)** - `e8867ab` (feat)
2. **Task 2: Replay, window, lockout interplay and parallel code** - `68e2a92` (test)
3. **Task 3: Enrollment and challenge-misuse edges** - `770ef77` (test)

Tracer gate (Task 1): interactive run, `end-of-phase` mode, automated-only `<verify>`; `AdminLoginIntegrationTest` (13 tests at that point) passed before expansion.

## Verification

- `./gradlew test --tests "*AdminTotpEnrollmentIntegrationTest" --tests "*AdminLoginIntegrationTest" --tests "*AdminLockoutIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest"`: 4 + 27 + 8 + 9 tests, 0 failures. `compileKotlin` and `compileTestKotlin` succeed as part of every run.
- `AdminLoginIntegrationTest` alone with `--rerun`: three consecutive 27/27 runs after the final commit (and 19/19 on two of three runs at the Task 2 stage, see Issues Encountered).
- Task 1 acceptance greps: `claimTotpStep` 2, `SESSION_CAP` 3, `Propagation.MANDATORY` 2 (all at least 1).
- `AdminLockoutIntegrationTest` passed unchanged.

## Deviations from Plan

None - plan executed exactly as written. Tasks 2 and 3 were test-only commits because the Task 1 implementation satisfied every behavior on first run; no assertion was weakened and no service defect surfaced. One test-authoring adjustment, not a plan deviation: the enrollment audit-scan test does not assert the 6-digit code is absent from audit text, because a 6-digit run can legitimately occur inside an audit UUID and would make the test flaky; the secret, ciphertext and challenge token are asserted absent.

## Issues Encountered

During the first of three Task 2 stability loops, one run (the one that also showed a 2h20m wall-clock stall, consistent with a host sleep) reported `a completed second step resets earlier failures and clears the window start` as failed (19 tests, 1 failure). The report was overwritten by the next run and the failure was not reproducible: that test passed in the other two Task 2 loop runs, in the Task 3 combined run, and in all three final loops (27/27 each). The test uses only the mutable clock and deterministic wrong codes, so a logic cause is not evident; treated as an environment stall (Testcontainers/Podman), flagged here for the verifier.

## Known Stubs

None.

## Threat Flags

None. The only new surface is the planned public `POST /api/admin/auth/totp`, covered by T-19-32 to T-19-34 and already inside the strict per-IP `/api/admin/auth/` budget and the public-path allow-list of the admin chain. T-19-35 (enrollment takeover by whoever holds the temporary password first) remains an accepted residual.

## Flagged Assumption

After a successful code the next login needs a code from a later 30-second step (replay rule), so an operator logging in twice inside one step waits for the next code. Covered by the replay test.

## Next Phase Readiness

Plan 19-14 can reuse `AdminSessionResponse`, `AdminSessionTokens.toResponse()`, `AdminSessionService.hashToken` and the `AdminRefreshToken` rows written here for rotation and logout. Plan 19-11 can reuse `AdminChallengeIssuer.issueFor` and the `AdminAuthService.verifyTotp` path after the forced password change.

## Self-Check: PASSED

- All 3 created files and 4 modified files exist on disk; commits `e8867ab`, `68e2a92`, `770ef77` are ancestors of HEAD; `git rev-list --count` from the recorded base gives 3.
- Task acceptance criteria and plan-level verification re-run green (see Verification).

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
