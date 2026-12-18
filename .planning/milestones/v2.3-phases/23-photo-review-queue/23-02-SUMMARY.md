---
phase: 23-photo-review-queue
plan: 02
subsystem: database
tags: [flyway, postgresql, jpa, hibernate, photo-review, moderation]

requires:
  - phase: 21-admin-moderation-actions
    provides: user_photos/cat_photos removal columns (V29) and ModerationTestSupport seed fixtures
provides:
  - "V31 migration: review_status, reviewed_at, reviewed_by_admin_id on user_photos and cat_photos, CHECKs, admin FKs, partial pending-review indexes"
  - "PhotoReviewStatus constants (PENDING_REVIEW, APPROVED) and review columns on UserPhoto and CatPhoto"
  - "confirmUpload on both photo services sets PENDING_REVIEW beside status ACTIVE"
  - "ModerationTestSupport seed helpers able to seed PENDING_REVIEW rows with controlled created_at"
affects: [23-03-queue-read-api, 23-04-approve, 23-05-queue-depth-gauge]

actuals:
  tokens: 16000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Constant column DEFAULT is the legacy backfill; entities repeat it with @ColumnDefault so the create-drop test schema accepts raw JDBC seeds"
    - "Flyway-real behaviour proven by plain-JUnit upgrade tests on private databases (V30 to V31)"

key-files:
  created:
    - src/main/resources/db/migration/V31__photo_review_queue.sql
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewV31MigrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewV31UpgradeTest.kt
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewEntryIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt
    - src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt
    - src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationTestSupport.kt

key-decisions:
  - "The column DEFAULT 'APPROVED' is the backfill: V31 contains no UPDATE, so every legacy row of every status is APPROVED and the queue starts empty"
  - "Entities declare @ColumnDefault(\"'APPROVED'\") so existing raw-JDBC photo seeds keep working under the create-drop test profile"
  - "No reader was touched: review state never affects what users see (D-14)"

patterns-established:
  - "Review columns live on each photo table (no review table); queue indexes are partial on review_status = 'PENDING_REVIEW' ordered by (created_at, id)"

requirements-completed: [PHOTO-02, ADM-02]

