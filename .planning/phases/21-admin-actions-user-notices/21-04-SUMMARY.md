---
phase: 21-admin-actions-user-notices
plan: 04
subsystem: moderation
tags: [spring-boot, kotlin, admin-audit, photo-removal, soft-delete, notices]

requires:
  - phase: 21-admin-actions-user-notices
    provides: V29 photo removal columns (plan 01), ModerationNoticeEvent pipeline and ModerationNoticeTestConfig (plan 02), AdminModerationActions wrapper recipe (plan 03)
provides:
  - "POST /api/admin/photos/{type}/{photoId}/remove for type user and cat: ACTIVE to REMOVED soft delete with removed_at from the injected Clock, removed_by_admin_id, reason code, reason and quarantine_state PENDING"
  - "PhotoRemovalService (row-locked transition, no storage dependency, no renumbering) and PhotoKind (USER, CAT with case-sensitive fromPathSegment)"
  - "PHOTO_REMOVED admin audit action with target types USER_PHOTO and CAT_PHOTO; owner notice after commit"
  - "UserPhoto and CatPhoto removal and quarantine columns, PhotoStatus and QuarantineState constants, findByIdForUpdate on both repositories"
  - "ModerationTestSupport (jdbc photo seeding in any status, row readers, per-bucket object existence) for plans 05 and 06"
affects: [21-05, 21-06, 22-reports-queue]

actuals:
  tokens: 14100
  tasks: 3
  commits: 3
plan_head_before: 10381bb6a51cafb77c9fec0f8320842d2180764a
plan_head_after: 2b30bdc83ce6bbb54d474c4570c0368cfa679d80

tech-stack:
  added: []
  patterns:
    - "Row lock inside the domain service (findByIdForUpdate), audit and notice only from the AdminModerationActions wrapper, so no-ops and rejections leave no trace"
    - "One shared transition function for both photo types; the per-entity branch only assigns fields"
    - "Photo status and quarantine values as named constants next to the entity, never scattered literals"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/moderation/model/PhotoKind.kt
    - src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationTestSupport.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt
    - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
    - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - docs/CONFIGURATION.md
    - docs/openapi.yaml

key-decisions:
  - "Removal rules live in one private transition(): REMOVED is a no-op (applied=false), any other non-ACTIVE status is 409 PHOTO_NOT_ACTIVE, ACTIVE runs the field assignments; user and cat branches only differ in the entity they load and the owner they resolve"
  - "The wrapper trims the reason once and returns before audit and publish when the service reports applied=false"
  - "PhotoStatus and QuarantineState constants are defined next to UserPhoto and imported by CatPhoto and the service"
  - "The existing openapi parameter photoId is reused; only photoType is new"

patterns-established:
  - "Plans 05 and 06 reuse ModerationTestSupport: seed rows in any status without storage, or create real objects through the public upload flow and read them with latestUserPhoto or latestCatPhoto"

requirements-completed: [ADM-04, ADM-06]

coverage:
  - id: D1
    description: "Admin removes an ACTIVE user photo: row REMOVED with clock instant, admin id, reason code, reason and quarantine PENDING; keys and display_order unchanged; one PHOTO_REMOVED audit row; owner emailed once with label, reason, photo id and appeal address and keeps API access"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt#tracer - removing a user photo soft-removes it, audits once and emails the owner"
        status: pass
    human_judgment: false
  - id: D2
    description: "Cat photo removal with the same columns, audit target CAT_PHOTO naming the owner user, and the notice sent to the cat's owner only"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt#a cat photo is removed the same way and its owner is notified"
        status: pass
    human_judgment: false
  - id: D3
    description: "PENDING user and cat photos are 409 PHOTO_NOT_ACTIVE; a repeat removal is a 200 applied=false with the row byte-identical, one audit row and one notice; 404 for unknown and cross-type ids; 400 for bad type, bad UUID, bad reason and reasonCode; 401 without a token and with an app-user token"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Banned owner still receives the notice and no sanction changes; middle-photo removal leaves positions 0 and 2; two concurrent removals give one applied, one audit row, one notice; body adminId ignored"
    requirement: ADM-06
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Audit coverage equality guard covers the removal route; route, schema, parameter and audit action docs match the code"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "./gradlew test --tests *AdminAuditIntegrationTest --tests *AdminDocsConsistencyTest --tests *SanctionDocsConsistencyTest"
        status: pass
    human_judgment: false

duration: 36min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 04: Photo Removal Summary

**Operators can soft-remove a user or cat photo through one audited route: the row keeps who, when and why and is queued for quarantine, display positions are never renumbered, no storage object is touched, and the owner is told after commit even when sanctioned.**

## Performance

- **Duration:** 36 min (about 15 of them the final wave run)
- **Started:** 2026-12-13T16:58Z
- **Completed:** 2026-12-13T17:35Z
- **Tasks:** 3
- **Files modified:** 16 (4 created)

