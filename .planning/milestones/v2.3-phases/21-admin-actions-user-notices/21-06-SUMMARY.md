---
phase: 21-admin-actions-user-notices
plan: 06
subsystem: moderation
tags: [spring-boot, kotlin, photo-removal, read-paths, owner-rules, api-docs]

requires:
  - phase: 21-admin-actions-user-notices
    provides: PhotoStatus constants, REMOVED soft delete and ModerationTestSupport (plan 04), quarantine sweeper (plan 05), notice pipeline (plan 02)
provides:
  - "PhotoService.deletePhoto and CatPhotoService.deletePhoto answer 404 for REMOVED rows before any storage or row change; renumbering after an owner delete skips REMOVED rows"
  - "PhotoRemovalOwnerRulesIntegrationTest: owner delete, confirm and reorder rules, cap boundaries (6 and 10, PENDING counts, REMOVED never), position stability, ownership, for user and cat photos"
  - "AdminPhotoVisibilityIntegrationTest: hidden-everywhere matrix with positive controls over feed, owner profile, user profile, own lists, matches, conversations and blocks, plus primary-photo and last-photo eligibility"
  - "docs/API.md: removed-photo behavior in User Photos and Cat Photos, new Moderation notices section (email, push payload, delivery, appeals)"
affects: [22-reports-queue, 23-photo-review-queue]

actuals:
  tokens: 9500
  tasks: 3
  commits: 3
plan_head_before: 96e2015d71f5ddaf502ba97d4aad583f461e0413
plan_head_after: 3423b823d399e9461d3c83c86d8485c04d6425b8

tech-stack:
  added: []
  patterns:
    - "Owner-facing guard: a moderated row is answered as not found before any side effect, so the owner cannot destroy evidence"
    - "Absence scans always pair with a positive control on the same raw response body"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/admin/PhotoRemovalOwnerRulesIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoVisibilityIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt
    - src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt
    - docs/API.md

key-decisions:
  - "No read path needed a fix: every existing ACTIVE filter held, so the matrix proves them without new production code beyond the two delete guards"
  - "Row comparisons in owner-rule tests exclude quarantine_state only, because plan 05's asynchronous quarantine is the one writer allowed to touch a removed row"
  - "Confirm of a REMOVED photo keeps the existing not-PENDING refusal (409) rather than a new 404; the plan only requires a non-2xx answer"

patterns-established:
  - "Tests seed photo rows straight into the database and remove through the real admin route, asserting database state and API bodies only, never storage"

requirements-completed: [PHOTO-04, ADM-04]

coverage:
  - id: D1
    description: "A removed user or cat photo cannot be deleted by its owner (404, row byte-identical apart from quarantine_state), confirm is refused, reorder naming it is 400, exact active ids are 200 and leave the removed position untouched"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/PhotoRemovalOwnerRulesIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D2
    description: "Photo caps count ACTIVE and PENDING only: 6 (user) and 10 (cat) refuse the next upload URL with 400, one removal frees exactly one slot, PENDING counts, six or ten REMOVED rows accept a new upload"
    requirement: PHOTO-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/PhotoRemovalOwnerRulesIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "After a removal none of the three keys appears in the feed, owner profile, user profile, own photo lists, matches, conversations or blocks (each with a positive control); the next ACTIVE photo is primary and no display_order is renumbered"
    requirement: PHOTO-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoVisibilityIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "A user whose only photo is removed leaves the feed and shows no photos; a cat whose only photo is removed is never a CAT card"
    requirement: PHOTO-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoVisibilityIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "docs/API.md documents hidden removed photos, 404 on delete, gaps in positions, caps, and the Moderation notices contract (four kinds, email contents, moderation_notice push payload, best effort, no in-app appeal)"
    requirement: PHOTO-04
    verification:
      - kind: integration
        ref: "./gradlew test --rerun --tests *SanctionDocsConsistencyTest --tests *AdminDocsConsistencyTest"
        status: pass
    human_judgment: true
    rationale: "Documentation wording and completeness need a human read; the consistency tests only guard routes, codes and placeholders"

duration: 24min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 06: Removed Photos From the User's Side Summary

**A removed photo can no longer be deleted by its owner (404 before any storage or row change), is proven invisible on every user-facing read path with positive controls, frees its cap slot, and the API docs now carry the moderation notice contract.**

