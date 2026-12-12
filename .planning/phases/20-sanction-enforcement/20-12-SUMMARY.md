---
phase: 20-sanction-enforcement
plan: 12
subsystem: moderation
tags: [postgres, row-lock, concurrency, kotlin, spring-data-jpa, mockk, flyway]

requires:
  - phase: 20-sanction-enforcement
    provides: "uq_user_sanctions_open_ban partial unique index (V28, plan 11) used as the database backstop"
provides:
  - "UserRepository.lockById: SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE"
  - "SanctionService.ban serialized per user by the users-row lock; losing concurrent callers take the idempotent early return"
  - "Race test on the default schema and on the Flyway-built schema, plus a deterministic call-order unit test"
affects: [21-admin-moderation-endpoints]

actuals:
  tokens: 14000
  tasks: 2
  commits: 3

plan_head_before: 2fa30ae7fe5445c25e188210ee7bc5a3a4bb19b8
plan_head_after: f423b1e9b77e088a8ac196170de3e5727401e7c4
commits: 3

tech-stack:
  added: []
  patterns:
    - "Per-aggregate serialization with a FOR NO KEY UPDATE row lock taken first in the transactional service method"
    - "Unique partial index as a loud backstop for writers that bypass the service"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionConcurrentBanIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionServiceBanLockTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/auth/model/UserRepository.kt
    - src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt

key-decisions:
  - "Row lock plus the V28 index rather than catching DataIntegrityViolationException: inserts are deferred to flush and a failed statement aborts a PostgreSQL transaction, so the loser could not cleanly return the winner's row"
  - "FOR NO KEY UPDATE rather than FOR UPDATE so key-share locks taken by child-table inserts are not blocked by a ban in flight"
  - "suspend and lift left unlocked: lift racing ban is linearizable either way"

patterns-established:
  - "Every BAN writer must go through SanctionService.ban (documented in the KDoc); the index makes a bypass fail loudly"

requirements-completed: [SANC-05, SANC-06]

coverage:
  - id: D1
    description: "Concurrent ban() calls for one user (2 and 3 threads) return the same sanction id, leave one open BAN, one banned_emails row and one ended match"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionConcurrentBanIntegrationTest#two concurrent bans of one user leave exactly one open BAN and the same id for both callers"
        status: pass
      - kind: integration
        ref: "SanctionConcurrentBanIntegrationTest#three concurrent bans of one user leave exactly one open BAN and the same id for all callers"
        status: pass
    human_judgment: false
  - id: D2
    description: "The idempotent path takes the lock first and writes, revokes, denies and publishes nothing"
    requirement: SANC-06
    verification:
      - kind: unit
        ref: "SanctionServiceBanLockTest (4 cases: idempotent path, lock order, fresh path, unknown user)"
        status: pass
    human_judgment: false
  - id: D3
    description: "On the Flyway-built database the race never surfaces a constraint violation and the open-BAN index still rejects a raw second open BAN"
    requirement: SANC-05
    verification:
      - kind: integration
        ref: "UserSanctionMigrationTest#concurrent bans of one user never trip the open BAN index and leave one open BAN and one denylist row"
        status: pass
    human_judgment: false
  - id: D4
    description: "Ban after lift appends a new BAN row; unknown user throws ResourceNotFoundException and writes nothing"
    requirement: SANC-05
    verification:
      - kind: integration
        ref: "SanctionConcurrentBanIntegrationTest and UserSanctionMigrationTest (ban after lift, unknown user cases)"
        status: pass
    human_judgment: false

duration: 25min
completed: 2026-12-12
status: complete
---

# Phase 20 Plan 12: Serialize ban() per user Summary

**ban() now takes a FOR NO KEY UPDATE lock on the users row before the open-BAN lookup, so concurrent bans of one user yield one open BAN row, one denylist effect and one event, with every caller receiving the same sanction.**

## Performance

- **Duration:** about 25 min
- **Completed:** 2026-12-12
- **Tasks:** 2
- **Files modified:** 5 (2 production, 3 test)

