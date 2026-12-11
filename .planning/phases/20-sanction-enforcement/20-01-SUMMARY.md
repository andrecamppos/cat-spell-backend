---
phase: 20-sanction-enforcement
plan: 01
subsystem: database
tags: [postgres, flyway, jpa, kotlin, sanctions, denylist, sha-256, testing]

requires:
  - phase: 19-admin-identity-audit
    provides: admins table (FK target of user_sanctions), V26 migration, AdminAuditMigrationTest pattern, Clock bean
provides:
  - V27 migration with user_sanctions and banned_emails tables, CHECK constraints and partial active index
  - UserSanction entity, SanctionType and SanctionReasonCode enums, UserSanctionRepository.findOpenByUserIds(ids, now)
  - BannedEmail entity, BannedEmailRepository (insertIfAbsent, deleteBySourceSanctionId), BannedEmailService
  - SanctionTestSupport shared HTTP fixtures and a baseline visibility control test
affects: [20-02, 20-03, 20-04, 20-05, 20-06, 20-07, 20-08, 21-admin-actions, 22-reports-triage]

actuals:
  tokens: 25000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Private-database Flyway test with ddl-auto=validate for every migration that adds constraints the create-drop test schema lacks"
    - "Plain-UUID entity columns with no relationship mapping for admin, user and report references"
    - "Native INSERT ... ON CONFLICT DO NOTHING for race-safe idempotent denylist writes"
    - "Caller-supplied :now (from the injected Clock) in active-sanction queries instead of database now()"

key-files:
  created:
    - src/main/resources/db/migration/V27__create_user_sanctions.sql
    - src/main/kotlin/com/catspell/api/moderation/model/SanctionType.kt
    - src/main/kotlin/com/catspell/api/moderation/model/SanctionReasonCode.kt
    - src/main/kotlin/com/catspell/api/moderation/model/UserSanction.kt
    - src/main/kotlin/com/catspell/api/moderation/model/UserSanctionRepository.kt
    - src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt
    - src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt
    - src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailServiceTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionTestSupport.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionFixturesBaselineIntegrationTest.kt
  modified: []

key-decisions:
  - "Only the SHA-256 hex of the normalized email is stored in banned_emails (A6); normalization reuses WaitlistEmailNormalizer unchanged"
  - "user_sanctions.user_id has no ON DELETE clause (A2): deleting a sanctioned user fails loudly"
  - "reason_code is VARCHAR(32) with a Kotlin enum and no CHECK (A10) so later phases add codes without a migration"
  - "Active-sanction boundary is strict: a suspension with ends_at equal to the evaluation instant is expired"

patterns-established:
  - "SanctionTestSupport: per-test non-bean helper class driving real endpoints; later plans construct it with MockMvc, ObjectMapper, S3Client, JdbcTemplate"

requirements-completed: [SANC-05, SANC-06]

coverage:
  - id: D1
    description: "V27 creates user_sanctions and banned_emails; CHECK constraints, partial active index and entity validation hold on a Flyway-built database"
    requirement: "SANC-05"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt"
        status: pass
    human_judgment: false
  - id: D2
    description: "findOpenByUserIds returns open suspensions and bans, excludes lifted, expired and exact-boundary rows"
    requirement: "SANC-05"
    verification:
      - kind: integration
        ref: "UserSanctionMigrationTest#findOpenByUserIds returns open rows and excludes lifted, expired and boundary rows"
        status: pass
    human_judgment: false
  - id: D3
    description: "BannedEmailService hashes normalized emails, inserts idempotently and race-safely, and rows survive user deletion"
    requirement: "SANC-06"
    verification:
      - kind: unit
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailServiceTest.kt"
        status: pass
      - kind: integration
        ref: "UserSanctionMigrationTest#two concurrent deny calls for one address both succeed and leave exactly one row"
        status: pass
    human_judgment: false
  - id: D4
    description: "Shared HTTP fixtures and a baseline control proving feed, match list and conversation list show everyone before any sanction"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/SanctionFixturesBaselineIntegrationTest.kt"
        status: pass
    human_judgment: false

