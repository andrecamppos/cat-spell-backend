---
phase: 19-admin-identity-audit
plan: 11
subsystem: auth
tags: [admin-password, forced-change, session-revocation, lockout, audit, kotlin, spring-security]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 row-locking repository, revokeAllForAdmin and MANDATORY audit writer; 19-02 AdminPasswordService; 19-04 AdminJwtService.parseChallenge; 19-05 chain that leaves change-password public; 19-09 AdminLockoutPolicy, AdminChallengeIssuer and the sealed-result pattern"
provides:
  - "POST /api/admin/auth/change-password: forced mode (PASSWORD_CHANGE challenge + temporary password) returns the next state-derived challenge, never a session; self-service mode (access token) returns 204"
  - "AdminPasswordFlowService.change with sealed PasswordChangeResult (NextChallenge, Done, Failed) so counters and audit rows commit although the answer is 401"
  - "Session revocation reason PASSWORD_CHANGED applied to every session of the admin in the same transaction as the hash update"
  - "ADMIN_PASSWORD_CHANGED audit rows (SUCCESS with mode=forced or mode=self_service; FAILURE with a reason code) and ADMIN_ACCOUNT_LOCKED when a failure locks the account"
affects: [19-12, 19-14, 19-15, 19-16]

requirements-completed: [ADM-09, ADM-10, ADM-12]

actuals:
  tokens: 14500
  tasks: 3
  commits: 3
plan_head_before: 84a53485537520160e99786b26723c23b385f72c
plan_head_after: 5918cc7348ff08eaf621680c5584142a54e87d82

tech-stack:
  added: []
  patterns:
    - "findByIdForUpdate precedes every state check so parallel forced or self-service submissions serialize; the loser sees the cleared flag or the new hash and is refused"
    - "Policy checks (requireValidNewPassword, new differs from current) run only after the current password is verified and throw before any write, so a 400 leaves hash, counters, sessions and audit untouched"
    - "State refusals (disabled, locked, state_changed) audit without touching counters and burn one BCrypt compare; only a wrong current password counts toward the shared lockout"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordDtos.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordFlowService.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt
  modified: []

key-decisions:
  - "A blank challengeToken selects self-service mode (needs the access-token principal); a non-blank one selects forced mode and ignores any bearer"
  - "Unparseable, expired or wrong-purpose challenges, an anonymous request and an unknown admin id write no audit row because no account can be named; a disabled, locked or already-cleared account writes a FAILURE row with account_disabled, locked_until=... or state_changed"
  - "A correct current password does not reset the failure counters (D-12); success also stamps passwordChangedAt"
  - "Self-service change is not reason-gated and answers 204 with an empty body"

patterns-established:
  - "Password flow endpoints reuse the sealed-result plus controller-throws-401-after-commit shape of login and totp"

duration: "about 20 min of active work plus about 15 min of Testcontainers verification runs"
completed: 2026-12-10
status: complete

coverage:
  - id: D1
    description: "Forced change exchanges a temporary password for the next challenge (TOTP_ENROLLMENT_REQUIRED or TOTP_REQUIRED), clears the flag, writes the new hash, leaves zero session and refresh rows and one SUCCESS audit row"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt#forcing the change of a temporary password returns the enrollment challenge and no session"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt#an already enrolled admin gets a code challenge, not enrollment, after the forced change"
        status: pass
    human_judgment: false
  - id: D2
    description: "Self-service change returns 204, revokes every session (reason PASSWORD_CHANGED) and the old access token is 401 on the next request; the new password logs in and the old one is refused"
    requirement: ADM-09
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt#a self-service change returns 204 and revokes every session so the old token stops working"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt#a real login session and its refresh token row are revoked by a self-service change"
        status: pass
    human_judgment: false
  - id: D3
    description: "Password policy boundaries are exact (11/12 characters, 72/73 bytes, 111-byte multi-byte, equal to current) and a 400 leaves no state change"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt#new password length boundaries are exact in characters and bytes"
        status: pass
    human_judgment: false
  - id: D4
    description: "Wrong current password counts in the shared lockout, alone and mixed with login failures; locked and disabled accounts get the generic 401 with the failure evidence committed"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt (lockout, mixed-failure, disabled and locked tests)"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLockoutIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Challenge misuse matrix, 299s/300s boundary, replay after the flag cleared, and two parallel forced plus two parallel self-service submissions yield exactly one winner; no secret in any response or audit column"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminPasswordChangeIntegrationTest.kt (misuse, boundary, replay, concurrency, anonymous/malformed and secret-scan tests)"
        status: pass
    human_judgment: false
---

# Phase 19 Plan 11: Admin password change Summary

**`POST /api/admin/auth/change-password`: a temporary or reset password is exchangeable only for the next challenge (never a session), self-service change revokes every session of the admin, and a wrong current password counts toward the shared per-account lockout, all with committed audit evidence and exact policy and concurrency behavior.**

