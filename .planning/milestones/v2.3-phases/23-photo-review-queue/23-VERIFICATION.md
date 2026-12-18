---
phase: 23-photo-review-queue
verified: 2026-12-16T23:00:00Z
status: passed
score: 4/4 must-haves verified
covered_files:
  - ".planning/phases/23-photo-review-queue/23-01-PLAN.md"
  - ".planning/phases/23-photo-review-queue/23-01-SUMMARY.md"
  - ".planning/phases/23-photo-review-queue/23-02-PLAN.md"
  - ".planning/phases/23-photo-review-queue/23-02-SUMMARY.md"
  - ".planning/phases/23-photo-review-queue/23-03-PLAN.md"
  - ".planning/phases/23-photo-review-queue/23-03-SUMMARY.md"
  - ".planning/phases/23-photo-review-queue/23-04-PLAN.md"
  - ".planning/phases/23-photo-review-queue/23-04-SUMMARY.md"
  - ".planning/phases/23-photo-review-queue/23-05-PLAN.md"
  - ".planning/phases/23-photo-review-queue/23-05-SUMMARY.md"
  - "src/main/kotlin/com/catspell/api/admin/action/AdminPhotoReviewActions.kt"
  - "src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt"
  - "src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueQueryService.kt"
  - "src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt"
  - "src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt"
  - "src/main/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJob.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/PhotoReviewService.kt"
  - "src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt"
  - "src/main/resources/db/migration/V31__photo_review_queue.sql"
covered_digest: "v3:sha256:5d1aaaa7d51883fef777fc538da6279e89c7139d841b232574636075731f843c"
behavior_unverified: 0
overrides_applied: 0
---

# Phase 23: Photo Review Queue Verification Report

**Phase Goal:** Photos go live the moment they are uploaded and are reviewed afterward: admins work one queue of not-yet-reviewed user and cat photos, with reported photos first.
**Verified:** 2026-12-16
**Status:** passed
**Re-verification:** No, initial verification

Method: source read and grep only (no Gradle, per instruction). Behavioral evidence is the pre-existing integration tests (named below) plus the separately supplied split full-suite result (1,311 tests, 0 failures), which was not re-run here.

## Observable Truths (ROADMAP success criteria)

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | A newly uploaded user or cat photo is visible to others immediately and appears in the admin queue, which lists both types together | VERIFIED | `PhotoService.kt:114-115` and `CatPhotoService.kt:118-119` set `status = "ACTIVE"` and `reviewStatus = PENDING_REVIEW` in the same confirm-upload step. These are the only two writers of ACTIVE. Visibility is unaffected: `reviewStatus` is referenced only in the model, the two confirm services, `PhotoReviewService` and the queue SQL, so no reader filters on it. `PhotoReviewQueueSql` unions a user branch and a cat branch (`ACTIVE AND PENDING_REVIEW`), with `photoType` as an optional filter. Tests: `PhotoReviewEntryIntegrationTest` (`review state does not change what other users and the owner see`, `presigned-only uploads ... never queue eligible`), `PhotoReviewQueueIntegrationTest` (`tracer - freshly uploaded user and cat photos are listed together ...`). |
| 2 | Open-report photos rank ahead of unreported ones, and queue depth is exposed as a metric | VERIFIED | `ORDER BY open_count DESC, created_at ASC, photo_type ASC, photo_id ASC`. `open_count` comes from a CTE over `reports` (`photo_id IS NOT NULL`, status OPEN or IN_REVIEW). The keyset cursor is `(-open_count, created_at, type, id)`, which matches the ORDER BY. Tests: `open report count dominates age, RESOLVED is ignored, IN_REVIEW counts ...`, `following nextCursor visits every row exactly once`. Metric: `PhotoReviewQueueDepthJob` registers four `photo.review.queue.depth` gauges (tags `type` and `reported`), fed by a scheduled refresh that runs the same SQL fragments (`DEPTH_COUNTS`). `application.yml` has `management.endpoints.web.exposure.include: health,metrics`. `AdminSecurityConfig` matches `/actuator/metrics(/**)` on the admin chain, and `JwtAuthenticationFilter` skips those paths. Tests: `PhotoReviewQueueDepthIntegrationTest`, `PhotoReviewQueueDepthJobTest`, `PhotoReviewMetricsSecurityIntegrationTest`. |
| 3 | Admin can approve a photo and it leaves the queue; pre-deploy photos start approved so the queue begins empty | VERIFIED | `POST /api/admin/photos/{type}/{photoId}/approve` calls `AdminPhotoReviewActions.approve`, which runs `PhotoReviewService.approve` under a row lock (`findByIdForUpdate`), sets `APPROVED` with `reviewedAt` and `reviewedByAdminId`, and writes a `PHOTO_APPROVED` audit row in the same transaction. A repeat approval is a no-op (`applied=false`) and a REMOVED photo is a 409. The queue predicate is `PENDING_REVIEW`, so an approved photo leaves it. V31 adds `review_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED'` to both tables. It has no data-modifying statement, so every existing row is APPROVED. CHECK constraints, a reviewer FK to `admins`, and partial indexes are present. Tests: `PhotoReviewApproveIntegrationTest` (tracer, cat approval, no-op, REMOVED 409, shrinking queue, approve/remove race), `PhotoReviewV31UpgradeTest` (`every legacy photo of both tables reads APPROVED`, `the queue starts empty ...`), `PhotoReviewV31MigrationTest`. |
| 4 | Admin can remove a photo from the queue using the Phase 21 removal and it leaves the queue | VERIFIED | There is no queue-specific removal route. The Phase 21 route `POST /api/admin/photos/{type}/{photoId}/remove` (`AdminModerationController.kt:112`) is reused, and `PhotoRemovalService` sets status REMOVED. The queue predicate requires `status = 'ACTIVE'`, so a removed photo drops out. Test: `PhotoReviewQueueIntegrationTest` `removing a queued photo through the Phase 21 route drops it from the queue and keeps its reports open`. `PhotoReviewApproveIntegrationTest` also covers the approve/remove race, which ends REMOVED with no 5xx. |

