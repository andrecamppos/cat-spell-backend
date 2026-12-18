---
phase: 22-reports-triage
plan: 04
subsystem: api
tags: [postgres, native-sql, keyset-pagination, admin, moderation, jpa, spring-boot]

requires:
  - phase: 22-reports-triage
    provides: ReportGroupSql constant grouped-queue SQL, V30 schema, ReportTriageTestSupport, ReportStatus
  - phase: 19-admin-identity-audit
    provides: admin JWT chain, AdminTestSupport, AuditCursor canonical re-encode pattern
  - phase: 20-sanction-enforcement
    provides: InteractionPolicy.restrictedAmong
provides:
  - GET /api/admin/reports/groups (grouped queue, status filter, keyset paging)
  - GET /api/admin/reports/groups/{reportedUserId} (per-user report list, status filter, keyset paging)
  - ReportQueueQueryService (read-only), ReportGroupCursor and ReportDetailCursor codecs
affects: [22-05, 22-06, 23-photo-review-queue]

actuals:
  tokens: 47000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Native grouped aggregate chosen from four constant SQL variants, all values bound; page rows enriched with one query per kind (category counts, display names, restricted set)"
    - "Versioned keyset cursors with canonical re-encode comparison and a fixed error message; epoch micros computed from epochSecond/nano because ChronoUnit.MICROS.between overflows for the year-9999 sort sentinel"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/report/ReportQueueDtos.kt
    - src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt
    - src/main/kotlin/com/catspell/api/admin/report/AdminReportQueueController.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportGroupListIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportUserDetailIntegrationTest.kt
  modified: []

key-decisions:
  - "Group cursor encodes the exact sort key of the last row (open count, sort_at incl. the far-future sentinel, user id) so groups with no OPEN report page correctly"
  - "Epoch micros are computed with multiplyExact/addExact on epochSecond and nano, not ChronoUnit.MICROS.between, which overflows for the 9999-12-31 sentinel"
  - "Detail and group inputs are validated (status, cursor) before the user existence check, so a bad request never reaches the database"
  - "Display names and category counts are fetched with one query each per page; restricted comes from the cached InteractionPolicy.restrictedAmong"

patterns-established:
  - "Admin read endpoints: limit clamp 1..200, size-plus-one fetch, nextCursor null on the last page, 400 messages that never echo input"

requirements-completed: [ADM-03]

