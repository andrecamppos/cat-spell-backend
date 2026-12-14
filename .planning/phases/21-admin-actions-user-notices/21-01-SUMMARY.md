---
phase: 21-admin-actions-user-notices
plan: 01
subsystem: moderation
tags: [spring-boot, kotlin, postgres, flyway, admin-audit, warnings]

requires:
  - phase: 19-admin-identity-and-audit
    provides: admin JWT chain, AdminAuditService (MANDATORY propagation), audit coverage table
  - phase: 20-sanction-enforcement
    provides: SanctionReasonCode, user_sanctions conventions (V27), SanctionActions test helper
provides:
  - "POST /api/admin/users/{id}/warn with mandatory reason, append-only user_warnings, same-transaction USER_WARNED audit row"
  - "V29 migration: user_warnings plus removal columns and partial PENDING indexes on user_photos and cat_photos"
  - "AdminModerationActions orchestrator and AdminModerationController shape reused by plans 02 to 05"
affects: [21-02, 21-03, 21-04, 21-05, 22-reports-queue]

actuals:
  tokens: 10700
  tasks: 3
  commits: 3
plan_head_before: ad8612c3d5a32e11700b6f743647c57db862e69a
plan_head_after: dac44df4c5a097377fd5ae382b0a88054531391e

tech-stack:
  added: []
  patterns:
    - "Append-only marker Repository (no CRUD) for history tables"
    - "Domain-package admin controller delegating to admin/action audited orchestrator"

key-files:
  created:
    - src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql
    - src/main/kotlin/com/catspell/api/moderation/model/UserWarning.kt
    - src/main/kotlin/com/catspell/api/moderation/model/UserWarningRepository.kt
    - src/main/kotlin/com/catspell/api/moderation/service/WarningService.kt
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
    - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminWarnIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationV29MigrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - docs/CONFIGURATION.md
    - docs/openapi.yaml

key-decisions:
  - "V29 carries the whole phase schema (warnings plus photo removal columns and partial indexes) so Phase 21 needs one migration"
  - "Warnings are append-only: bare Repository marker, no ON DELETE on user_id/admin_id, report_id ON DELETE SET NULL"
  - "A warning writes no sanction, revokes no token and never escalates; allowed on suspended and banned users"
  - "Added a standalone SanctionReasonCode schema to openapi.yaml for reuse by later plans"

patterns-established:
  - "Audited admin action: existence check, domain call, then auditService.record in one @Transactional method; rejections throw before the audit write"
  - "Admin id only from the AdminPrincipal; body adminId is ignored (proved by test)"

requirements-completed: [SANC-07]

coverage:
  - id: D1
    description: "Admin warn route appends one user_warnings row and one USER_WARNED audit row in one transaction, access unchanged, no sanction row"
    requirement: SANC-07
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminWarnIntegrationTest.kt#a valid warn appends one warning and one audit row and leaves the user access untouched"
        status: pass
    human_judgment: false
  - id: D2
    description: "Rejection paths (validation, unknown user, auth), repeat and sanctioned-user warnings, principal-only admin id leave the expected rows"
    requirement: SANC-07
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminWarnIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "V29 applies on a pristine PostgreSQL under ddl-auto=validate with FK, SET NULL and partial index semantics"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationV29MigrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Audit coverage table entry and route, schema and audit action documentation drift guards"
    verification:
      - kind: integration
        ref: "./gradlew test --tests *AdminAuditIntegrationTest --tests *AdminDocsConsistencyTest --tests *SanctionDocsConsistencyTest"
        status: pass
    human_judgment: false

duration: 28min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 01: Warn Tracer Summary

**Admin warn route (POST /api/admin/users/{id}/warn) persisting append-only user_warnings in new migration V29 with a same-transaction USER_WARNED audit row and no access change.**

## Performance

- **Duration:** 28 min
- **Started:** 2026-12-13T15:15:02Z
- **Completed:** 2026-12-13T15:43:13Z
- **Tasks:** 3
- **Files modified:** 14

## Accomplishments
- Warn tracer end to end: admin chain, mandatory reason, same-transaction audit, append-only storage, proven against Testcontainers.
- V29 lays the full phase schema: `user_warnings`, five removal columns on `user_photos` and `cat_photos`, and both partial PENDING indexes for plans 04 and 05.
- Rejection paths (400 reason/reasonCode, 404 unknown user, 401 no token or app-user JWT) leave no warning and no audit row; repeats append, never dedupe or escalate.
- Drift guards updated (audit coverage table, ADMIN_ROUTES, schemas, audit action docs); openapi and CONFIGURATION.md document the route.

## Task Commits

1. **Task 1: Tracer - warn a user end to end** - `7c8d033` (feat)
2. **Task 2: V29 migration test and warn rejection paths** - `b20d6aa` (test)
3. **Task 3: Audit coverage entry and docs for the warn route** - `dac44df` (docs)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql` - warnings table, removal columns, partial indexes
- `src/main/kotlin/com/catspell/api/moderation/model/UserWarning.kt`, `UserWarningRepository.kt` - entity and append-only repository
- `src/main/kotlin/com/catspell/api/moderation/service/WarningService.kt` - Clock-stamped append
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt` - audited warn orchestrator
- `src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt`, `AdminModerationDtos.kt` - route and DTOs
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt` - `USER_WARNED`
- Tests: `AdminWarnIntegrationTest` (9), `ModerationV29MigrationTest` (8), entries in `AdminAuditIntegrationTest` and `AdminDocsConsistencyTest`
- `docs/CONFIGURATION.md`, `docs/openapi.yaml` - documentation

## Decisions Made
- Added a reusable `SanctionReasonCode` schema in openapi.yaml (none existed) and referenced it from `WarnUserRequest`.
- Migration test asserts the partial index predicate via `WHERE`, `quarantine_state` and `'PENDING'::` rather than the literal `quarantine_state = 'PENDING'::` because PostgreSQL renders it as `((quarantine_state)::text = 'PENDING'::text)`.

## Deviations from Plan

None - plan executed exactly as written (the index-definition assertion wording above is a test-only adaptation to PostgreSQL's rendering, with the same intent).

## Issues Encountered
None. Verification: targeted plan tests all green; wave run `com.catspell.api.moderation.*` + `com.catspell.api.admin.*` finished with 501 tests, 0 failures, 0 errors; `build.gradle.kts` unchanged.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 02 can add notices by publishing an event from `AdminModerationActions`; V29 already holds the photo columns for plans 04 and 05.
- Warn stores `report_id` as null; Phase 22 will set it.

## Self-Check: PASSED

All created files exist; commits 7c8d033, b20d6aa, dac44df are on the branch; all task acceptance criteria and plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
