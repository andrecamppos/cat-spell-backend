---
phase: 21-admin-actions-user-notices
fixed_at: 2026-12-13T19:55:00Z
review_path: .planning/phases/21-admin-actions-user-notices/21-REVIEW.md
iteration: 1
findings_in_scope: 4
fixed: 4
skipped: 0
status: all_fixed
---

# Phase 21: Code Review Fix Report

**Fixed at:** 2026-12-13
**Source review:** .planning/phases/21-admin-actions-user-notices/21-REVIEW.md
**Iteration:** 1

**Summary:**
- Findings in scope: 4 (fix_scope critical_warning; IN-01..IN-04 are out of scope)
- Fixed: 4
- Skipped: 0

**Verification:** run in an isolated git worktree (Gradle + Testcontainers), not the main checkout. Targeted suites run: `com.catspell.api.moderation.admin.*` (all 15 classes, 0 failures), `CatPhotoIntegrationTest`, `PhotoIntegrationTest`. The full suite was not run.

## Fixed Issues

### WR-01: Cat profile deletion destroys unquarantined evidence when quarantine fails

**Files modified:** `src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt`, `src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt`, `src/test/kotlin/com/catspell/api/moderation/admin/CatProfileDeleteQuarantineIntegrationTest.kt`, `docs/CONFIGURATION.md`
**Commits:** 6330b62 (code and test), 51cdc6b (docs)
**Applied fix:** After the best-effort quarantine pass, `deleteCatProfile` re-reads the DB (`existsByCatProfileIdAndQuarantineState`, because the bulk DONE update does not refresh loaded entities) and throws `IllegalStateException` (mapped to 409) if any photo is still PENDING. Nothing is deleted and the transaction rolls back. The old test that asserted the deletion succeeded despite a quarantine failure was replaced by one asserting a 409, evidence and rows kept, and a successful retry. The docs line that described the old lossy behavior was updated.
**Behavior change:** a cat with REMOVED+PENDING photos can no longer be deleted while storage is failing (409, retryable).

### WR-02: Owner delete can race a moderator removal and destroy the evidence

**Files modified:** `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt`, `src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt`, `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt`, `src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt`
**Commit:** 7209953
**Applied fix:** Added `findByIdAndUserIdForUpdate` and `findByIdAndCatProfileIdForUpdate` (PESSIMISTIC_WRITE, the same lock as the removal service's `findByIdForUpdate`) and used them in both `deletePhoto` methods, so the REMOVED check runs after any in-flight removal commits. `confirmUpload` was left unchanged, as the review said it is less critical. The race itself is not covered by a new test (existing owner-rule and photo suites pass).
**Status note:** concurrency fix, requires human verification of the locking semantics.

### WR-03: Quarantine sweeper can starve behind permanently failing rows

**Files modified:** `src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt`
**Commit:** 4da3769 (the starvation test is in 54d39d1, since it relies on WR-04)
**Applied fix:** `sweepOnce` now pages per photo type. Rows that did not finish (exception or `false`) stay at the head of the ordered result, so the next fetch uses `PageRequest.of(0, notFinished + BATCH_SIZE).drop(notFinished)` and moves past them. It stops after `BATCH_SIZE` finished rows or a short page, which keeps the existing "50 finished per type per run" contract. A poison row costs one retry per sweep. A row that another instance finishes mid-run is counted as not finished, so one newer row may wait until the next sweep.
**Status note:** logic change, requires human verification.

### WR-04: A photo is marked DONE when none of its objects exist in either bucket

**Files modified:** `src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt`, `src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineSweeperIntegrationTest.kt`
**Commit:** 54d39d1
**Applied fix:** `quarantine` now logs a warning and returns false, leaving the row PENDING, when it has keys and none could be confirmed in either bucket. Tests: the "keys exist nowhere" test now expects the row to stay PENDING; added `pendingUserWithObjects` and made existing tests that relied on object-less rows being finalized seed real objects; added `rows that never finish do not starve newer rows behind them` (51 object-less rows plus one healthy newer row).
**Status note:** logic change, requires human verification.
**Operational note:** rows whose objects are genuinely gone will now stay PENDING and be retried on every sweep (one warn log line per row per sweep). The review accepted this in exchange for visibility.

## Skipped Issues

None.

Out of scope for this run (fix_scope critical_warning): IN-01, IN-02, IN-03, IN-04 remain open.

---

_Fixed: 2026-12-13_
_Fixer: Claude (gsd-code-fixer)_
_Iteration: 1_
