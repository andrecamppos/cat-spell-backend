---
phase: 23-photo-review-queue
plan: 04
subsystem: api
tags: [spring-boot, kotlin, postgresql, admin-api, audit, pessimistic-lock, openapi]

requires:
  - phase: 23-photo-review-queue
    provides: "V31 review_status/reviewed_at/reviewed_by_admin_id columns and PENDING_REVIEW entry (23-02); the review queue read API and AdminPhotoReviewController (23-03)"
  - phase: 21-admin-moderation-actions
    provides: "PhotoRemovalService row-lock pattern, AdminModerationActions audit wrapper, PhotoKind"
  - phase: 19-admin-identity-and-audit
    provides: "AdminAuditService MANDATORY-propagation audit write and the audit-coverage drift guards"
provides:
  - "POST /api/admin/photos/{type}/{photoId}/approve: audited, idempotent, optional-reason approval that takes a photo out of the review queue"
  - "PhotoReviewService (domain rule under the photo row lock) and AdminPhotoReviewActions (transactional audited wrapper)"
  - "AdminAuditAction.PHOTO_APPROVED, appended last"
  - "optionalReasonRoutes exemption in AdminAuditIntegrationTest with a stale-exemption guard and a dedicated audit test"
  - "openapi approvePhoto, ApprovePhotoRequest/Response, PHOTO_APPROVED in the audit action enum, CONFIGURATION.md row and approve semantics"
affects: [23-05-queue-depth-gauge]

actuals:
  tokens: 12700
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Approve mirrors the removal shape: one private transition() holds the rules (REMOVED and non-ACTIVE conflict, APPROVED no-op, otherwise mark), the wrapper audits only an applied change"
    - "A product decision that conflicts with a blanket drift guard becomes an explicit, guarded exemption set (optionalReasonRoutes) with its own proving test, not a weakened guard"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/moderation/service/PhotoReviewService.kt
    - src/main/kotlin/com/catspell/api/admin/action/AdminPhotoReviewActions.kt
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewApproveIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
    - src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - docs/openapi.yaml
    - docs/CONFIGURATION.md

key-decisions:
  - "D-08 (optional reason) wins over the Phase 19 mandatory-reason rule for approve only; the audit row is still always written for an applied approval and the exemption is explicit, minimal and tested"
  - "A REMOVED photo is 409 PHOTO_REMOVED (not a silent no-op as in removal) so approve can never resurrect or re-stamp a removed photo; an already APPROVED photo is a 200 no-op that keeps the first reviewer"
  - "PhotoReviewService has no report, notice or storage dependency, which is how D-10 and the not-a-sanction rule are enforced structurally"

patterns-established:
  - "Approve and remove serialize on the same photo row lock, so a race ends REMOVED with at most one PHOTO_APPROVED row and no 5xx"

requirements-completed: [PHOTO-02, ADM-02]