coverage:
  - id: D1
    description: "A real upload and confirm leaves a user photo ACTIVE and PENDING_REVIEW with null reviewer columns, still listed for its owner"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewEntryIntegrationTest#tracer - a confirmed user photo is ACTIVE and PENDING_REVIEW and still listed for its owner"
        status: pass
    human_judgment: false
  - id: D2
    description: "A confirmed cat photo is ACTIVE and PENDING_REVIEW; presigned-only user and cat uploads stay PENDING with APPROVED"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewEntryIntegrationTest (cat confirm and presigned-only tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Another user's feed and the owner's cat photo list still show photos that are PENDING_REVIEW"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewEntryIntegrationTest#review state does not change what other users and the owner see"
        status: pass
    human_judgment: false
  - id: D4
    description: "V30 to V31 upgrade leaves every legacy row of both tables APPROVED with no reviewer, counts and REMOVED statuses unchanged, queue empty"
    requirement: PHOTO-02
    verification:
      - kind: integration
        ref: "PhotoReviewV31UpgradeTest (legacy rows and empty queue tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "CHECK constraints, partial queue indexes, admin foreign keys and the column default exist on the real Flyway schema; entities validate against V31"
    requirement: PHOTO-02
    verification:
      - kind: integration
        ref: "PhotoReviewV31UpgradeTest (check, index, fk, default tests) and PhotoReviewV31MigrationTest (ddl-auto validate)"
        status: pass
    human_judgment: false

duration: 13min
completed: 2026-12-16
status: complete
plan_head_before: fe333f3f1854c07fd647c310b4eb4b032a16c64e
plan_head_after: 4aff77b7e63c746fc660fb2d6f0ded316a215739
commits: 3
---

# Phase 23 Plan 02: Photo Review State Foundation Summary

**Flyway V31 adds review_status/reviewed_at/reviewed_by_admin_id with CHECKs and partial queue indexes to both photo tables, backfilling all legacy rows to APPROVED through the column default, while both confirmUpload paths now mark new photos PENDING_REVIEW.**

## Performance

- **Duration:** ~13 min
- **Started:** 2026-12-16T11:48:33Z
- **Completed:** 2026-12-16T12:01Z
- **Tasks:** 3
- **Files modified:** 9 (4 created, 5 modified)

## Accomplishments
- V31 migration with no data-modifying statement: the constant `DEFAULT 'APPROVED'` backfills every legacy row (ACTIVE, PENDING, REMOVED); `chk_user_photos_review` / `chk_cat_photos_review` forbid reviewer fields on PENDING_REVIEW rows and unknown states; partial indexes `idx_*_review_pending (created_at, id)`.
- `PhotoReviewStatus` constants plus entity columns on `UserPhoto` and `CatPhoto` with `@ColumnDefault("'APPROVED'")`; entities validate against V31 under `ddl-auto=validate`.
- `PhotoService.confirmUpload` and `CatPhotoService.confirmUpload` set PENDING_REVIEW in the same step as ACTIVE; `requestUploadUrl` and every reader untouched (D-14), so presigned-only uploads remain PENDING/APPROVED.
- `ModerationTestSupport.seedUserPhoto/seedCatPhoto` gained trailing `reviewStatus`, `reviewedAt`, `reviewedByAdminId`, `createdAt` parameters (defaults reproduce prior behaviour) for the queue tests in plans 23-03 to 23-05.

## Task Commits

1. **Task 1: Confirmed user photo is ACTIVE and PENDING_REVIEW on the real Flyway schema (tracer)** - `7b13b8b` (feat)
2. **Task 2: Cat photos enter review state on confirm, unconfirmed uploads stay out** - `6d06b90` (feat)
3. **Task 3: V30 to V31 upgrade proof and seed fixture extension** - `4aff77b` (test)

**Plan metadata:** committed separately (docs: complete plan)

Tracer gate: Task 1 verify (migration, entry, photo integration tests) passed end-to-end before expansion. Tasks 1 and 2 were verified in one gradle run (4 classes, all green) because the Task 1 test files already carried the cat-side cases; the cat assertions therefore only pass from commit `6d06b90` onward.

## Files Created/Modified
- `src/main/resources/db/migration/V31__photo_review_queue.sql` - review columns, CHECKs, FKs, partial indexes
- `src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt` - `PhotoReviewStatus` and review columns
- `src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt` - review columns
- `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt`, `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt` - confirm sets PENDING_REVIEW
- `src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewV31MigrationTest.kt` (5 tests), `PhotoReviewV31UpgradeTest.kt` (6 tests), `PhotoReviewEntryIntegrationTest.kt` (4 tests)
- `src/test/kotlin/com/catspell/api/moderation/admin/ModerationTestSupport.kt` - review-aware seeds

## Decisions Made
- Followed the plan: DEFAULT-as-backfill, `@ColumnDefault` on both entities, no reader changes. The migration comment records assumption A1 (metadata-only ADD COLUMN on PostgreSQL 11+, brief ACCESS EXCLUSIVE lock).

## Deviations from Plan

None - plan executed exactly as written. (Minor test-authoring fixes during Task 1: owner list JSON field is `id`, not `photoId`; `filterNotNull()` on the column-name query. Both within the new test files, no behaviour change.)

## Issues Encountered
None. Gradle runs take 3-4 min each because of Testcontainers startup. The plan-level full regression (`com.catspell.api.admin.*`, `moderation.*`, `profile.*`, `cat.*`, `common.*`) was not run in this plan; it is scoped by the plan to after 23-01 and 23-02 are merged. Targeted regression run: `PhotoIntegrationTest` 13/13, `CatPhotoIntegrationTest` 11/11, `AdminAuditIntegrationTest` 6/6, `AdminPhotoRemovalIntegrationTest` 10/10.

## Authentication Gates
None.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plans 23-03 (queue read), 23-04 (approve) and 23-05 (depth gauge) can read and write `review_status` and use the `idx_*_review_pending` indexes; seed PENDING_REVIEW rows via `ModerationTestSupport`.
- Known stubs: none.

## Self-Check: PASSED
- Created files present: V31 migration and the three test classes
- Commits `7b13b8b`, `6d06b90`, `4aff77b` are on branch phase/23-photo-review-queue
- Acceptance greps: one V31 file, 2 `ADD CONSTRAINT chk_`, 2 `DEFAULT 'APPROVED'`, 2 non-comment `CREATE INDEX`, `@Test` counts 4 and 6
- Verify commands: all targeted classes green (see Issues Encountered)

---
*Phase: 23-photo-review-queue*
*Completed: 2026-12-16*