## Accomplishments
- WR-02 closed: `UserRepository.lockById` plus a reordered `SanctionService.ban`; unknown user still throws `ResourceNotFoundException("User not found")` before any write.
- Race proven on the default test schema (2 threads x 15 rounds, 3 threads x 5 rounds) and on the Flyway schema (2 threads x 10 rounds) with no `DataIntegrityViolationException`; the V28 index still rejects a raw duplicate open BAN.
- Deterministic strict-mock test proves lock-before-lookup and a zero-side-effect idempotent path.

## TDD Gate Compliance

- **RED** (`b356492`): `SanctionConcurrentBanIntegrationTest` run against the unmodified read-then-insert `ban()`. Both race cases failed on the planned assertion, for the intended reason (a lost update, not a setup fault):
  - 2 threads: `round 0: every caller must get the same sanction id but got [7c1bf8fe-..., 84b5f3c9-...]`
  - 3 threads: `round 0: every caller must get the same sanction id but got [206a3488-..., 9fbaccb3-..., 206a3488-...]`
  - The other three cases (different users, unknown user, ban-lift-ban) passed, as expected. Semantic assessment: target tests executed and failed on the id-equality assertion; compilation succeeded; no fixture or load error.
- **GREEN** (`75525ef`): lock added; all 5 race cases plus `SanctionServiceIntegrationTest` and `SanctionMatchSemanticsIntegrationTest` pass.
- **REFACTOR:** none needed.

## Task Commits

1. **Task 1: Race tracer (failing first, then fix)** - `b356492` (test), `75525ef` (fix)
2. **Task 2: Idempotent-path unit proof and Flyway race** - `f423b1e` (test)

**Plan metadata:** committed separately (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/auth/model/UserRepository.kt` - `lockById` native FOR NO KEY UPDATE query
- `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt` - `ban()` locks first; KDoc states the serialization and bypass contract
- `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionConcurrentBanIntegrationTest.kt` - race, independence, unknown-user and ban-lift-ban cases
- `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionServiceBanLockTest.kt` - four strict-mock cases
- `src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt` - three Flyway-database cases (19 tests in class)

## Decisions Made
See key-decisions. SANC-05 probe row "unclassified" remains a flagged assumption; the three plan-02 semantic edges are re-run by the existing `SanctionServiceIntegrationTest` and `SanctionMatchSemanticsIntegrationTest`, which pass.

## Deviations from Plan

None - plan executed exactly as written.

## Issues Encountered
None. `build.gradle.kts` is unchanged (`git diff --name-only afabec2 -- build.gradle.kts` prints nothing).

## User Setup Required

None - no external service configuration required.

## Known Stubs

None.

## Threat Flags

None. T-20-60 and T-20-61 mitigated as planned (no hang or deadlock in the 3-thread and two-user cases); T-20-62 accepted (documented in the `ban()` KDoc).

## Next Phase Readiness
- Phase 21 admin endpoints must call `SanctionService.ban` for every BAN write; a bypass fails loudly on `uq_user_sanctions_open_ban`.

## Self-Check: PASSED

- Files present: both new tests, `UserRepository.kt`, `SanctionService.kt`, `UserSanctionMigrationTest.kt`.
- Commits `b356492`, `75525ef`, `f423b1e` are ancestors of HEAD.
- Acceptance greps: `FOR NO KEY UPDATE` in `UserRepository.kt` (1); `lockById` in `SanctionService.kt` at line 93, after `fun ban(` (82) and before `fun lift(` (127) and before `findOpenByUserIds` (94); `@SpringBootTest` count in `SanctionServiceBanLockTest` is 0; `lockById` count 6; `uq_user_sanctions_open_ban` count 6 in the migration test.
- Verify commands green: ban-lock, migration and concurrent-ban classes (4, 19 and 5 tests, 0 failures); service and match-semantics integration classes green after the fix.

---
*Phase: 20-sanction-enforcement*
*Completed: 2026-12-12*
