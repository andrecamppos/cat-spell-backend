---
phase: 22-reports-triage
plan: 03
subsystem: api
tags: [spring-boot, jpa, moderation, reports, rate-limit, email]

requires:
  - phase: 22-reports-triage
    provides: V30 schema with reports.photo_type and photo_id, Report entity photo fields (plan 01)
provides:
  - POST /api/reports/photos (user or cat photo report, 201 with reportId)
  - ReportService.reportPhoto sharing the per-reporter bucket and a private persistAndNotify tail with report()
  - UserPhotoRepository.findActiveOwnerId and CatPhotoRepository.findActiveOwnerId (ACTIVE only)
  - ReportCreatedEvent optional photoType and photoId, and an operator-email Photo line only for photo reports
affects: [22-04, 22-05, 22-06]

actuals:
  tokens: 19000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Pretend-not-exist 404 reused for missing, non-ACTIVE, other-type and hidden photos so photo ids cannot be probed"
    - "Guard order puts every rejecting check before the single rate-limit token so failed requests cost nothing"
    - "Photo lines in the operator email carry only an enum value and a UUID and are indented like the template so trimIndent keeps one block"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/moderation/model/PhotoReportRequest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/PhotoReportEndpointIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/PhotoReportGuardIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/PhotoReportEmailRendererTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/moderation/controller/ReportController.kt
    - src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt
    - src/main/kotlin/com/catspell/api/moderation/event/ReportEvents.kt
    - src/main/kotlin/com/catspell/api/email/service/ReportEmailRenderer.kt
    - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt

key-decisions:
  - "The reported user of a photo report is the photo owner, derived from the ACTIVE owner lookup; PhotoReportRequest has no reported-user field and an extra reportedUserId in the JSON is ignored (the app mapper does not fail on unknown properties)"
  - "Hidden-pair check uses InteractionPolicy.isHidden literally (D-12), so photos of a currently suspended or banned owner are 404 and unreportable while the sanction is open; recorded in the KDoc and covered by a test"
  - "photoType is the lowercase path-segment vocabulary user or cat via PhotoKind.fromPathSegment; the stored column value is PhotoKind.name"
  - "A half-populated photo reference (only type or only id) is ignored by the operator email renderer"

patterns-established:
  - "Shared persistAndNotify tail: the user-report and photo-report paths differ only in their guards, so event publishing and the alsoBlock composition cannot drift apart"

requirements-completed: [ADM-07]

coverage:
  - id: D1
    description: "A user reports an ACTIVE user photo: 201, the report names the owner (spoofed reported user ignored), photo_type USER, photo_id set, status OPEN, no dedupe"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "PhotoReportEndpointIntegrationTest#reporting a user photo stores a report against the owner and ignores a spoofed reported user"
        status: pass
    human_judgment: false
  - id: D2
    description: "Cat photo reports resolve to the cat's owner with photo_type CAT; PENDING, REMOVED, unknown and other-type ids are 404 with no row; own photos are 400; validation and 401 behave as specified; alsoBlock blocks the owner"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "PhotoReportEndpointIntegrationTest (7 tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "A block in either direction and a suspended owner each make the photo a 404; unknown, removed and hidden photos return an identical title and detail"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "PhotoReportGuardIntegrationTest#a photo whose owner blocked the reporter is a 404 and writes no row; #a photo whose owner the reporter blocked is a 404 and writes no row; #a photo of a suspended owner is a 404 because the interaction policy hides restricted users; #unknown, removed and hidden photos answer an identical 404"
        status: pass
    human_judgment: false
  - id: D4
    description: "Failing guards consume no token; two user reports plus three photo reports reach 5 and the sixth request of either kind is 429"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "PhotoReportGuardIntegrationTest#failing guards cost no token and user and photo reports share one allowance"
        status: pass
    human_judgment: false
  - id: D5
    description: "Exactly one ReportCreatedEvent per accepted report, carrying photoType and photoId for photo reports and null for user reports; none for rejected requests"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "PhotoReportGuardIntegrationTest#accepted reports publish one event each and rejected requests publish none"
        status: pass
    human_judgment: false
  - id: D6
    description: "The operator email gains a Photo line (type and id) only when both fields are present; user reports and half-populated references render as before; the existing notification test still passes"
    requirement: ADM-07
    verification:
      - kind: unit
        ref: "PhotoReportEmailRendererTest (4 tests)"
        status: pass
      - kind: integration
        ref: "ReportNotificationIntegrationTest"
        status: pass
    human_judgment: false
  - id: D7
    description: "The new route is swept by the sanction gate and the existing report endpoints, service and notification behave as before"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "SanctionRouteSweepIntegrationTest (6 tests); ReportEndpointIntegrationTest; ReportServiceIntegrationTest"
        status: pass
    human_judgment: false

duration: 60min
completed: 2026-12-15
status: complete
commits: 3
plan_head_before: 7495fcaccb5d9850f0e9bf2598e889c654572f28
plan_head_after: b5464734004be8eb932f688d9fb07b78ffc82372
---