coverage:
  - id: D1
    description: "Grouped queue ordered by open count desc, oldest open asc, user id, paged by keyset through ties with no gap or duplicate"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportGroupListIntegrationTest#limit 2 paging visits every group exactly once through ties and ends with a null cursor"
        status: pass
    human_judgment: false
  - id: D2
    description: "Group rows carry real per-status counts, latest and oldest-open times, distinct-reporter count, category counts, display name and restricted flag"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportGroupListIntegrationTest (aggregates, categoryCounts, displayName, restricted tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Status filter keeps groups with at least one report in that status while aggregates still cover every report; unknown, wrong-case and empty status are a fixed 400"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportGroupListIntegrationTest#each status filter keeps exactly the groups with a report in that status and the counts still cover every report"
        status: pass
    human_judgment: false
  - id: D4
    description: "limit clamped to 1..200; forged, tampered or non-canonical cursors are a fixed 400 that never echoes the input"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportGroupListIntegrationTest and ReportUserDetailIntegrationTest cursor and limit tests"
        status: pass
    human_judgment: false
  - id: D5
    description: "Per-user detail list newest first with id tie-break, status filter, photo reports with lowercase photo type and id, outcome fields, 404 for unknown user"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportUserDetailIntegrationTest (12 tests)"
        status: pass
    human_judgment: false
  - id: D6
    description: "No list or detail body contains any reporter id, email or display name; only the distinct-reporter count exists"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportGroupListIntegrationTest#no body contains the reporter id or email; ReportUserDetailIntegrationTest#no body contains the reporter id, email or display name"
        status: pass
    human_judgment: false

duration: 39min
completed: 2026-12-15
status: complete
commits: 3
plan_head_before: e162c3531ac63c024eb5c3c8869286f05f595170
plan_head_after: 0e6b1b5cea8d87230b72b13c8ed77ca77aca30ce
---

# Phase 22 Plan 04: Report Queue Read Path Summary

**Admins get a grouped, status-filterable report queue (open count desc, oldest open asc, user id) and a per-user detail list, both paged by canonical keyset cursors over constant bound-parameter SQL, with no reporter field on any response type.**

## Performance

- **Duration:** 39 min (26 min of it the final wave check over every moderation and admin test)
- **Started:** 2026-12-15T15:38:38Z
- **Completed:** 2026-12-15T16:17:09Z
- **Tasks:** 3
- **Files modified:** 5 (all created)

## Accomplishments
- `GET /api/admin/reports/groups`: one row per reported user with per-status counts, latest report time, oldest open time, category counts, distinct-reporter count, display name (null without a profile) and the restricted flag; ordered by `ReportGroupSql` and paged through ties on open count and oldest-open time without gap or duplicate.
- Status filter keeps groups with at least one report in the status while every aggregate still covers all reports; unknown, wrong-case, padded and empty status are a fixed-message 400.
- `GET /api/admin/reports/groups/{reportedUserId}`: that user's reports newest first with report id as tie-break, optional status filter, photo reports with `photoType` `user` or `cat` and the photo id, claim and resolution fields; known user without reports is an empty page, unknown user 404.
- Both cursors (`v1:<openCount>:<sortAtMicros>:<userId>` and `v1:<createdAtMicros>:<reportId>`) are base64url without padding with a canonical re-encode check; padding, leading zeros, plus or minus signs, upper-case ids, extra or missing parts and truncation are all a 400 that never echoes the input.
- 27 new integration tests (15 list, 12 detail); the plan wave check (`com.catspell.api.moderation.*` and `com.catspell.api.admin.*`) is green and `build.gradle.kts` is unchanged.

## Task Commits

1. **Task 1: Tracer - admin lists the grouped queue and pages by keyset** - `ed81716` (feat)
2. **Task 2: Status filter, input validation, category counts, user summary** - `7ffb031` (feat)
3. **Task 3: Per-user report detail with keyset paging** - `0e6b1b5` (feat)

**Plan metadata:** committed separately after this file (docs: complete plan).

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/admin/report/ReportQueueDtos.kt` - group and detail responses, pages, both cursor codecs
- `src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt` - read-only grouped list, per-page enrichment, per-user detail
- `src/main/kotlin/com/catspell/api/admin/report/AdminReportQueueController.kt` - the two GET routes
- `src/test/kotlin/com/catspell/api/moderation/triage/ReportGroupListIntegrationTest.kt`, `ReportUserDetailIntegrationTest.kt`

## Decisions Made
See `key-decisions` above. The grouped path reuses `ReportGroupSql` unchanged; the detail path builds JPQL only from constant fragments (`DETAIL_STATUS_FRAGMENT`, `DETAIL_CURSOR_FRAGMENT`, `DETAIL_ORDER`) selected by two booleans.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Cursor encode overflowed for groups with no OPEN report**
- **Found during:** Task 1 (first test run, HTTP 500 on page two)
- **Issue:** `ChronoUnit.MICROS.between(Instant.EPOCH, sortAt)` goes through nanoseconds and throws `ArithmeticException: long overflow` for the year-9999 sort sentinel.
- **Fix:** epoch micros computed from `epochSecond` and `nano` with `multiplyExact`/`addExact`; decode uses `Instant.ofEpochSecond`. Shared by both cursor codecs.
- **Files modified:** `ReportQueueDtos.kt`
- **Verification:** `ReportGroupListIntegrationTest` paging tests green (they traverse the sentinel groups)
- **Commit:** `ed81716`

**Total deviations:** 1 auto-fixed (1 bug). **Impact:** none on scope; the bug was caught by the tracer's own paging test before commit.

## Issues Encountered
- Test compile slips fixed before the first commit (`JsonNode` is iterable, so `+=` and `.map` on it needed `add` and `toList()`). No product impact.

## Known Stubs

None. Every response field is wired to a query result.

## Threat Flags

None. Only the two read-only GET routes are new, covered by T-22-14 to T-22-17 (constant SQL with bound parameters, no reporter property, canonical cursors, clamped limit). T-22-18 (reporter free text in `details`) is the accepted residual. `build.gradle.kts` unchanged (T-22-SC).

## Verification

- Task 1: `ReportGroupListIntegrationTest` green; greps: reporter-field 0, `ReportGroupSql` 3, `coerceIn` 1, interpolation 0.
- Task 2: `ReportGroupListIntegrationTest` (15 tests) green; `Unknown 'status' value`, `CATEGORY_COUNTS`, `restrictedAmong` each 1; reporter-field grep 0.
- Task 3: `ReportUserDetailIntegrationTest` (12) and `ReportGroupListIntegrationTest` (15) green; `fun listUserReports` 1, `object ReportDetailCursor` 1, reporter-field grep 0.
- Plan wave check: `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"` BUILD SUCCESSFUL (25m 54s); `git diff --exit-code -- build.gradle.kts` exits 0.

## Next Phase Readiness

Ready for 22-05 and 22-06. `docs/openapi.yaml` and the `ADMIN_ROUTES` set in `AdminDocsConsistencyTest` still do not list the claim, release, takeover or the two new GET routes; the docs plan of this phase owns adding them (the docs test passes because the routes are in neither list).

## Self-Check: PASSED

- Created files exist on disk (the three `admin/report` classes and both test classes verified).
- Commits `ed81716`, `7ffb031`, `0e6b1b5` are ancestors of HEAD.
