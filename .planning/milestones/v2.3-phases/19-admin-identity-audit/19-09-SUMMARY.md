---
phase: 19-admin-identity-audit
plan: 09
subsystem: auth
tags: [admin-login, lockout, totp-challenge, enumeration-safety, audit, kotlin, spring-security]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 admin entities, row-locking repository and MANDATORY audit writer; 19-02 password/TOTP/cipher primitives; 19-04 AdminJwtService challenge tokens and test harness; 19-05 admin chain that leaves POST /api/admin/auth/login public"
provides:
  - "POST /api/admin/auth/login: correct password returns a state-derived challenge (PASSWORD_CHANGE_REQUIRED, TOTP_ENROLLMENT_REQUIRED, TOTP_REQUIRED) and never a session"
  - "AdminLockoutPolicy: 5 failures per half-open 15-minute window lock for 30 minutes (isLocked, clearIfExpired, recordFailure, recordSuccess)"
  - "AdminChallengeIssuer.issueFor(admin) (MANDATORY propagation), reused by plan 19-11"
  - "Sealed LoginResult so failure counters and ADMIN_LOGIN_FAILED / ADMIN_ACCOUNT_LOCKED rows commit although the answer is 401"
  - "Declaration-only AdminRefreshToken mapping and AdminRefreshTokenRepository (findByTokenHash, strict single-use claim) for plans 19-10 and 19-14"
affects: [19-10, 19-11, 19-12, 19-14, 19-15]

requirements-completed: [ADM-08, ADM-10, ADM-12]

actuals:
  tokens: 10500
  tasks: 3
  commits: 3
plan_head_before: 04b561c1a1f4768b35f36322f5bbff645d61cf14
plan_head_after: 70fb6f84f5e4c2e41e5241bafcbf101ff214360f

tech-stack:
  added: []
  patterns:
    - "Failure paths return a sealed result; the controller throws the generic 401 after the service transaction committed, so counters and audit rows are not rolled back"
    - "Unknown, disabled and locked accounts burn one BCrypt comparison (dummyMatches) so timing matches a wrong password"
    - "Correct password alone never resets counters; only a completed second step (plan 19-10) calls recordSuccess"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthDtos.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminLockoutPolicy.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminChallengeIssuer.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthService.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminAuthController.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminRefreshToken.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminRefreshTokenRepository.kt
    - src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminLockoutIntegrationTest.kt
  modified: []

key-decisions:
  - "A locked account returns the identical generic 401; the lock is visible only in the audit row details (locked_until=...), resolving RESEARCH question 2"
  - "Disabled and locked accounts never touch counters; an expired lock is cleared (and updatedAt stamped) when observed at the start of the next login"
  - "A correct password writes no audit row (success evidence belongs to the completed second step in plan 19-10)"

patterns-established:
  - "Lock-then-compare under findByEmailForUpdate: BCrypt runs while the admin row lock is held, which serializes parallel guessing at the cost of per-account throughput"

duration: 19 min
completed: 2026-12-10
status: complete

coverage:
  - id: D1
    description: "A correct password returns only a state-derived challenge (three states), never an admin_sessions or admin_refresh_tokens row, with a fresh encrypted pending secret on each enrollment login"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#correct password with a confirmed totp returns a TOTP challenge and never a session"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#an admin without a confirmed totp gets an enrollment challenge with a fresh encrypted secret each time"
        status: pass
    human_judgment: false
  - id: D2
    description: "Five failures per 15-minute window lock for 30 minutes, exact at 4/5, 14:59/15:00 and 29:59/30:00, with no accumulation while locked and exact counting under five parallel attempts"
    requirement: ADM-08
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLockoutIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "Unknown email, wrong password, over-length password, disabled and locked accounts return byte-identical 401 bodies, each leaving one committed FAILURE audit row"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#five different failure causes give byte identical responses and one audit row each"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLoginIntegrationTest.kt#the counter increment and the audit row are committed although the answer is 401"
        status: pass
    human_judgment: false
  - id: D4
    description: "Timing parity of unknown, disabled and locked accounts with a wrong password (one BCrypt comparison each) is implemented but not measured by a timing test"
    requirement: ADM-08
    verification: []
    human_judgment: true
    rationale: "Timing equivalence is asserted by code structure (dummyMatches on every non-password path), not by a wall-clock test, which would be flaky."