# Phase 22 Plan 03: Photo Reports Summary

**`POST /api/reports/photos` lets a user report one ACTIVE user or cat photo into the shared queue, with the reported user derived from the photo owner, one rate-limit bucket shared with user reports, and an identical 404 for missing, removed, other-type and hidden photos.**

## Performance

- **Duration:** about 60 min (mostly Gradle test runs, including the 25 min wave check)
- **Tasks:** 3
- **Files modified:** 10 (4 created, 6 modified)

## Accomplishments
- `PhotoReportRequest` has no reported-user field; `ReportService.reportPhoto` runs ACTIVE lookup (404), self-report (400), `InteractionPolicy.isHidden` (404) and only then the shared rate-limit token (429).
- `report(...)` keeps its exact guard order and now shares a private `persistAndNotify` tail with `reportPhoto`.
- `findActiveOwnerId` on both photo repositories (JPQL, `status = 'ACTIVE'`; for a cat photo the cat's owner).
- `ReportCreatedEvent` gained `photoType` and `photoId` with null defaults (positional contract untouched); the operator email prints a Photo line only when both are set.
- Three test classes (7 endpoint, 6 guard, 4 renderer tests) plus the existing report suites and the sanction route sweep.

## Task Commits

1. **Task 1: Tracer - a user reports one user photo and it lands in the queue under the owner** - `bd71b6b` (feat)
2. **Task 2: Cat photos, guard order, hidden pairs and the shared rate limit** - `1fa7fd5` (test)
3. **Task 3: Operator email names the reported photo** - `b546473` (feat)

**Plan metadata:** committed separately after this file (docs: complete plan).

## Decisions Made
See `key-decisions` above. The plan's flagged assumptions (D-12 via `isHidden` including restricted owners, guard order, lowercase `photoType`, no dedupe) were implemented as written.

## Deviations from Plan

None - plan executed exactly as written.

Two in-flight corrections that are not deviations: the first tracer test run failed because the test body omitted `alsoBlock` (see Issues Encountered), and a first draft of the renderer lines put raw newlines in a Kotlin string and was rewritten with correctly indented `\n` lines before its commit. The renderer test also asserts whole lines, so a regression in `trimIndent` alignment would fail it.

**Total deviations:** 0 auto-fixed. **Impact:** none.

## Issues Encountered
- Omitting `alsoBlock` from the request body returns 400 ("Cannot map null into type boolean"): Jackson 3 here rejects a missing primitive despite the Kotlin default. `ReportRequest` behaves identically, and the plan asked for the same style, so `PhotoReportRequest` was kept consistent and tests send `alsoBlock` explicitly. This is a pre-existing project-wide behaviour, not changed here; making the field default for clients that omit it is a possible follow-up for both report endpoints.
- Gradle runs longer than 180 s are backgrounded by the tool; verification used log files and wait loops. No product impact.

## Known Stubs

None.

## Threat Flags

None. The new route is covered by the plan threat model (T-22-10 parity test, T-22-11 spoofed field test, T-22-12 shared-bucket test); T-22-13 (unescaped details in the operator email) is unchanged because the new lines hold only an enum value and a UUID; `build.gradle.kts` is unchanged (T-22-SC).

## Verification

- Task 1: `PhotoReportEndpointIntegrationTest`, `ReportEndpointIntegrationTest`, `ReportServiceIntegrationTest`, `ReportNotificationIntegrationTest`: green; acceptance greps met (`fun reportPhoto` 1, `reporterBuckets` 2, `findActiveOwnerId` 1 per repository, no reported-user field, `photoType: String? = null` 1).
- Task 2: `PhotoReportEndpointIntegrationTest` (7), `PhotoReportGuardIntegrationTest` (6), `SanctionRouteSweepIntegrationTest` (6): green; greps for 429, `RecordApplicationEvents` and `seedCatPhoto` all at least 1.
- Task 3: `PhotoReportEmailRendererTest` (4) and `ReportNotificationIntegrationTest`: green; `photoType` appears 4 times in the renderer.
- Wave check `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"`: BUILD SUCCESSFUL in 25m 18s; `git diff --exit-code -- build.gradle.kts` empty.

## Next Phase Readiness

Photo reports now exist in `reports` with `photo_type` and `photo_id` and a derived `reported_id`, so plan 04 can group them under the owner in the admin queue and the resolve outcome `PHOTO_REMOVED` has real rows to point at. `docs/openapi.yaml` does not yet list `POST /api/reports/photos` (nor the claim, release and takeover routes from earlier plans), and the `ADMIN_ROUTES` set in `AdminDocsConsistencyTest` is unchanged; both belong to the docs plan of this phase, outside this plan's declared files.

## Self-Check: PASSED

- Created files exist on disk: PhotoReportRequest.kt and the three test classes (compiled and run by the test runs above).
- Commits `bd71b6b`, `1fa7fd5`, `b546473` are ancestors of HEAD; `commits: 3` measured from the persisted ledger (`7495fca..b546473`).
