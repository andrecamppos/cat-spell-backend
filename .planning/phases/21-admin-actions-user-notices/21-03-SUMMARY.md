---
phase: 21-admin-actions-user-notices
plan: 03
subsystem: moderation
tags: [spring-boot, kotlin, admin-audit, sanctions, suspend, ban, lift, notices]

requires:
  - phase: 21-admin-actions-user-notices
    provides: AdminModerationActions orchestrator and controller shape (plan 01), ModerationNoticeEvent pipeline and ModerationNoticeTestConfig (plan 02)
  - phase: 20-sanction-enforcement
    provides: SanctionService suspend/ban/lift, user_sanctions, AccountAccessGate, uq_user_sanctions_open_ban
provides:
  - "POST /api/admin/users/{id}/suspend (durationDays 1..365), /ban and /lift with mandatory reason, same-transaction audit rows USER_SUSPENDED, USER_BANNED, SANCTIONS_LIFTED"
  - "A3 conflict: suspending a banned user is 409 USER_ALREADY_BANNED; A2 no-op: repeat ban is 200 applied=false and a lift with nothing open is 200 liftedCount=0, neither audited nor notified"
  - "Suspend and ban publish ModerationNoticeEvent (SUSPENSION with end instant, BAN); lift publishes nothing"
  - "Audit coverage table, ADMIN_ROUTES, openapi operations and schemas, audit action docs; stale 'no route applies or lifts a sanction' sentences corrected"
affects: [21-04, 21-05, 22-reports-queue]

actuals:
  tokens: 14400
  tasks: 3
  commits: 3
plan_head_before: 2f658c190a899341fd1b6f2d754539aa76a81fb4
plan_head_after: 807a799e3d41d23f5d8ebb79d8a265d54348eccd

tech-stack:
  added: []
  patterns:
    - "Per-user row lock (userRepository.lockById) taken first in every sanction action: 404 for missing users, serializes concurrent actions, makes the open-BAN pre-check race-free"
    - "No-op and rejected actions return or throw before auditService.record and before publishEvent, so they leave no trace"
    - "Wrapper delegates every side effect to SanctionService; it only adds lock, conflict check, audit and notice"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
    - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - docs/CONFIGURATION.md
    - docs/API.md
    - docs/openapi.yaml

key-decisions:
  - "Suspend end is computed from the injected Clock (now plus Duration.ofDays), never the system clock; the response endsAt equals the stored ends_at and the notice date"
  - "Suspend takes the user lock and checks for an open BAN before calling SanctionService, so the 409 and the 404 are decided before any write"
  - "A repeat ban returns the existing BAN id with applied=false from the wrapper pre-check; SanctionService.ban re-takes the same lock so the call stays safe"
  - "Lift body carries reason only; it lives in the audit row because user_sanctions has no lift-reason column (A6)"

patterns-established:
  - "Plans 04 and 05 follow the same wrapper recipe: lock or existence check, domain call, audit, publish notice last"
  - "Integration tests for async notices clear the captured email list after registering the user, because registration itself sends a verification email"

requirements-completed: [SANC-01, ADM-06]

coverage:
  - id: D1
    description: "Suspend writes one SUSPENSION row ending at clock plus N days, locks the user out, revokes refresh tokens, writes USER_SUSPENDED in the same transaction and emails the notice with label, reason, end instant and appeal address"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt#tracer - a suspend writes the sanction, locks the user out, audits and emails the notice"
        status: pass
    human_judgment: false
  - id: D2
    description: "Duration bounds 1 and 365 accepted; 0, -1, 366, int max, missing, null, string and long overflow are 400 with no rows and no notice; reason and reasonCode validation; unknown user 404; 401 without admin token or with an app-user token; stacking"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "Ban writes one BAN row, ends matches, denylists the email, revokes tokens, audits and notifies; repeat ban is a silent 200 applied=false; ban on a suspended user keeps both rows; two concurrent bans collapse to one row, one audit row, one notice; suspending a banned user is 409 USER_ALREADY_BANNED with no trace"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Lift lifts all open sanctions with the principal's id, audits once with the reason, restores the old access token, sends no email or push; second lift and lift of a clean user are silent 200 no-ops; ban-ended matches stay ended"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Body adminId and liftedBy ignored; stored and audited admin ids come from the principal"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt#adminId and liftedBy in the body are ignored and the principal is stored"
        status: pass
    human_judgment: false
  - id: D6
    description: "Audit coverage equality guard covers the three routes (lift seeded with an open suspension); route, schema and audit action docs match the code; stale docs sentences corrected"
    requirement: SANC-01
    verification:
      - kind: integration
        ref: "./gradlew test --tests *AdminAuditIntegrationTest --tests *AdminDocsConsistencyTest --tests *SanctionDocsConsistencyTest"
        status: pass
    human_judgment: false

duration: 47min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 03: Suspend, Ban and Lift Summary

**Operators can suspend (1 to 365 days), ban and lift users through three audited admin routes that delegate to the Phase 20 SanctionService, with a per-user lock, silent idempotent no-ops, a 409 for suspending a banned user, and suspension and ban notices sent after commit.**

## Performance

