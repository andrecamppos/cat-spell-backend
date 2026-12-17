---
phase: 23-photo-review-queue
plan: 03
subsystem: api
tags: [spring-boot, kotlin, postgresql, keyset-pagination, native-sql, admin-api, openapi]

requires:
  - phase: 23-photo-review-queue
    provides: "V31 review_status columns and partial indexes, PENDING_REVIEW entry on confirmUpload, seed fixtures with review state (plan 23-02)"
  - phase: 22-report-triage
    provides: "reports.photo_type/photo_id with idx_reports_photo, keyset SQL and cursor patterns (ReportGroupSql, ReportGroupCursor)"
  - phase: 21-admin-moderation-actions
    provides: "POST /api/admin/photos/{type}/{photoId}/remove, which removes a queued photo"
provides:
  - "GET /api/admin/photos/review-queue: one keyset-paged feed of ACTIVE PENDING_REVIEW user and cat photos, reported first, oldest first, optional photoType filter"
  - "PhotoReviewQueueSql (six constant statements), PhotoReviewQueueQueryService, PhotoReviewQueuePage/Item DTOs and the opaque PhotoReviewCursor"
  - "openapi operation listPhotoReviewQueue, ADMIN_ROUTES guard entry and a Photo review queue section in docs/CONFIGURATION.md"
affects: [23-04-approve, 23-05-queue-depth-gauge]

actuals:
  tokens: 12000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Closed-set request filters pick one of six precomputed SQL constants (3 type scopes x cursor) instead of binding the filter"
    - "Keyset row-value comparison over (-open_count, created_at, photo_type, photo_id) with every bind parameter explicitly cast"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt
    - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDtos.kt
    - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueQueryService.kt
    - src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueIntegrationTest.kt
  modified:
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - docs/openapi.yaml
    - docs/CONFIGURATION.md

key-decisions:
  - "Rows return rendition storage keys (s3Key, thumbnailS3Key, mediumS3Key), not URLs: the locked D-07 amendment of 2026-12-16, so no URL builder or config key was added"
  - "photoType is never a bind parameter; it selects which UNION branches exist (six constant statements), keeping untyped NULL parameters out of PostgreSQL"
  - "PhotoReviewCursor duplicates epochMicros/instantOfMicros as file-private functions rather than touching the Phase 22 file"
  - "AdminPhotoReviewController maps /api/admin/photos so plan 23-04 can add the approve route in the same class"

patterns-established:
  - "Queue cursor: base64url (no padding) of v1:<openCount>:<createdAtMicros>:<USER|CAT>:<uuid> with a canonical re-encode check and a fixed non-echoing message"

requirements-completed: [ADM-02]