---

# Phase 19 Plan 09: Admin login password step Summary

**Two-step admin login, step one: `POST /api/admin/auth/login` verifies the password enumeration-safely, applies the 5-in-15-minutes / 30-minute per-account lockout under a row lock, audits every failure in the same committed transaction, and returns a state-derived challenge instead of a session.**

## Performance

- **Duration:** 19 min (2026-12-10T18:29:29Z to 18:48:08Z)
- **Tasks:** 3
- **Files:** 9 created (7 main, 2 test), 0 modified

## Accomplishments

- A correct password yields `PASSWORD_CHANGE_REQUIRED`, `TOTP_ENROLLMENT_REQUIRED` or `TOTP_REQUIRED` re-derived from the database on every login, with a 5-minute purpose-bound challenge token and `Cache-Control: no-store`. No session or refresh-token row exists afterwards. Each enrollment login stores a new AES-GCM-encrypted pending secret and shows it once.
- Failure results are sealed values: the counter update and the `ADMIN_LOGIN_FAILED` (plus `ADMIN_ACCOUNT_LOCKED` on the fifth) rows commit, then the controller throws the generic 401.
- The lockout window is half-open and exact to the second; locked accounts do not accumulate or extend; a correct password between failures does not reset the counter; five parallel wrong passwords end with exactly five failures, one lock row and five failure rows (three consecutive green runs of the class).
- Five failure causes return byte-identical 401 bodies; a 73-byte password is a 401 (never 500); oversized, blank, missing and malformed input is a side-effect-free 400.
- `AdminRefreshToken` and its repository (`findByTokenHash`, strict `expiresAt > :now` single-use `claim`) are mapped, and `AdminAuditMigrationTest` still validates them against the real V26.

## Task Commits

1. **Task 1: Password step end to end (tracer)** - `f48f7e7` (feat)
2. **Task 2: Lockout thresholds, window arithmetic and concurrency** - `fda0210` (test)
3. **Task 3: Enumeration safety, failure evidence and input edges** - `70fb6f8` (test)

Tracer gate (Task 1): interactive run, `end-of-phase` mode, automated-only `<verify>`; `AdminLoginIntegrationTest` (4) and `AdminAuditMigrationTest` (5) passed before expansion.

## Verification

- `./gradlew test --tests "*AdminLoginIntegrationTest" --tests "*AdminLockoutIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest"`: 9 + 8 + 9 tests, 0 failures.
- `AdminLockoutIntegrationTest` alone, three consecutive `cleanTest` runs: 8/8 each.
- Task 1 acceptance greps: `Propagation.MANDATORY` 2, `dummyMatches` 3, `claim` 3, `expiresAt > :now` 1.

## Deviations from Plan

None - plan executed exactly as written. Tasks 2 and 3 were test-only commits because the Task 1 implementation already satisfied every behavior on first run, so no service or policy defect surfaced; no assertion was weakened.

## Issues Encountered

None.

## Known Stubs

None. The refresh-token files are intentionally declaration-only (documented in the plan); plans 19-10 and 19-14 consume them.

## Threat Flags

None. The only new surface is the planned public login endpoint, covered by T-19-28 to T-19-30 (byte-identical bodies, row-locked counters, committed evidence). T-19-31 (deliberate lockout of a real operator) remains an accepted risk mitigated by the per-IP throttle, auto-expiry and the plan 19-12 unlock.

## Next Phase Readiness

Plan 19-10 can call `AdminLockoutPolicy.recordFailure/recordSuccess` and `AdminChallengeIssuer`, validate the challenge it receives from this endpoint with `AdminJwtService.parseChallenge`, and issue sessions and refresh tokens using the mapped `AdminRefreshToken` entity. Plan 19-11 reuses `AdminChallengeIssuer.issueFor` after a forced password change.

## Self-Check: PASSED

- All 9 created files exist on disk; commits `f48f7e7`, `fda0210`, `70fb6f8` are ancestors of HEAD.
- Plan-level verification and all task acceptance criteria re-run green (see Verification).

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