coverage:
  - id: D1
    description: "An admin approves a freshly uploaded user photo: it leaves the queue, the row carries reviewer and clock time, one PHOTO_APPROVED audit row is written, status stays ACTIVE and the owner is not notified"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest#tracer - an admin approves a freshly uploaded user photo and it leaves the queue, audited"
        status: pass
    human_judgment: false
  - id: D2
    description: "The reason is optional (no body, empty object, null, blank, whitespace all store null), is trimmed, 1000 characters is stored whole and 1001 is a 400 that changes nothing"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest#the reason is optional, blank counts as absent and a reason is trimmed"
        status: pass
    human_judgment: false
  - id: D3
    description: "Approve is idempotent: a repeat or a legacy APPROVED row is a 200 with applied false, no audit row and the first reviewed_at and reviewed_by_admin_id kept"
    requirement: PHOTO-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest (repeat approval and legacy row tests)"
        status: pass
    human_judgment: false
  - id: D4
    description: "REMOVED is 409 PHOTO_REMOVED, a not-active photo 409 PHOTO_NOT_ACTIVE, unknown or other-type ids 404, a bad type 400 without echo, no/app-user/garbage token 401; none changes the photo or writes an audit row"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest (REMOVED, not ACTIVE, not found and type, authentication tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "Cat photos are approved with CAT_PHOTO audit target and the cat owner named; approval sends no email or push and queues no quarantine"
    requirement: PHOTO-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest (cat photo and not-a-sanction tests)"
        status: pass
    human_judgment: false
  - id: D6
    description: "Approving never changes a report row (OPEN and IN_REVIEW stay byte-identical), also after a following removal; the queue shrinks in order and ends empty"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest (reports untouched and queue effect tests)"
        status: pass
    human_judgment: false
  - id: D7
    description: "Two simultaneous approvals give one applied true, one applied false and one audit row; approve versus remove never returns 5xx and ends REMOVED"
    requirement: PHOTO-02
    verification:
      - kind: integration
        ref: "PhotoReviewApproveIntegrationTest (two race tests)"
        status: pass
    human_judgment: false
  - id: D8
    description: "Drift guards stay honest: route and schemas in ADMIN_ROUTES, openapi approvePhoto and PHOTO_APPROVED enum value, CONFIGURATION row, and the optional-reason exemption is stale-checked and proven to still audit with and without a reason"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "AdminAuditIntegrationTest (route coverage, exemption stale-guard and optional-reason audit tests) and AdminDocsConsistencyTest"
        status: pass
    human_judgment: false

duration: 30min
completed: 2026-12-16
status: complete
plan_head_before: 12368699e43c9a632a27cdc177f8f37af93d63fe
plan_head_after: 4c2477c36d2694860d4bf6d1dd756d1599544053
commits: 3
---

# Phase 23 Plan 04: Photo Approve Route Summary

**POST /api/admin/photos/{type}/{photoId}/approve takes a photo out of the review queue under the photo row lock with an optional reason, one same-transaction PHOTO_APPROVED audit row, idempotent repeats, 409 for removed or not-active photos, and no effect on reports, notices or storage.**

## Performance

- **Duration:** ~30 min (three Testcontainers gradle runs of about 3 min each, plus compile fixes)
- **Started:** 2026-12-16T13:09:04Z
- **Completed:** 2026-12-16T13:38:49Z
- **Tasks:** 3
- **Files modified:** 9 (3 created, 6 modified)

## Accomplishments
- `PhotoReviewService.approve` loads the photo with `findByIdForUpdate` (the lock the Phase 21 removal takes), refuses REMOVED (`PHOTO_REMOVED`) and non-ACTIVE (`PHOTO_NOT_ACTIVE`) rows before any write, treats an APPROVED row as a no-op, and otherwise stamps `reviewed_at` from the injected clock and `reviewed_by_admin_id`. It has no report, notice or storage dependency (D-10, D-08).
- `AdminPhotoReviewActions.approve` is one transaction that audits only an applied approval (`PHOTO_APPROVED`, target `USER_PHOTO` or `CAT_PHOTO`, reason trimmed with blank as null, details `ownerUserId=...`).
- The controller gained the approve route with an optional body (`@RequestBody(required = false)`, `@Size(max = 1000)`), exact lowercase type validation before any database access, and `ApprovePhotoRequest`/`ApprovePhotoResponse`.
- The ADM-12 audit-coverage guard still fails for any new unaudited route; approve sits in an explicit `optionalReasonRoutes` exemption that fails if the route disappears or also appears in the mandatory-reason table, and a dedicated test proves exactly one SUCCESS row with and without a reason and none for a repeat.
- 14 integration tests cover the tracer on a real upload, optional and oversized reasons, idempotence, legacy rows, the 409/404/400/401 matrix, cat photos, no side effects, report neutrality across approve plus a following removal, queue shrinkage and two race scenarios. openapi, `docs/CONFIGURATION.md` and `AdminDocsConsistencyTest` document and guard the route.

## Task Commits

1. **Task 1: An admin approves a freshly uploaded photo and it leaves the queue, audited (tracer)** - `af6cb74` (feat)
2. **Task 2: Drift guards and docs: route list, optional-reason exemption, openapi operation, audit action row** - `0267a31` (docs)
3. **Task 3: Approve edge cases: optional reason, idempotence, 409 and 404 paths, auth, cat photos, races, reports untouched** - `4c2477c` (test)

**Plan metadata:** recorded in the following docs commit (SUMMARY, STATE, ROADMAP, REQUIREMENTS).

Tracer gate: the Task 1 `<verify>` passed end-to-end (the tracer test on a real upload and confirm) before expansion. As planned, `AdminDocsConsistencyTest` and `AdminAuditIntegrationTest` were red by design after `af6cb74` and were not run there; Task 2's run of both classes in full (12 and 8 tests) closed that window at `0267a31`.

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/moderation/service/PhotoReviewService.kt` - domain approve rule under the row lock, `PhotoApprovalOutcome`
- `src/main/kotlin/com/catspell/api/admin/action/AdminPhotoReviewActions.kt` - audited transactional wrapper, `ApprovePhotoResult`
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt` - `PHOTO_APPROVED` appended last
- `src/main/kotlin/com/catspell/api/admin/photo/AdminPhotoReviewController.kt` - approve route and the two DTOs
- `src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewApproveIntegrationTest.kt` - 14 tests
- `src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt` - route and schema names
- `src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt` - `optionalReasonRoutes`, `seedQueuedPhoto`, two new tests, coverage test excludes the exempt set
- `docs/openapi.yaml`, `docs/CONFIGURATION.md` - operation, schemas, enum value, audit table row, approve text

## Decisions Made
- Flagged for the reviewer as in the plan: D-08 of this phase (reason optional) is honored over the Phase 19 mandatory-reason rule for this one route. The audit row is still always written for an applied approval, and the exemption is guarded and tested rather than a weakened guard.
- Approving a REMOVED photo is a 409, deliberately unlike removal's no-op, so approval can never touch or resurrect a removed row.

## Deviations from Plan

None - plan executed exactly as written. Notes on small implementation points, none a behavior change:

- Acceptance grep `grep -F "required = false" AdminPhotoReviewController.kt prints one line` cannot literally hold: the pre-existing GET route from plan 23-03 already carries two `@RequestParam(required = false)`, so the file has three lines. The approve route has exactly one `@RequestBody(required = false)`, which is the intent of the criterion.
- Test authoring fixes inside the new test file only: a Kotlin test name cannot contain a colon, the registration email sent by account setup had to be cleared from the mocks before the no-notice assertion, and the 400 non-echo assertion checks the problem `title` and `detail` (the standard `instance` member carries the caller's own request path).

**Total deviations:** 0 auto-fixed. **Impact on plan:** none.

## Issues Encountered

None in production code. The broad wave-merge command (`com.catspell.api.admin.*`, `moderation.*`, `profile.*`, `cat.*`) was not run in this plan; the plan-level verification set was run and is green (see below). Changes outside new files are additive (one enum value, one controller route, one test exemption), so the wave merge is left to the phase-level regression.

Verification: `./gradlew test --tests "*PhotoReviewApproveIntegrationTest" --tests "*PhotoReviewQueueIntegrationTest" --tests "*AdminAuditIntegrationTest" --tests "*AdminDocsConsistencyTest" --tests "*ReportClaimIntegrationTest" --tests "*AdminTokenIsolationIntegrationTest"` exits 0 (14, 13, 8, 12, 8 and 6 tests, no failures).

## Known Stubs

None.

## Threat Flags

None. The only new surface is the planned admin-only approve route, covered by T-23-14 to T-23-19 (admin chain 401, same-transaction audit, REMOVED/non-ACTIVE conflicts, row-lock races, reason kept only in the audit row, no report dependency).

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- Plan 23-05 (queue depth gauge and refresh job) can rely on approval being the exit path from `PENDING_REVIEW`: the gauge counts rows the approve route now drains.
- The external admin panel can call approve with or without a body; `applied` false is the safe repeat answer.

## Self-Check: PASSED

- Created files exist: `PhotoReviewService.kt`, `AdminPhotoReviewActions.kt`, `PhotoReviewApproveIntegrationTest.kt` (verified, all committed).
- Commits `af6cb74`, `0267a31`, `4c2477c` are ancestors of HEAD; `commits: 3` measured with `git rev-list --count` from the persisted ledger.
- Task acceptance criteria re-run and passing (the single literal-grep note above); plan-level verification green.

---
*Phase: 23-photo-review-queue*
*Completed: 2026-12-16*