coverage:
  - id: D1
    description: "An admin lists freshly uploaded user and cat photos together in one response, the reported cat photo ahead of the unreported user photo, with owner, cat and storage keys and no reporter data"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueIntegrationTest#tracer - freshly uploaded user and cat photos are listed together with the reported one first"
        status: pass
    human_judgment: false
  - id: D2
    description: "Order is open-report count descending, then created_at, photo_type, photo_id; RESOLVED reports are ignored, IN_REVIEW counts, counts are per photo type; paging through ties visits every row exactly once"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueIntegrationTest (ordering, tie-break and exact-once paging tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "photoType filter, bounded limit, strict cursor and photoType validation with fixed non-echoing 400 messages; hostile input leaves the tables intact"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueIntegrationTest (filter, limit, cursor validation and photoType validation tests)"
        status: pass
    human_judgment: false
  - id: D4
    description: "PENDING, REMOVED and APPROVED photos never appear; an empty queue and a page past the last row are 200 with empty items; no reporter field or id in any row; 401 without an admin token and with an app-user token"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueIntegrationTest (exclusions, empty page, no reporter data and 401 tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "Removing a queued photo through the Phase 21 route drops it from the queue and leaves its reports OPEN"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueIntegrationTest#removing a queued photo through the Phase 21 route drops it from the queue and keeps its reports open"
        status: pass
    human_judgment: false
  - id: D6
    description: "The route is registered in the docs guard, documented in openapi (listPhotoReviewQueue, admin bearer) and described in the operator configuration doc"
    requirement: ADM-02
    verification:
      - kind: unit
        ref: "AdminDocsConsistencyTest (admin routes, admin schemas and bearer scheme tests)"
        status: pass
    human_judgment: false

duration: 38min
completed: 2026-12-16
status: complete
plan_head_before: 8cdecbbcc0176373720f7828deb7acfa56fdc014
plan_head_after: aa46864e0789cc5cb951b6ead23d7182a9110541
commits: 3
---

# Phase 23 Plan 03: Photo Review Queue Read API Summary

**GET /api/admin/photos/review-queue returns ACTIVE PENDING_REVIEW user and cat photos in one keyset-paged feed ordered by open-report count, then age, type and id, with rendition storage keys and no reporter data.**

## Performance

- **Duration:** ~38 min (the 27 minute broad regression run included)
- **Started:** 2026-12-16T12:28:33Z
- **Completed:** 2026-12-16T13:06:42Z
- **Tasks:** 3
- **Files modified:** 8 (5 created, 3 modified)

## Accomplishments
- One native statement family over `user_photos` and `cat_photos` (UNION ALL) with an open-report CTE (`OPEN` plus `IN_REVIEW` photo reports, joined on `photo_type` and `photo_id`), a row-value keyset cursor and a total order, exposed through `GET /api/admin/photos/review-queue`.
- Request values never reach SQL text: `photoType` chooses one of six constants (`ALL`, `USER_ONLY`, `CAT_ONLY` x cursor), the cursor binds as four cast parameters, and `limit` is clamped to 1 to 200 with size+1 paging.
- 13 integration tests cover the tracer on a real upload and confirm, the type filter, ordering with RESOLVED and IN_REVIEW boundaries, a wrong-type report not being attributed, ties by type then id, exact-once paging at page sizes 1, 2 and 3 (also per type), limit clamping, hostile cursor and `photoType` input, exclusions, empty pages, no reporter data, 401 handling and removal through the Phase 21 route.
- Docs: guard entry, openapi operation and schemas, and a `### Photo review queue` section describing entry, ordering, the storage-key contract and removal.

## Task Commits

1. **Task 1: Tracer, an admin lists freshly uploaded user and cat photos, the reported one first** - `6b725a3` (feat)
2. **Task 2: Type filter, strict validation, exact-once paging, exclusions, empty page and removal** - `a358737` (feat)
3. **Task 3: Register the route in the docs guard and document the queue** - `aa46864` (docs)

**Plan metadata:** recorded in the following docs commit (SUMMARY, STATE, ROADMAP, REQUIREMENTS).

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt` - six constant statements, fixed positional column order documented in the KDoc
- `src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDtos.kt` - page, item, owner and cat DTOs, `PhotoReviewCursorKey` and `PhotoReviewCursor`
- `src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueQueryService.kt` - read-only paging service, strict `photoType` parsing
- `src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt` - the GET route under `/api/admin/photos`
- `src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueIntegrationTest.kt` - 13 tests
- `src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt` - route and schema names added
- `docs/openapi.yaml`, `docs/CONFIGURATION.md` - operation, schemas and operator section

## Decisions Made
- Storage keys instead of URLs (the user-confirmed D-07 amendment), so no URL builder and no public-base-URL key exists; the doc states the panel resolves keys against the public bucket.
- `uploadedAt` stays the row `created_at` (presign time), documented rather than changed (RESEARCH Open Question 3).
- The cursor encodes the live open count, so a report resolved between page fetches can move a row; documented in the cursor KDoc and the operator doc, same trade-off as Phase 22.

## Deviations from Plan

None - plan executed exactly as written. Two small implementation notes, neither a behavior change: `AdminPhotoReviewController` was left able to host plan 23-04's approve route, and the acceptance grep for `USER_ONLY|CAT_ONLY` (at least 4 lines) needed a sentence in the `list` KDoc naming the scopes, which was folded into the Task 2 commit before Task 3.

## Issues Encountered

None. Verification: `./gradlew test --tests "*PhotoReviewQueueIntegrationTest" --tests "*AdminDocsConsistencyTest"` passes (13 and 12 tests), and the wave-merge command (`admin`, `moderation`, `profile`, `cat`, `common` packages) finished BUILD SUCCESSFUL.

## Known Stubs

None.

## Threat Flags

None. The only new surface is the planned admin-only GET route, covered by T-23-09 to T-23-13 (constant SQL, no reporter column, admin chain 401, clamped limit, canonical cursor).

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- 23-04 can add `POST /api/admin/photos/{type}/{photoId}/approve` to `AdminPhotoReviewController`; an approved photo leaves the queue because the SQL requires `review_status = 'PENDING_REVIEW'`.
- 23-05 can derive depth counts from the same `q`/`oc` fragments in `PhotoReviewQueueSql`; the fragments are private constants, so it should add its statement inside that object.

## Self-Check: PASSED

- Created files exist: the four production files and the integration test under `admin/photo` (verified, all present and committed).
- Commits `6b725a3`, `a358737`, `aa46864` are ancestors of HEAD; `commits: 3` measured with `git rev-list --count` from the persisted ledger.
- All task acceptance criteria re-run and passing; plan-level verification and wave-merge run green.

---
*Phase: 23-photo-review-queue*
*Completed: 2026-12-16*