## Accomplishments
- Tracer: user photo removal end to end (entity columns, row-locked transition, same-transaction audit row, after-commit email) proven by a test that checks the row, the audit row, API access of the owner and the email body.
- Cat photos run through the same single transition function; the notice and the audit `details` name the cat's owner, never the cat.
- Silence rules: a repeat removal, a PENDING photo, 404, 400 and 401 write no audit row and send no notice; the no-op leaves the row byte-identical so `removed_at` is never overwritten.
- Race safety: `PESSIMISTIC_WRITE` on both repositories; the two-thread test proves one `applied=true`, one audit row and one notice.
- Drift guards and docs: `AdminAuditIntegrationTest.table()` entry, `ADMIN_ROUTES`, schema names, the `removePhoto` openapi operation, `photoType` parameter, two schemas, the audit enum value, `PHOTO_NOT_ACTIVE` on the conflict response, the `PHOTO_REMOVED` row and a "Photo removal" section in `CONFIGURATION.md`.

## Task Commits

1. **Task 1: Tracer - remove a user photo end to end** - `6c45470` (feat)
2. **Task 2: Expansion - cat photos, conflict and no-op rules, rejection and concurrency tests** - `501535e` (feat)
3. **Task 3: Expansion - audit coverage entry and documentation** - `2b30bdc` (docs)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt` - locked ACTIVE to REMOVED transition, `PhotoRemovalOutcome`
- `src/main/kotlin/com/catspell/api/moderation/model/PhotoKind.kt` - `USER`, `CAT`, case-sensitive `fromPathSegment`
- `src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt`, `cat/model/CatPhoto.kt` - five nullable removal columns; `PhotoStatus` and `QuarantineState` constants
- `src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt`, `cat/model/CatPhotoRepository.kt` - `findByIdForUpdate`
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt`, `AdminModerationController.kt`, `AdminModerationDtos.kt`, `AdminAuditAction.kt` - wrapper, route, DTOs, `PHOTO_REMOVED`
- Tests: `AdminPhotoRemovalIntegrationTest` (10), `ModerationTestSupport`, audit coverage and docs drift entries
- `docs/CONFIGURATION.md`, `docs/openapi.yaml`

## Decisions Made
- Both branches of `PhotoRemovalService.remove` assign the same five fields, but the rules (no-op, conflict, success) exist once in `transition()`, so the public method carries no duplicated rule.
- `seedCatPhoto` and `latestCatPhoto` were added to `ModerationTestSupport` in Task 1 (the plan lists them in Task 2) because the fixture class was written whole; Task 2 simply used them.
- The existing `photoId` openapi path parameter is reused rather than redefined; `photoType` (name `type`, enum `user`, `cat`) is the only new parameter.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking] Verification named test classes that do not exist**
- **Found during:** Task 1 and Task 2
- **Issue:** The plan's `<verify>` and acceptance criteria run `--tests "*PhotoServiceTest"` and `"*CatPhotoServiceTest"`. Neither class exists (Gradle would answer "No tests found"); the real photo tests are `PhotoIntegrationTest` (profile) and `CatPhotoIntegrationTest` (cat).
- **Fix:** Ran those two under their real names alongside the new test class; all pass. The wave run also covers every `profile.*` and `cat.*` test.
- **Files modified:** none
- **Commit:** n/a (verification command only)

**2. [Rule 1 - Bug] Test reused an expired admin token after advancing the clock**
- **Found during:** Task 2
- **Issue:** The repeat-removal test advanced the `MutableClock` by one hour and then called the route with the first admin's 15-minute access token, which answered 401.
- **Fix:** Mint a second authenticated admin after the advance and use its token for the repeat call.
- **Files modified:** `AdminPhotoRemovalIntegrationTest.kt`
- **Commit:** `501535e`

**Total deviations:** 2 auto-fixed (1 blocking verification naming, 1 test bug). **Impact:** none on production behavior.

## Issues Encountered
- Wave run `com.catspell.api.moderation.*` + `admin.*` + `profile.*` + `cat.*` finished BUILD SUCCESSFUL in 15 minutes: 614 tests, 0 skipped, 0 failures, 0 errors (counted from the XML reports).
- `git diff --exit-code -- build.gradle.kts` is clean (no dependency added).

## Known Stubs

None.

## Threat Flags

None. T-21-18 (401 without token and with an app-user JWT) and T-21-21 (cross-type id 404, unknown or wrong-case type 400, both directions) are covered by the matrix test; T-21-19 by the row lock and the two-thread test; T-21-20 by the same-transaction audit write, the coverage table entry and the silent no-op, 409, 404 and 400 paths.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 05 (quarantine sweeper) finds work through `quarantine_state = 'PENDING'` on both tables (partial indexes exist from V29) and can use `ModerationTestSupport.objectExists` per bucket.
- Plan 06 (read paths) must hide `status = 'REMOVED'` photos everywhere; `PhotoStatus.REMOVED` is the shared constant and `ModerationTestSupport.seedUserPhoto` and `seedCatPhoto` create rows in any status.
- Removed rows keep their `display_order`, so read paths must order by it and tolerate gaps.

## Self-Check: PASSED

All created and modified files exist; commits 6c45470, 501535e and 2b30bdc are on the branch (`git rev-list --count` from the recorded base is 3); all task acceptance criteria and the plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