duration: 13 min
completed: 2026-12-11
status: complete
commits: 3
plan_head_before: 97b209d88388023b221bc8661aa9a5f7cc11a347
plan_head_after: 5adbbd204238e33900f81389ed9e08b4f9c0fb9c
---

# Phase 20 Plan 01: Sanction Storage Foundation Summary

**V27 user_sanctions plus hash-only banned_emails denylist, with entity, strict-boundary active-sanction loader, BannedEmailService and shared HTTP test fixtures**

## Performance

- **Duration:** 13 min (2026-12-11T16:08:48Z to 16:21:23Z)
- **Tasks:** 3 of 3
- **Files:** 12 created, 0 modified

## Accomplishments

- V27 migration: `user_sanctions` (CHECK `chk_user_sanctions_type` and `chk_user_sanctions_ends`, partial index `idx_user_sanctions_active`, no cascade on `user_id`) and `banned_emails` (SHA-256 hex primary key, no foreign keys, no triggers).
- `UserSanction` entity with plain UUID references and `UserSanctionRepository.findOpenByUserIds(ids, now)` with a strict `endsAt > :now` boundary.
- `BannedEmailService` (normalize, hash, deny, isDenied, releaseForSanction) backed by `insertIfAbsent` using `ON CONFLICT (email_hash) DO NOTHING`; two concurrent denies leave one row.
- `SanctionTestSupport` fixtures and `SanctionFixturesBaselineIntegrationTest` proving the known-visible baseline (CAT and HUMAN feed cards, match list, conversation list).

## Task Commits

1. Task 1 (tracer): storage tracer, migration and loader - `958b162`
2. Task 2: denylist entity, repository and service - `b47134d`
3. Task 3: shared fixtures and baseline control - `5adbbd2`

## Verification

- `./gradlew test --tests "com.catspell.api.moderation.*"` green: UserSanctionMigrationTest 10, BannedEmailServiceTest 7, SanctionFixturesBaselineIntegrationTest 2, plus the 45 existing moderation tests.
- All task acceptance criteria re-run and passing (V27 is the highest migration, no triggers, no ManyToOne, no `log.` in the service, `BlockEnforcementIntegrationTest` untouched).
- Tracer feedback gate: the tracer `<verify>` is automated-only, passed on the first full run after one test fix; expansion proceeded.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Type CHECK assertion in the migration test was order-dependent**
- **Found during:** Task 1
- **Issue:** The plan asks for a type outside SUSPENSION and BAN to be rejected. With an end date set, PostgreSQL reports `chk_user_sanctions_ends` first (constraints are evaluated in name order), so asserting the type constraint name failed. Both CHECKs do reject the row.
- **Fix:** The test asserts the rejection came from a `chk_user_sanctions_` constraint and separately asserts that both constraints exist in `pg_constraint`.
- **Files modified:** `src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt`
- **Commit:** 958b162

### Process notes

- Task 2 is marked `tdd="true"` but the plan is `type: execute` (no TDD gate enforcement). A real RED run was not possible because the unit test cannot compile before `BannedEmailService` exists (a compile error is INVALID_RED), so the test and implementation went into one `feat` commit instead of a `test` then `feat` pair.
- Added `feedCardTypes(token)` to `SanctionTestSupport` (feedUserIds delegates to it) so the baseline can assert the HUMAN card type; not in the plan's API list but additive.

**Total deviations:** 1 auto-fixed (1 test bug). **Impact:** none on the delivered behavior.

## Known Stubs

None.

## Threat Flags

None. The new tables and denylist match the plan's threat register (T-20-01 to T-20-05); no new endpoints or trust boundaries were added.

## Issues Encountered

None.

## Next Phase Readiness

Ready for 20-02: the entity, loader query, denylist service and `SanctionTestSupport` are available. V27 must not be edited by later plans (a fix becomes V28).

## Self-Check: PASSED

- All 12 files in key-files.created exist on disk.
- Commits `958b162`, `b47134d`, `5adbbd2` are ancestors of HEAD.