## Performance

- **Duration:** 24 min (about 11 of them the wave-sampling run)
- **Started:** 2026-12-13T18:07:54Z
- **Completed:** 2026-12-13T18:32Z
- **Tasks:** 3
- **Files modified:** 5 (2 created)

## Accomplishments
- Tracer: `PhotoService.deletePhoto` answers `ResourceNotFoundException` for REMOVED rows before any storage call, and the post-delete renumbering skips REMOVED rows so their stored position survives (D-13, D-16).
- The same guard and renumbering skip in `CatPhotoService.deletePhoto`; cap, confirm, reorder and list code was left unchanged because it already counted and matched ACTIVE and PENDING only.
- `PhotoRemovalOwnerRulesIntegrationTest` (13 tests): delete 404 with the row intact, confirm refused, reorder 400 on a removed id and 200 on the exact active ids, renumbering with a removed sibling, caps at both sides of 6 and 10 (PENDING counts, REMOVED never), another user's delete, wrong-cat addressing.
- `AdminPhotoVisibilityIntegrationTest` (6 tests): raw-body scans of the feed, cat owner profile, user profile, both own lists, matches, conversations and blocks, each preceded by a positive control; next ACTIVE photo becomes the feed card photo with stored orders unchanged; non-primary removal keeps the first photo; last-photo eligibility for both user and cat.
- `docs/API.md`: photo sections updated and a new "Moderation notices" section (four kinds, email contents, push payload, best-effort delivery, no in-app appeal).

## Task Commits

1. **Task 1: Tracer - owner rules after a user photo removal** - `fd57529` (feat)
2. **Task 2: Expansion - the same guards and rules for cat photos** - `b4c2558` (feat)
3. **Task 3: Expansion - hidden-everywhere matrix, primary photo proof, API docs** - `3423b82` (test)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt` - REMOVED guard and renumbering filter in `deletePhoto`
- `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt` - same, plus `PhotoStatus` import
- `src/test/kotlin/com/catspell/api/moderation/admin/PhotoRemovalOwnerRulesIntegrationTest.kt` - owner rules, user and cat
- `src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoVisibilityIntegrationTest.kt` - hidden-everywhere matrix
- `docs/API.md` - photo behavior and Moderation notices section

## Decisions Made
- No read path regressed or leaked, so no filter was added anywhere; the matrix is the guard that fails the build if one does.
- Owner-rule tests compare whole rows minus `quarantine_state`, the only column the asynchronous quarantine writes (plan 05).
- Confirming a REMOVED photo stays the existing 409 (not PENDING) refusal.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Positive control asserted a medium key on endpoints that do not return one**
- **Found during:** Task 3
- **Issue:** The first test run expected the owner and user profile bodies to contain the photo's medium key; those endpoints expose only `s3Key` and `thumbnailS3Key`.
- **Fix:** The pre-removal positive control for those two endpoints checks the original and thumbnail keys; the post-removal absence scans still cover all three keys.
- **Files modified:** `AdminPhotoVisibilityIntegrationTest.kt`
- **Commit:** `3423b82`

**Total deviations:** 1 auto-fixed (test assertion). **Impact:** none on production behavior.

## Issues Encountered
- Wave run `moderation.*` + `profile.*` + `cat.*` + `discovery.*` finished BUILD SUCCESSFUL in 10m 47s; the result XML under `build/test-results/test` counts 456 tests, 0 skipped, 0 failures, 0 errors. `git diff --exit-code -- build.gradle.kts` is clean.
- Gradle treats `docs/API.md` as no test input, so the docs consistency tests were rerun with `--rerun` after the docs edit; both pass.

## Known Stubs

None.

## Threat Flags

None. T-21-28 is covered by the delete guard and the byte-identical row assertions; T-21-29 by the matrix; T-21-30 accepted as planned; T-21-SC by the clean `build.gradle.kts` diff.

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- Phase 21 has all six plans executed; ready for phase verification.
- Known residual carried forward unchanged: the one-time medium backfill job could write a public medium object for a photo removed while it runs (job off by default).

## Self-Check: PASSED

All created and modified files exist; commits fd57529, b4c2558 and 3423b82 are on the branch (`git rev-list --count` from the recorded base is 3); all acceptance criteria and the plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
