---
phase: 23-photo-review-queue
plan: 05
subsystem: api
tags: [spring-boot, kotlin, micrometer, actuator, scheduling, postgresql, admin-api]

requires:
  - phase: 23-photo-review-queue
    provides: "Operator-only /actuator/metrics endpoint behind the admin chain (23-01); V31 review-state columns and PENDING_REVIEW entry (23-02); the review queue statements and PhotoReviewQueueQueryService (23-03); approve as the exit path from the queue (23-04)"
provides:
  - "photo.review.queue.depth gauge: four series tagged type (user|cat) and reported (true|false), no other tag"
  - "PhotoReviewQueueDepthJob: cached atomics refreshed by one grouped count query on a fixed delay; a gauge read never queries the database"
  - "PhotoReviewQueueQueryService.depthCounts() and PhotoReviewQueueSql.DEPTH_COUNTS built from the same fragments as the queue, so the gauge and the queue cannot drift"
  - "app.photos.review-queue-refresh-interval-ms (30000) and review-queue-refresh-initial-delay-ms (5000) with PHOTO_REVIEW_QUEUE_REFRESH_* env rows and a Queue depth metric section in docs/CONFIGURATION.md"
affects: []

actuals:
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "A gauge observes atomics held as fields of its owning bean (the registry keeps the observed object weakly); a scheduled job is the only writer and the only database reader"
    - "The metric's count statement reuses the queue's SQL fragments rather than restating the queue predicate"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJob.kt
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueDepthIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/common/scheduling/PhotoReviewQueueDepthJobTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueSql.kt
    - src/main/kotlin/com/catspell/api/admin/photo/PhotoReviewQueueQueryService.kt
    - src/main/resources/application.yml
    - src/test/resources/application.yml
    - docs/CONFIGURATION.md

key-decisions:
  - "D-12: values are cached. The scheduled job runs one grouped query and writes four atomics; reading the gauge or the metrics endpoint never touches the database"
  - "A failed refresh keeps the previous values, never throws out of the scheduled method and logs one fixed message without the exception text; refreshOnce() itself propagates so tests can prove it"
  - "D-13: registered through MeterRegistry only; no metrics registry or exporter dependency was added to the build"
  - "Every instance runs its own job against the shared database, so operators read one instance or take the maximum, never the sum (documented)"
  - "The test profile sets both timing keys to 86400000 so background refreshes never run and tests drive refreshOnce() explicitly"

patterns-established:
  - "Operational metrics that depend on a query are cached by a scheduled job and zero-filled so a series is never absent or NaN once registered"

requirements-completed: [ADM-02]