- **Duration:** 47 min (about 20 of them the final wave run)
- **Started:** 2026-12-13T16:15Z
- **Completed:** 2026-12-13T17:03Z
- **Tasks:** 3
- **Files modified:** 10 (1 created)

## Accomplishments
- Tracer: suspend end to end, with exact injected-clock arithmetic for `endsAt`, access lockout, refresh token revocation, one same-transaction `USER_SUSPENDED` audit row and the email notice carrying label, reason, end instant, reference id and appeal address.
- Ban and lift wrappers add only the lock, the conflict and no-op rules, the audit row and the notice; matches, denylist and token revocation stay inside `SanctionService` (grep proves the wrapper references none of them).
- Race safety: the row lock is taken before the open-BAN lookup; the two-thread test proves exactly one `applied=true`, one BAN row, one audit row and one notice.
- No-op and rejection silence: repeat ban, empty lift, 400, 404, 409 and 401 write no sanction, no audit row and send no email (negative checks use `await().during(...)`).
- Drift guards and docs: three `AdminAuditIntegrationTest.table()` entries (the lift entry seeds an open suspension so it is not a no-op), `ADMIN_ROUTES` and schema names, three openapi operations and six schemas, three audit actions in `CONFIGURATION.md` and the openapi enum, `USER_ALREADY_BANNED` added to the `AdminConflict` description, and both stale "no route applies or lifts" sentences replaced.

## Task Commits

1. **Task 1: Tracer - suspend end to end with audit and notice** - `9ea8119` (feat)
2. **Task 2: Expansion - ban and lift routes, conflict and no-op rules, rejection tests** - `f1b96e7` (feat)
3. **Task 3: Expansion - audit coverage entries, route and schema docs, stale sentence fixes** - `807a799` (docs)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt` - `suspend`, `ban`, `lift`; `SuspendResult`, `BanResult`, `LiftResult`
- `src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt` - three POST routes
- `src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt` - six DTOs, `@Min(1)` `@Max(365)` on `durationDays`
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt` - `USER_SUSPENDED`, `USER_BANNED`, `SANCTIONS_LIFTED`
- `src/test/kotlin/com/catspell/api/moderation/admin/AdminSanctionActionsIntegrationTest.kt` - 16 tests
- `src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt`, `AdminDocsConsistencyTest.kt` - coverage and drift entries
- `docs/CONFIGURATION.md`, `docs/API.md`, `docs/openapi.yaml` - documentation

## Decisions Made
- The `USER_ALREADY_BANNED` code is written as a literal at the single throw site (and not repeated in a constant or in KDoc) so the plan's `grep -c` acceptance count of 1 holds.
- A lift writes its audit row only when `SanctionService.lift` reports a non-zero count, so the log lists real state changes only.
- `durationDays` out of the 32-bit range or non-numeric fails JSON deserialization into a 400 before the controller runs, which the test covers with `99999999999` and `"abc"`.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking] Task 2 verify named test classes that do not exist**
- **Found during:** Task 2
- **Issue:** The plan's `<verify>` runs `--tests "*BanIntegrationTest" --tests "*SanctionServiceTest"`. Neither class exists (Gradle would answer "No tests found"); the Phase 20 equivalents are `SanctionServiceIntegrationTest`, `SanctionConcurrentBanIntegrationTest` and `SanctionServiceBanLockTest`.
- **Fix:** Ran the existing Phase 20 ban and service tests under those real names alongside the new class. All pass (14, 5 and 4 tests).
- **Files modified:** none
- **Commit:** n/a (verification command only)

**2. [Rule 1 - Bug] Test query ordered by a non-existent column**
- **Found during:** Task 1
- **Issue:** The helper ordered `user_sanctions` by `created_at`; the table has `starts_at` and no `created_at`.
- **Fix:** Order by `starts_at, id`.
- **Files modified:** `AdminSanctionActionsIntegrationTest.kt`
- **Commit:** `9ea8119`

**Total deviations:** 2 auto-fixed (1 blocking verification naming, 1 test bug). **Impact:** none on production behavior.

## Issues Encountered
- The first wave run was killed by my own 598 s `timeout` wrapper (exit 124). The full wave (`com.catspell.api.moderation.*` plus `com.catspell.api.admin.*`) takes about 20 minutes; it was rerun without a wrapper and finished BUILD SUCCESSFUL: 539 result suites counted from the XML reports with 0 skipped, 0 failures, 0 errors.
- `git diff --exit-code -- build.gradle.kts` is clean (no dependency added).

## Known Stubs

None.

## Threat Flags

None. The three routes sit behind the existing admin chain (T-21-13), the lock-before-lookup plus the concurrency test covers T-21-14, same-transaction audit covers T-21-15, DTO bounds plus Clock cover T-21-16, and principal-only admin ids with a hostile-body test cover T-21-17.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 04 (photo removal) can reuse the same wrapper recipe and `ModerationNoticeEvent` with `NoticeKind.PHOTO_REMOVED`.
- `AdminModerationActions` now has `SanctionService`, `UserSanctionRepository` and `Clock` injected; later plans only add methods.

## Self-Check: PASSED

All created and modified files exist; commits 9ea8119, f1b96e7 and 807a799 are on the branch (`git rev-list --count` from the recorded base is 3); all task acceptance criteria and the plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