## Performance

- **Duration:** about 20 min of active work plus Testcontainers verification runs
- **Tasks:** 3 (one tracer, two test-expansion)
- **Files:** 4 created (3 main, 1 test)

## Accomplishments

- Forced mode: the PASSWORD_CHANGE challenge plus the temporary password yields `TOTP_ENROLLMENT_REQUIRED` (with otpauth URI and secret) or `TOTP_REQUIRED` for an already enrolled admin, `Cache-Control: no-store`, no session or refresh row, `must_change_password` cleared and one `ADMIN_PASSWORD_CHANGED` / SUCCESS row (`mode=forced`).
- Self-service mode: valid access token, current password and new password return 204; all sessions get `revoked_at` and `revoked_reason = PASSWORD_CHANGED`; the old and a second session's access tokens are 401 on the next request; the new password logs in, the old does not.
- Wrong current password counts in the same counter as login and code failures (5 lock; 3 bad logins + 2 bad changes lock); the correct password is then refused with the byte-identical generic 401; five `bad_current_password` FAILURE rows and one `ADMIN_ACCOUNT_LOCKED` row.
- Policy: 11 characters rejected, 12 accepted, 72 bytes accepted, 73 rejected, 37 three-byte characters (111 bytes) rejected, new equal to current rejected; every 400 leaves hash, counters, sessions and audit unchanged.
- Misuse: TOTP and TOTP_ENROLL purposes, an access token, a random string, an empty string and an unknown admin id all give the same generic 401 and no audit row; a disabled account's challenge writes `account_disabled`; 299 s accepted, 300 s refused; second use of a challenge writes `state_changed`.
- Concurrency: two parallel forced submissions with one challenge give one 200, one 401, one SUCCESS row and the winner's hash; two parallel self-service changes give one 204, one 401 and `failed_attempts = 1`.

## Task Commits

1. **Task 1: Forced change returns the next challenge, end to end (tracer)** - `110cba4` (feat)
2. **Task 2: Self-service change, revocation, policy edges, lockout counting** - `956139e` (test)
3. **Task 3: Challenge misuse, concurrency and failure-evidence edges** - `5918cc7` (test)

Tracer gate (Task 1): interactive run, `end-of-phase` mode, automated-only `<verify>`; the 4 tracer tests passed end to end (full class re-run after the final edit is part of the Task 2 and Task 3 runs) before expansion.

## Verification

- `./gradlew test --tests "*AdminPasswordChangeIntegrationTest" --tests "*AdminLoginIntegrationTest"`: 11 + 27 tests, 0 failures (Task 2 stage).
- `./gradlew test --tests "*AdminPasswordChangeIntegrationTest" --tests "*AdminLockoutIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest"`: 20 + 8 + 9 tests, 0 failures. `compileKotlin` and `compileTestKotlin` succeed as part of every run.
- `AdminPasswordChangeIntegrationTest` alone with `--rerun`, three consecutive runs: 20/20 each (concurrency tests stable).
- Task 1 acceptance greps: `revokeAllForAdmin` 1, `issueFor` 1 (both at least 1).

## Deviations from Plan

None - plan executed exactly as written. Tasks 2 and 3 were test-only commits because the Task 1 implementation satisfied every behavior on first run (including both concurrency tests); no assertion was weakened and no service defect surfaced. Test-authoring notes, not deviations: the refresh-token half of ADM-09 is proven at the session-table level (the session and its `admin_refresh_tokens` row exist from a real login, the session is revoked with `PASSWORD_CHANGED`, the access token is 401); a refresh attempt itself cannot be exercised until `POST /api/admin/auth/refresh` lands in plan 19-14, which must reject refresh tokens of a revoked session. The disabled-admin case is refused at the service (the filter lets an invalid token pass on the public change-password path), not at the chain, with no audit row because the principal is null.

## Issues Encountered

None.

## Known Stubs

None.

## Threat Flags

None. The only new surface is the planned public `POST /api/admin/auth/change-password`, covered by T-19-36 to T-19-39 and already inside the strict per-IP `/api/admin/auth/` budget and the public-path allow-list of the admin chain.

## Next Phase Readiness

Plan 19-14 refresh must treat a refresh token whose session has `revoked_at` set as invalid (self-service change revokes sessions, it does not delete refresh rows). Plan 19-12 (admin creation and reset) can rely on the forced mode accepting a PASSWORD_CHANGE challenge for any account with `must_change_password = true`.

## Self-Check: PASSED

- All 4 created files exist on disk; commits `110cba4`, `956139e`, `5918cc7` are ancestors of HEAD; `git rev-list --count` from the recorded base gives 3.
- Task acceptance criteria and plan-level verification re-run green (see Verification).

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