coverage:
  - id: D1
    description: "An admin reads the cached depth of a reported cat photo through GET /actuator/metrics/photo.review.queue.depth after one refresh"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueDepthIntegrationTest#tracer - an admin reads the cached depth of a reported cat photo after one refresh"
        status: pass
    human_judgment: false
  - id: D2
    description: "Every type and reported combination matches the queue, an empty combination reads 0, the four values sum to the queue size, and a drained queue reads 0 on all four series with the meters still registered"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueDepthIntegrationTest (matrix and drained-queue tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Values are cached: a photo that enters the queue after a refresh is not visible until the next refresh, and the query runs once per refresh and never when a gauge is read"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueDepthIntegrationTest#a photo that enters the queue after a refresh is not visible until the next refresh"
        status: pass
      - kind: unit
        ref: "PhotoReviewQueueDepthJobTest#the query runs once per refresh and never when a gauge is read"
        status: pass
    human_judgment: false
  - id: D4
    description: "Exactly four meters exist with only the type and reported tags; a failing refresh keeps the previous values and refresh never throws"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueDepthIntegrationTest#exactly four meters exist with only the type and reported tags and no other photo review meter"
        status: pass
      - kind: unit
        ref: "PhotoReviewQueueDepthJobTest (registration, zero-reset and failing-refresh tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "The metric is readable by an admin only (anonymous and end-user tokens are refused) and the build declares no metrics exporter besides the actuator starter"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewQueueDepthIntegrationTest (admin-only read and no-exporter build-file tests) and PhotoReviewMetricsSecurityIntegrationTest"
        status: pass
    human_judgment: false
  - id: D6
    description: "Both new keys have environment-variable rows and a Queue depth metric section, including the several-instances rule, in docs/CONFIGURATION.md"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "AdminDocsConsistencyTest (12 tests) and the plan's documentation acceptance greps"
        status: pass
    human_judgment: false

duration: "~10 min of coding (13:40Z to 13:49Z); closeout later the same day"
completed: 2026-12-16
status: complete
plan_head_before: f8a86181e1889e5969319e173d10b7729a185de2
plan_head_after: 64a7d5c9c93974797fb443f5118be6ac5ab588fd
commits: 3
---

# Phase 23 Plan 05: Photo Review Queue Depth Gauge Summary

**A cached `photo.review.queue.depth` gauge, tagged by photo type and whether the photo has open reports, is refreshed by one grouped count query on a fixed delay and is readable only by operators through the admin-secured metrics endpoint.**

## Performance

- **Coding:** three commits between 13:44Z and 13:49Z on 2026-12-16 by the first executor.
- **Closeout:** that executor stopped before writing this SUMMARY or updating STATE.md and ROADMAP.md, so the closeout (re-running the tests, this SUMMARY and the tracking updates) was done by the orchestrator after the code was independently verified. See Issues Encountered.
- **Tasks:** 3
- **Files modified:** 8 (3 created, 5 modified)

## Accomplishments
- `PhotoReviewQueueSql.DEPTH_COUNTS` and `PhotoReviewQueueQueryService.depthCounts()` count the queue grouped by photo type and open-report presence, from the same fragments the queue uses, with zero fill for empty combinations.
- `PhotoReviewQueueDepthJob` registers four gauges (`type` x `reported`, no other tag) over four atomics held as bean fields, refreshes them with `@Scheduled(fixedDelay)` and logs one fixed message on failure while keeping the previous values.
- Timing keys `app.photos.review-queue-refresh-interval-ms` (30000) and `review-queue-refresh-initial-delay-ms` (5000) exist in the main profile; the test profile sets both to 86400000 so tests control refreshes.
- `docs/CONFIGURATION.md` documents the two environment variables, how to read the metric as an operator, the caching lag and the several-instances rule.
- 7 integration tests and 5 unit tests cover the tracer, the type and reported matrix, zero fill, drain, staleness, the four-meter shape, admin-only read and the no-exporter build file.

## Task Commits

1. **Task 1 (tracer): an operator reads the cached depth of a reported cat photo** - `b0450d8`
2. **Task 2: depth matrix, zero fill, drain, staleness and admin-only read on real data** - `2d8ed6e`
3. **Task 3: job unit tests, main-profile keys and operator documentation** - `64a7d5c`

## Files Created/Modified
- Created: `PhotoReviewQueueDepthJob.kt`, `PhotoReviewQueueDepthIntegrationTest.kt`, `PhotoReviewQueueDepthJobTest.kt`.
- Modified: `PhotoReviewQueueSql.kt`, `PhotoReviewQueueQueryService.kt`, `src/main/resources/application.yml`, `src/test/resources/application.yml`, `docs/CONFIGURATION.md`.

## Decisions Made
See `key-decisions` above. The gauge is deliberately a snapshot with up to one refresh interval of lag, which is documented for operators.

## Deviations from Plan
- **Phase gate run in two parts.** The plan's gate says the full `./gradlew test` suite is green. A single `./gradlew test` JVM runs out of memory across all 172 test classes (`java.lang.OutOfMemoryError`, then unrelated waitlist tests fail on bean creation); the repo configures no test heap. The same coverage was verified as two fresh-JVM runs: nine packages not covered by the earlier regressions (waitlist, push, auth, invite, email, discovery, chat, match, age): 60 classes, 382 tests, 0 failures; and the five core packages (admin, moderation, profile, cat, common): 117 classes, 929 tests, 0 failures. Raising the test heap is a separate follow-up and was not changed here.

## Issues Encountered
- The first 23-05 executor stopped while waiting on its own background test run, before reporting. A continuation agent was started while the first was still alive; both ran Gradle against the same project and blocked each other for hours. Both agents were stopped and the stuck processes killed; no source changes were lost (the three task commits were already in git and the working tree had no uncommitted source edits). The tests were then re-run once, alone: the 23-05 and neighbouring tests (45 tests) passed in 2m43s.
- The phase ran sequentially on the primary checkout (one-time, user-confirmed) because the harness refused isolation worktrees for the `c:\` versus `C:/` path spelling.

## Known Stubs
None. The gauge reads 0 on every series until the first refresh after startup (initial delay 5 s), which is documented, not a stub.

## Threat Flags
None beyond the plan's threat model: the metric stays behind the admin chain from 23-01, carries no per-photo, per-user or per-reporter tag, and a gauge read never runs a query.

## User Setup Required
None. Optional: `PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS` and `PHOTO_REVIEW_QUEUE_REFRESH_INITIAL_DELAY_MS` to change the refresh cadence.

## Next Phase Readiness
- Phase 23 plans are all complete; the phase is ready for verification.
- Operators read `GET /actuator/metrics/photo.review.queue.depth` with an admin token, optionally narrowed with `?tag=type:cat&tag=reported:true`.

## Self-Check: PASSED

- Created files exist and are committed: `PhotoReviewQueueDepthJob.kt`, `PhotoReviewQueueDepthIntegrationTest.kt`, `PhotoReviewQueueDepthJobTest.kt`.
- Commits `b0450d8`, `2d8ed6e`, `64a7d5c` are ancestors of HEAD; `commits: 3` measured with `git rev-list --count f8a8618..64a7d5c`.
- No metrics registry dependency in `build.gradle.kts` (grep count 0).
- Tests re-run by the orchestrator in this session, all green: the targeted 45 tests, the nine-package run (382 tests) and the five-package run (929 tests).

---
*Phase: 23-photo-review-queue*
*Completed: 2026-12-16*
