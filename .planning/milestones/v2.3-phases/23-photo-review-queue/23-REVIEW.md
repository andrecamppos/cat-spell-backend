---
phase: 23-photo-review-queue
reviewed: 2026-12-16T00:00:00Z
depth: standard
files_reviewed: 32
files_reviewed_list:
  - docs/API.md
  - docs/ARCHITECTURE.md
  - docs/CONFIGURATION.md
  - docs/openapi.yaml
  - src/main/kotlin/com/catspell/api/admin/action/AdminPhotoReviewActions.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
  - src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt
  - src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt
  - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDtos.kt
  - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueQueryService.kt
  - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt
  - src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt
  - src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt
  - src/main/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJob.kt
  - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt
  - src/main/kotlin/com/catspell/api/moderation/service/PhotoReviewService.kt
  - src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt
  - src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt
  - src/main/resources/application.yml
  - src/main/resources/db/migration/V31__photo_review_queue.sql
  - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewApproveIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewEntryIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewMetricsSecurityIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDepthIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewV31MigrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewV31UpgradeTest.kt
  - src/test/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJobTest.kt
  - src/test/kotlin/com/catspell/api/moderation/admin/ModerationTestSupport.kt
  - src/test/resources/application.yml
findings:
  critical: 0
  warning: 3
  info: 3
  total: 6
status: issues_found
---

# Phase 23: Code Review Report

**Reviewed:** 2026-12-16
**Depth:** standard
**Files Reviewed:** 32
**Status:** issues_found

## Summary

Reviewed the photo review queue (query service, constant-SQL keyset paging, cursor codec, approve action, depth gauge job), the V31 migration, the confirm-upload hooks, the admin security chain change for `/actuator/metrics`, the docs and the test suite.

The production code is in good shape. SQL is built only from constant fragments with bound, cast parameters. The cursor is canonical, so it round-trips and never echoes its input. The keyset comparison is consistent with the `ORDER BY`. Approval is serialized by a row lock, and audit and domain change share one transaction. The metrics endpoint is reachable only through the admin chain, and the user filter skips it. No reporter data leaves the database. No security vulnerability or data-loss defect was found, so there are no blockers. The findings are about concurrency robustness, migration locking and operability of the depth gauge.

Four read-only checks:
- `reports.photo_type` stores `USER`/`CAT` (`kind.name`), which matches the join in `OPEN_COUNTS`.
- `user_profiles.user_id` is UNIQUE, so the owner join cannot duplicate queue rows. That keeps the depth counts equal to the queue size.
- `admin_audit_log` has no CHECK on `action`, so `PHOTO_APPROVED` needs no migration.
- Test profile sets the refresh delays to 86400000 ms, so background refresh does not interfere with the tests.

## Warnings

### WR-01: Unlocked full-row UPDATEs can silently revert an approval (lost update on the new review columns)

**File:** `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt:152-168`, `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt:158-176` (entities: `UserPhoto.kt:85-93`, `CatPhoto.kt:62-70`)
**Issue:** `reorderPhotos` loads the owner's ACTIVE photos without a lock, mutates `displayOrder` and calls `saveAll`. The entities have no `@DynamicUpdate`, so Hibernate writes every column from the stale loaded state, including the new `review_status`, `reviewed_at` and `reviewed_by_admin_id`. If an admin's approval commits between the load and the flush, the reorder writes back `PENDING_REVIEW` and clears `reviewed_*`:
- The photo re-enters the queue.
- The `PHOTO_APPROVED` audit row still exists and now contradicts the photo row.
- The CHECK constraint does not catch this, because the stale state is internally consistent.

The window is small, but the endpoints are user-triggered and the effect is silent. The same stale write can also revert a concurrent moderator removal's `status`/`removed_*` columns. That is the pre-existing hazard Phase 21 only guarded on `deletePhoto`, and the new columns widen it. A double-submitted `confirmUpload` (no lock, `status` check on a stale read) can likewise overwrite an approval made between the two requests.
**Fix:** Make partial updates the default for both photo entities, and lock where the whole row set is rewritten:
```kotlin
@Entity
@Table(name = "user_photos")
@org.hibernate.annotations.DynamicUpdate
class UserPhoto( ... )   // same on CatPhoto
```
Optionally also load the rows with `PESSIMISTIC_WRITE` in `reorderPhotos`, as `deletePhoto` does for the single row.

### WR-02: V31 holds ACCESS EXCLUSIVE during a full-table CHECK validation, and the header comment understates it

