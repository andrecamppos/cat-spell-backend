---
phase: 19-admin-identity-audit
plan: 01
subsystem: database
tags: [postgres, flyway, jpa, hibernate, audit, totp, kotlin, spring-data]

requires:
  - phase: 18-address-tech-debt
    provides: "Flyway migration chain through V25 and the Testcontainers integration test base"
provides:
  - "Flyway V26: admins, admin_sessions, admin_refresh_tokens, admin_audit_log with immutability triggers and indexes"
  - "AdminAuditService.record: Propagation.MANDATORY, Clock-stamped, truncating audit writer"
  - "Append-only AdminAuditLog entity; repository exposes save/findById/count only"
  - "Admin and AdminSession entities and the full atomic query contract (TOTP step claim, env recovery, first-admin insert, row locks, live-session lookup, revoke)"
  - "Clock bean (AdminClockConfig) and AdminRequestMeta"
affects: [19-02, 19-03, 19-06, 19-09, 19-14, 19-15, phase-20-sanction-enforcement, phase-21-admin-actions]

actuals:
  tokens: 14158
  tasks: 3
  commits: 3
plan_head_before: 5456df4dc7f64a1a447134bb0ad6b042dbbe8285
plan_head_after: 9b4bfe5fcaa31f60305ed2d0519cb78eb4d9cbf2

tech-stack:
  added: []
  patterns:
    - "Append-only audit table enforced by BEFORE UPDATE/DELETE row trigger and BEFORE TRUNCATE statement trigger"
    - "Audit writer joins the caller transaction (Propagation.MANDATORY), rolls back with it"
    - "Flyway-built private-database migration test per schema (does not extend BaseIntegrationTest)"
    - "Atomic claim via single conditional @Modifying UPDATE returning the row count"

key-files:
  created:
    - src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLog.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLogRepository.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMeta.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt
    - src/main/kotlin/com/catspell/api/admin/config/AdminClockConfig.kt
    - src/main/kotlin/com/catspell/api/admin/account/Admin.kt
    - src/main/kotlin/com/catspell/api/admin/account/AdminRepository.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminSession.kt
    - src/main/kotlin/com/catspell/api/admin/session/AdminSessionRepository.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditServiceIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminRepositoriesIntegrationTest.kt
  modified: []

key-decisions:
  - "GENERATED ALWAYS AS IDENTITY on admin_audit_log.id works with Hibernate identity inserts on PostgreSQL 16 (flagged assumption A7 confirmed, no fallback to BY DEFAULT needed)"
  - "Flyway accepts the dollar-quoted plpgsql trigger function body unchanged (flagged assumption A1 confirmed)"
  - "AdminAuditLogRepository extends the bare Repository marker, so no application path can update or delete audit rows"
  - "Row-locking and @Modifying repository methods require a caller-provided read-write transaction (documented in the AdminRepository KDoc); tests wrap them in TransactionTemplate"

patterns-established:
  - "Audit text is bounded by the writer (reason 1000, details 4000) rather than failing the audited mutation"
  - "Entities take Clock-supplied timestamps with no defaults, so tests can pin time"

requirements-completed: [ADM-01, ADM-12]

coverage:
  - id: D1
    description: "V26 applies to an empty PostgreSQL database through Flyway and Hibernate validate accepts the mapped admin entities"
    requirement: ADM-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt#column shape matches the audit and identity decisions"
        status: pass
    human_judgment: false
  - id: D2
    description: "admins is separate from users, with lowercase-unique email and a single ADMIN role enforced by CHECK constraints"
    requirement: ADM-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt#admins reject uppercase email, duplicate email and a role other than ADMIN"
        status: pass
    human_judgment: false
  - id: D3
    description: "admin_audit_log rejects UPDATE, DELETE and TRUNCATE and both triggers report tgenabled = O"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt#audit rows reject UPDATE, DELETE and TRUNCATE"
        status: pass
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt#both immutability triggers exist and are enabled"
        status: pass
    human_judgment: false
  - id: D4
    description: "AdminAuditService.record joins the caller transaction, throws outside one, rolls back with it, orders identical-instant rows by id, truncates long values and accepts null reason/details"
    requirement: ADM-12
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminAuditServiceIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Atomic claims and locks: claimTotpStep, applyEnvTotpRecovery, insertFirstAdminIfNone, lockActiveAdminIds, live-session lookup and revoke queries have proven single-winner semantics"
    requirement: ADM-01
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminRepositoriesIntegrationTest.kt"
        status: pass
    human_judgment: false

duration: 12min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 01: Admin Identity and Audit Persistence Summary

**Flyway V26 admin identity schema with trigger-enforced append-only audit log, a Propagation.MANDATORY Clock-stamped audit writer, and Admin/AdminSession repositories carrying atomic TOTP-step, env-recovery, first-admin and row-lock queries**

## Performance

- **Duration:** 12 min
- **Started:** 2026-12-10T15:37:34Z
- **Completed:** 2026-12-10T15:49:22Z
- **Tasks:** 3
- **Files modified:** 14 (all created)

## Accomplishments

