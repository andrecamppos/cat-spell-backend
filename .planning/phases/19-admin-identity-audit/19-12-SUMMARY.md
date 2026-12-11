---
phase: 19-admin-identity-audit
plan: 12
subsystem: auth
tags: [admin-management, last-active-guard, row-locking, session-revocation, audit, kotlin, spring-security]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 admin repository (findByIdForUpdate, lockActiveAdminIds), revokeAllForAdmin and MANDATORY audit writer; 19-02 AdminPasswordService; 19-05 admin chain; 19-09 AdminLockoutPolicy and the login endpoint"
provides:
  - "GET/POST /api/admin/admins and POST /{id}/disable, /enable, /reset-totp, /reset-password, /unlock behind the admin chain, each mutation with a mandatory reason and one audit row in the same transaction"
  - "AdminAccountService: create with a creator-set temporary password, list, disable with row-locked last-active guard, enable, reset TOTP, reset password, unlock, self-action refusal"
  - "AdminConflictException(code, message) mapped to 409 with a code property: SELF_ACTION_NOT_ALLOWED, LAST_ACTIVE_ADMIN, ADMIN_EMAIL_EXISTS, ADMIN_STATE_UNCHANGED"
  - "Session revocation reason codes ADMIN_DISABLED, TOTP_RESET, PASSWORD_RESET"
affects: [19-07, 19-14, 19-15, 19-16]

requirements-completed: [ADM-08, ADM-09, ADM-12]

actuals:
  tokens: 13000
  tasks: 3
  commits: 3
plan_head_before: c4bf4ad5c3a9f4363dab4cecfca03a0ce721571e
plan_head_after: 8887d2865930454208d2356cd6410a059f2748b0

tech-stack:
  added: []
  patterns:
    - "Lock order for multi-row admin flows: lockActiveAdminIds() (id order) first, then findByIdForUpdate(target); the loser of a race re-reads the winner's committed state"
    - "Business rejections throw before any write so the transaction rolls back and no audit row exists; only successful mutations are audited"
    - "Unique-email race resolved by saveAndFlush inside the service plus a DataIntegrityViolationException to AdminConflictException translation in the controller"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/account/AdminAccountDtos.kt
    - src/main/kotlin/com/catspell/api/admin/account/AdminAccountService.kt
    - src/main/kotlin/com/catspell/api/admin/account/AdminAccountController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt
    - src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt

key-decisions:
  - "Self-targeting is refused (409 SELF_ACTION_NOT_ALLOWED) for all five target actions including enable, not only the four the plan names; a live admin is always enabled so self-enable would only ever be a state-unchanged answer"
  - "The creation email is trimmed, lowercased and shape-checked in the service (^[^@\\s]+@[^@\\s]+$) instead of @Email on the DTO, because @Email rejects the padded address the plan's Test 1 posts"
  - "The acting admin's membership in the locked active set is checked after the last-active guard, so a lone disabled actor sees LAST_ACTIVE_ADMIN and a disabled actor among others sees the generic 401"
  - "Reasons are trimmed before they reach the audit row; the 1000-character limit applies to the raw value"

patterns-established:
  - "AdminSummary exposes only id, email, enabled, mustChangePassword, totpEnrolled, locked, lockedUntil, createdAt; tests assert the exact key set and scan for hash text"

duration: "about 22 min of active work plus about 15 min of Testcontainers verification runs"
completed: 2026-12-10
status: complete