**Score:** 4/4 truths verified, 0 present but behavior-unverified.

## Required Artifacts

| Artifact | Status | Details |
|----------|--------|---------|
| `V31__photo_review_queue.sql` | VERIFIED | Substantive and applied by Flyway. Both entities carry matching columns (`@ColumnDefault` for the create-drop test schema). |
| `AdminPhotoReviewController`, `PhotoReviewQueueQueryService`, `PhotoReviewQueueSql`, `PhotoReviewQueueDtos` | VERIFIED | Wired: controller to query service to constant SQL. Cursor handling is exact-parse with a fixed-message 400. |
| `PhotoReviewService`, `AdminPhotoReviewActions`, `AdminAuditAction.PHOTO_APPROVED` | VERIFIED | Wired from the controller. Audit rows are asserted in `AdminAuditIntegrationTest` (lines 462 and 475). |
| `PhotoReviewQueueDepthJob` and the config keys `app.photos.review-queue-refresh-*` | VERIFIED | `@Component` with `@Scheduled`. The service method `depthCounts()` it calls exists. |
| `/actuator/metrics` exposure and admin chain | VERIFIED | `AdminSecurityConfig`, `application.yml` and `JwtAuthenticationFilter` all changed consistently. |

## Key Links / Data Flow

| Link | Status |
|------|--------|
| confirm-upload (user and cat) to `review_status = PENDING_REVIEW` to queue SQL | WIRED. Data comes from real DB rows (FLOWING); no static or mocked source. |
| `reports` (OPEN or IN_REVIEW, photo reports) to the `open_count` CTE to ordering and to the gauge `reported` tag | WIRED |
| approve controller to actions to service to repository lock to audit row | WIRED, single transaction |
| depth job to `queryService.depthCounts()` to atomics to `Gauge` | WIRED. Gauge reads the cached atomic, never the DB. |

## Requirements Coverage

| Requirement | Source Plans | Description | Status |
|-------------|--------------|-------------|--------|
| ADM-02 | 23-01, 23-03, 23-05 | List the photo review queue across user and cat photos; visible immediately; reported first; depth metric | SATISFIED (truths 1 and 2) |
| PHOTO-02 | 23-02, 23-04 | Approve a photo; legacy photos seeded approved | SATISFIED (truth 3) |

Both IDs match `.planning/REQUIREMENTS.md` (lines 37-38; traceability rows 93-94 mark them Complete). No orphaned requirements are mapped to Phase 23.

## Behavioral Spot-Checks

SKIPPED by instruction (no Gradle). The behavior-dependent claims are the approve/remove serialization, the cursor keyset and the gauge refresh. Each is covered by a named integration test that exists in the tree. The supplied evidence says the full suite is green (1,311 tests, 0 failures, split run). Nothing was re-executed in this verification.

## Anti-Patterns

No TBD, FIXME or XXX markers in the phase's main files. No stubs or hardcoded empty data on the queue, approve or gauge paths. The empty-page case is covered by a test and is not a stub.

## Advisory Findings (23-REVIEW.md: 0 critical, 3 warning, 3 info)

None breaks a success criterion. All are recorded as `open` in 23-REVIEW-DISPOSITION.md and should be triaged by the developer.

- **WR-01** Unlocked full-row UPDATEs (`reorderPhotos`, a double `confirmUpload`) can write back a stale `review_status`. A race between those user actions and an admin approval can re-queue an approved photo. This is a narrow race that fails safe: the photo re-enters the queue and stays visible. It does not defeat criteria 1 to 4. Recommend `@DynamicUpdate` on both photo entities as a follow-up.
- **WR-02** V31's two `ADD CONSTRAINT ... CHECK` statements validate every row under ACCESS EXCLUSIVE, so deploy lock time scales with table size. It is an operational deploy concern, not a correctness one. Consider `NOT VALID` plus `VALIDATE CONSTRAINT`. The migration is already merged to this branch, so consider this before production deploy.
- **WR-03** A failing depth refresh is logged without the exception class, and the gauge reads 0 until the first successful refresh. That is indistinguishable from an empty queue. The metric requirement ("exposed as a metric") is met, but the operability is weak. Follow-up.
- **IN-01 to IN-03** Maintainability and test-naming issues only.

## Human Verification Required

None. Operators may want to smoke-test a live deploy (upload, queue listing, approve, and a scrape of `/actuator/metrics/photo.review.queue.depth` with an admin token). That is optional, and the integration tests already cover it.

## Gaps Summary

No gaps. All four ROADMAP success criteria are implemented, wired and covered by tests. Both requirement IDs are accounted for. The security audit (25/25 threats closed, `threats_open: 0`) and the validation strategy (`nyquist_compliant: true`) are consistent with the code read here.

---

_Verified: 2026-12-16_
_Verifier: Claude (gsd-verifier)_