- V26 creates `admins`, `admin_sessions`, `admin_refresh_tokens` and `admin_audit_log`. The audit table rejects UPDATE, DELETE and TRUNCATE through two triggers, and the migration test asserts both are enabled (`tgenabled = 'O'`) so a migration that disables one is caught.
- `AdminAuditService.record` writes inside the caller's transaction only. It throws `IllegalTransactionStateException` outside one, the row disappears when the caller rolls back, rows are stamped from the injected `Clock`, and over-long text is truncated instead of failing the audited mutation.
- The full admin query contract exists in one place so later plans never edit these files: `claimTotpStep`, `applyEnvTotpRecovery`, `insertFirstAdminIfNone`, `lockActiveAdminIds` (proven to hold row locks from a second connection), `findByEmailForUpdate`/`findByIdForUpdate`, `findLiveAdminEmail`, `revokeAllForAdmin`, `revokeSession`.
- The audit repository extends the bare `Repository` marker with only `save`, `findById` and `count`, so no application code path can update or delete audit rows.

## Task Commits

1. **Task 1: V26 schema plus append-only audit entity (tracer)** - `67f1b44` (feat)
2. **Task 2: Same-transaction audit writer with Clock-stamped rows** - `df44173` (feat)
3. **Task 3: Admin and session entities with the full atomic query contract** - `9b4bfe5` (feat)

**Plan metadata:** committed separately (docs: complete plan)

Tracer gate (Task 1): interactive run, `end-of-phase` mode, automated-only `<verify>`. `AdminAuditMigrationTest` passed (5 tests) on the tracer commit and was re-run green after Task 2 and again after Task 3 with Admin/AdminSession mapped; expansion proceeded.

## Files Created/Modified

- `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql` - four tables, immutability function and triggers, named constraints and indexes
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt` - `AdminAuditOutcome` plus the 18-value `AdminAuditAction` contract
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLog.kt` - `@Immutable` entity, every column `updatable = false`
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditLogRepository.kt` - save/read-only repository
- `src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMeta.kt` - request metadata with `SYSTEM` and truncating `of`
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt` - MANDATORY-propagation audit writer
- `src/main/kotlin/com/catspell/api/admin/config/AdminClockConfig.kt` - `Clock` bean
- `src/main/kotlin/com/catspell/api/admin/account/Admin.kt`, `AdminRepository.kt` - identity entity and 10-method query contract
- `src/main/kotlin/com/catspell/api/admin/session/AdminSession.kt`, `AdminSessionRepository.kt` - session entity, live lookup and revoke queries
- `src/test/kotlin/com/catspell/api/admin/AdminAuditMigrationTest.kt` - Flyway-built private-database test (5 tests)
- `src/test/kotlin/com/catspell/api/admin/AdminAuditServiceIntegrationTest.kt` - writer behaviour (7 tests)
- `src/test/kotlin/com/catspell/api/admin/AdminRepositoriesIntegrationTest.kt` - query contract semantics (8 tests)

## Decisions Made

- Kept `GENERATED ALWAYS AS IDENTITY` for the audit id; the plan's flagged fallback to `BY DEFAULT` was not needed.
- Left locking and `@Modifying` repository methods without their own `@Transactional`; callers (later transactional services) supply the read-write transaction, noted in the `AdminRepository` KDoc. Tests wrap calls in `TransactionTemplate`.
- `Admin` and `AdminSession` timestamps have no entity defaults, so services must pass Clock values (as the plan directed).

## Deviations from Plan

None - plan executed exactly as written.

## Issues Encountered

None. Both flagged assumptions (identity column insert, dollar-quoted trigger body under Flyway) held on the first run.

## User Setup Required

None - no external service configuration required.

## Known Stubs

None.

## Threat Flags

None. The plan's threat register (T-19-01, T-19-02, T-19-05 mitigated; T-19-03 accepted) matches what was built; the new tables and triggers are exactly the surface the plan describes.

## Verification Results

- `./gradlew test --tests "*AdminAuditMigrationTest" --tests "*AdminAuditServiceIntegrationTest" --tests "*AdminRepositoriesIntegrationTest"`: green (5 + 7 + 8 tests, 0 failures).
- `./gradlew test --tests "*InviteMigrationTest" --tests "*WaitlistMigrationTest"`: green, so V26 applies cleanly after V25.
- Acceptance greps: only `V26` is new (no V27+); 4 `CREATE TABLE`; 3 `admin_audit_log_immutable` references; audit repository has 3 `fun`; `AdminRepository` has 10 `fun` and a `FOR UPDATE`; `AdminAuditAction` has 18 values; `Propagation.MANDATORY` and `clock.instant()` present in the service.

## Next Phase Readiness

- Plans 19-02 onward can code against the audit writer, `AdminRequestMeta`, the `Clock` bean and the admin/session repository contract without editing these files.
- Plan 19-09 must declare `AdminRefreshToken` and `AdminRefreshTokenRepository` against the V26 `admin_refresh_tokens` table and re-run `AdminAuditMigrationTest` to validate them.
- Residual (accepted, D-10): the table owner can still disable the triggers; the migration test detects a disabled trigger but cannot prevent it.

## Self-Check: PASSED

All 14 created files exist on disk and commits `67f1b44`, `df44173`, `9b4bfe5` are ancestors of HEAD.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