coverage:
  - id: D1
    description: "An authenticated admin creates another admin with a temporary password; the row holds only a BCrypt hash, must_change_password true, no TOTP; login returns PASSWORD_CHANGE_REQUIRED with no session; creation is audited with its reason and no credential"
    requirement: ADM-09
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt#creating an admin returns a summary with the forced-change state and no credential field"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt#the new admin logs in with the temporary password and only reaches the forced password change"
        status: pass
    human_judgment: false
  - id: D2
    description: "Disable takes effect on the target's next request (unexpired token is 401), revokes every session with reason ADMIN_DISABLED, and enable restores login; repeated enable or disable is 409 with no audit row"
    requirement: ADM-09
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt#disabling an admin cuts the unexpired token on the very next request and revokes every session"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt#enabling restores login, and repeating enable or disable is a 409 with no audit row"
        status: pass
    human_judgment: false
  - id: D3
    description: "Reset TOTP, reset password and unlock take effect immediately: enrollment, forced change and immediate login after unlock; each audited once with its reason and no secret"
    requirement: ADM-08
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt (reset-totp, reset-password and unlock tests)"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminLockoutIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Self-action, missing/blank/over-long reason, unknown or malformed target and missing bearer leave zero state change and zero audit rows"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt (self-action, reason-validation and unknown-target tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "The deployment is never left without an active admin: last-active guard, in-flight disabled actor refusal, 20-round mutual-disable race, crossed three-admin disables, concurrent same-email creation and audit atomicity"
    requirement: ADM-09
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAccountLifecycleIntegrationTest.kt (last-active, in-flight actor, mutual-disable, same-email, crossed-disable and atomicity tests)"
        status: pass
    human_judgment: false
---

# Phase 19 Plan 12: Admin account management Summary

**`/api/admin/admins`: operators can list, create (temporary password that only reaches the forced-change state), disable, enable, reset TOTP, reset password and unlock other operators, with mandatory reasons, same-transaction audit rows, immediate session revocation and a row-locked last-active guard that survives concurrent disables.**

## Performance

- **Duration:** about 22 min of active work plus Testcontainers verification runs (2026-12-10T22:38:49Z to about 23:00Z)
- **Tasks:** 3 (one tracer, two expansion)
- **Files:** 4 created (3 main, 1 test), 2 modified

## Accomplishments

- Create: email trimmed and lowercased, BCrypt hash only, `must_change_password` true, no TOTP, `created_by_admin_id` set, one `ADMIN_CREATED` row with the reason; the new admin's login returns `PASSWORD_CHANGE_REQUIRED` and no session exists. List ordered by creation time with id tie-breaker; the exact key set of every entry is asserted and no hash text appears.
- Disable: self-action refused, every enabled admin locked in id order, target locked, last-active guard, actor still-active check, then flag change plus session revocation (`ADMIN_DISABLED`) plus audit in one transaction; the target's unexpired token is 401 on the very next request and its login is the generic 401.
- Reset TOTP clears secret, confirmation and last-used step and revokes sessions (`TOTP_RESET`); next login is `TOTP_ENROLLMENT_REQUIRED`. Reset password stores a new hash, sets the forced-change flag, revokes sessions (`PASSWORD_RESET`); old password fails and the temporary one yields `PASSWORD_CHANGE_REQUIRED`; an 11-character password is a 400 with no change. Unlock clears counters and lock through `AdminLockoutPolicy.recordSuccess` and the correct password works at once; unlocking an unlocked admin is idempotent and audited.
- Races: 20 rounds of A and B disabling each other end with exactly one 200, exactly one enabled admin, exactly one `ADMIN_DISABLED` row and a working survivor; 5 rounds of concurrent same-email creation (different letter case) give one 201, one 409 `ADMIN_EMAIL_EXISTS`, one admin row, one audit row; 10 rounds of crossed three-admin disables keep audit rows equal to successes.

## Task Commits

1. **Task 1: Create an admin with a temporary password, list, forced-change login (tracer)** - `2026818` (feat)
2. **Task 2: Disable, enable, reset TOTP, reset password, unlock** - `8811e88` (feat)
3. **Task 3: Actor re-check inside the locked set and race/atomicity tests** - `8887d28` (feat)

Tracer gate (Task 1): interactive run, `end-of-phase` mode, automated-only `<verify>`; the 4 tracer tests passed end to end before expansion.

## Verification

- `./gradlew test --tests "*AdminAccountLifecycleIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest" --rerun`, three consecutive runs: 18/18 and 9/9, 0 failures each time (race tests stable).
- Task 2 gate: `AdminAccountLifecycleIntegrationTest` (12 at that stage) and `AdminLockoutIntegrationTest` (8), 0 failures. `compileKotlin` and `compileTestKotlin` succeed as part of every run.
- Acceptance greps: `AdminConflictException` 1 in `Exceptions.kt` and 2 in `GlobalExceptionHandler.kt`, `saveAndFlush` 2, `lockActiveAdminIds` 1, `LAST_ACTIVE_ADMIN` 1 (all at least 1).
- TDD note for Task 3: the in-flight-actor test failed first (nothing thrown), then passed after the actor-membership check was added.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Creation email validation without `@Email` on the DTO**
- **Found during:** Task 1
- **Issue:** The plan lists `@field:Email` but its Test 1 posts `"  New.Admin@Example.com "` and expects 201 with the normalized address; Bean Validation `@Email` rejects the padded value as a 400.
- **Fix:** DTO keeps `@NotBlank` and `@Size(max = 255)`; the service trims, lowercases and checks the shape with `^[^@\s]+@[^@\s]+$`, throwing `IllegalArgumentException` (400, before any write) otherwise.
- **Files modified:** AdminAccountDtos.kt, AdminAccountService.kt
- **Commit:** 2026818

**2. [Rule 3 - Blocking] Atomicity test needed the V26 foreign key added to the test schema**
- **Found during:** Task 3
- **Issue:** Test 18 relies on the audit insert failing on its foreign key. The default test profile builds the schema with Hibernate create-drop and has no `admin_audit_log.actor_admin_id` foreign key (and no triggers), so a principal with no admins row did not fail.
- **Fix:** The test adds `fk_test_audit_actor` (the constraint production's V26 has) before the call and drops it in `finally`; the flag change and audit row then provably roll back together.
- **Files modified:** AdminAccountLifecycleIntegrationTest.kt
- **Commit:** 8887d28

**3. [Test tolerance] Mutual-disable loser may be 401 instead of 409**
- **Found during:** Task 3
- **Issue:** The plan expects the loser to be 409 `LAST_ACTIVE_ADMIN`. If the winner commits before the loser's filter check, the loser's session is already revoked and it is correctly refused 401 (D-05).
- **Fix:** The race tests require exactly one 200, accept 409 (asserting the code) or 401 for the loser, and assert the committed state (one enabled admin, one audit row, working survivor). No guarantee was weakened: a second success is impossible to pass.
- **Commit:** 8887d28

**4. [Rule 2 - Hardening] Self-action refusal also applies to enable**
- The plan names four actions for self-refusal; applying it to enable as well is a one-line uniform rule with no behavioral loss.

**Total deviations:** 4 (1 bug, 1 blocking, 1 test tolerance, 1 hardening). **Impact:** none on the contract; every plan truth holds.

## Issues Encountered

None. Tests 5 to 12 and the Task 3 race tests passed on first run except the deliberately RED in-flight-actor test and the schema-FK point above.

## Known Stubs

None.

## Threat Flags

None. The new surface is the planned `/api/admin/admins` route set behind the admin chain; T-19-40 to T-19-43 are mitigated as tested (self-action 409, last-active guard under locks, no credential in responses or audit, same-transaction audit with atomicity test). T-19-44 (out-of-band temporary password delivery) stays accepted and is documented in plan 19-16.

## Next Phase Readiness

Plan 19-07 (legacy token removal) edits the same two exception files and now builds on the `AdminConflictException` handler. Plan 19-14 refresh must refuse refresh tokens whose session is revoked (disable, TOTP reset and password reset all revoke sessions without deleting refresh rows).

## Self-Check: PASSED

- All 4 created files and both modified files exist; commits `2026818`, `8811e88`, `8887d28` are ancestors of HEAD; `git rev-list --count` from the recorded base gives 3.
- Task acceptance criteria and plan-level verification re-run green (see Verification).

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