**File:** `src/main/resources/db/migration/V31__photo_review_queue.sql:14-16, 28-36`
**Issue:** The comment says only that "ALTER TABLE still takes a brief ACCESS EXCLUSIVE lock". The `ADD COLUMN ... DEFAULT` part is metadata-only. The two `ADD CONSTRAINT ... CHECK` statements are validated against every existing row while the ACCESS EXCLUSIVE lock is held. They block all reads and writes of `user_photos` and `cat_photos` for the duration of a full scan. Photo reads sit on hot user paths, so the lock time grows with table size. The `REFERENCES admins(id)` inside `ADD COLUMN` also takes a lock on `admins`.
**Fix:** Add the constraints without the scan, then validate with a weaker lock:
```sql
ALTER TABLE user_photos ADD CONSTRAINT chk_user_photos_review CHECK (...) NOT VALID;
ALTER TABLE user_photos VALIDATE CONSTRAINT chk_user_photos_review;
```
Do the same for `cat_photos`. Update the comment to describe the real locking.

### WR-03: A failing depth refresh is invisible, and a never-successful refresh reads as an empty queue

**File:** `src/main/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJob.kt:33-36, 60-66`
**Issue:**
1. `catch (e: Exception)` declares an unused `e` and logs a fixed line with no exception class, so a persistent failure (a bad SQL change, a lost grant, a type-mapping error) cannot be diagnosed from the logs. The "no exception text" rule is meant to avoid leaking data, but the class name is safe and enough to triage.
2. The four atomics start at 0 and keep their last value on failure. If the first refresh (or every refresh) fails, the gauge reports 0 on all four series, which is indistinguishable from a healthy, empty queue. An operator alerting on "queue depth > N" sees a false "all clear". Docs tell operators to infer staleness from log lines, and nothing is exposed on the metrics endpoint.
**Fix:** Log the class only, and make "no data yet" distinguishable, for example:
```kotlin
} catch (e: Exception) {
    log.warn("Photo review queue depth refresh failed: {}", e.javaClass.simpleName)
}
```
Also seed the values with NaN (hold a `Double` in an `AtomicReference`/`DoubleAdder`, or register a `photo.review.queue.depth.last.success` timestamp gauge) so a missing refresh is visible. Adjust the "reads 0 until the first refresh" statements in `docs/CONFIGURATION.md` and the job test accordingly.

## Info

### IN-01: Queue SQL duplication and layering inversion

**File:** `src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt:62, 73-78`, `src/main/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJob.kt:3`
**Issue:** `DEPTH_COUNTS` re-spells `WITH q AS ($USER_BRANCH UNION ALL $CAT_BRANCH), $OPEN_COUNTS`, which is exactly `ALL_CTE`. The "cannot drift from the queue" guarantee rests on a copy. `DEPTH_COUNTS` is also a public `const` inside an `internal object`. Separately, `common.scheduling` now depends on the `admin.photo` package (the common layer imports a feature package).
**Fix:** Build `DEPTH_COUNTS` from `ALL_CTE` (`ALL_CTE + "SELECT ..."`). Consider moving the job next to the query service.

### IN-02: Review-state transition is spelled out twice, with raw status literals

**File:** `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt:114-115`, `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt:118-119`
**Issue:** Both confirm paths set `status = "ACTIVE"` and `reviewStatus = PENDING_REVIEW` as two adjacent assignments. They use the string literal `"ACTIVE"` even though `PhotoStatus.ACTIVE` exists and is used in the same files. The column and entity default is `APPROVED`, so any future code path that sets a photo ACTIVE without also setting `reviewStatus` silently bypasses moderation. Nothing in the type system or the schema prevents it.
**Fix:** Use `PhotoStatus.ACTIVE`. Put the "confirmed upload" transition behind one small shared function, or a domain method on the entity such as `markConfirmed()`, so status and review state cannot diverge.

### IN-03: Two tests assert less than their names claim

**File:** `src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt:96-107, 180-215`, `src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDepthIntegrationTest.kt:304-313`
**Issue:**
- `every admin route has an operation and no extra admin route is documented` compares `openapi.yaml` against a hand-maintained `ADMIN_ROUTES` list, not against the controllers' real mappings. A new route that someone forgets in both places passes. The test name overstates what it proves.
- The build-file guard scans `build.gradle.kts` for words like `influx` or `otlp`. It depends on the working directory being the project root and fails on any unrelated dependency or property containing one of those substrings.

**Fix:** Derive `ADMIN_ROUTES` from `RequestMappingHandlerMapping` in a Spring test, or rename the test to say it checks documentation against a fixed list. Anchor the build-file guard on dependency coordinates (`implementation("...")` lines) rather than free substrings.

---

_Reviewed: 2026-12-16_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
