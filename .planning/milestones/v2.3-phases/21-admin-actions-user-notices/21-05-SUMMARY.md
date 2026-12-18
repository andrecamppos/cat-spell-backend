---
phase: 21-admin-actions-user-notices
plan: 05
subsystem: moderation
tags: [spring-boot, kotlin, s3, minio, quarantine, scheduler, photo-removal]

requires:
  - phase: 21-admin-actions-user-notices
    provides: photo removal columns and soft removal (plan 04), AdminModerationActions wrapper and ModerationTestSupport, async after-commit listener pattern (plan 02)
provides:
  - "PhotoQuarantineService: copy every key to a private quarantine bucket, delete public keys only after all copies, mark DONE last; idempotent and fail-safe"
  - "Async AFTER_COMMIT PhotoQuarantineListener fed by PhotoQuarantineRequestedEvent from AdminModerationActions.removePhoto"
  - "PhotoQuarantineSweeper: retries PENDING rows older than 120 s, 50 per photo type, Clock-based"
  - "markQuarantineDone and findQuarantinePending on UserPhotoRepository and CatPhotoRepository"
  - "storage.s3.quarantine-bucket (S3_QUARANTINE_BUCKET) with fail-fast validation, bucket created at startup with no policy or ACL"
  - "Best-effort quarantine of REMOVED/PENDING cat photos inside deleteCatProfile"
  - "QuarantineTestSupport and seeded REMOVED rows in ModerationTestSupport for plan 06"
affects: [21-06, 22-reports-queue]

actuals:
  tokens: 19400
  tasks: 3
  commits: 3
plan_head_before: fed5291a8eeafee0ad1ad60d259b133cfda91e09
plan_head_after: 7fabf5e24600a0d19660590bb1b4f1e4f58e3271

tech-stack:
  added: []
  patterns:
    - "Copy all, delete only after every copy, mark last: PENDING stays until the final conditional update, so any crash leaves a state the sweeper finishes"
    - "Only a NoSuchKey answer for the source key is tolerated; a missing quarantine bucket (NoSuchBucket) propagates so public objects stay"
    - "Quarantine-path logs carry photo kind and id only; no key, reason or exception message is ever read"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/moderation/event/PhotoQuarantineEvents.kt
    - src/main/kotlin/com/catspell/api/moderation/event/PhotoQuarantineListener.kt
    - src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt
    - src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/QuarantineTestSupport.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoQuarantineIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineSweeperIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineServiceConfigTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/CatProfileDeleteQuarantineIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt
    - src/main/resources/application.yml
    - src/test/resources/application.yml
    - .env.example
    - docs/CONFIGURATION.md
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationTestSupport.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoRemovalIntegrationTest.kt

key-decisions:
  - "Source not-found is detected by exception type or by HTTP 404 plus error code NoSuchKey, never by 404 alone, so a missing quarantine bucket is never mistaken for a missing source"
  - "A key absent from both buckets is logged by photo id and the row still finishes DONE; transient storage errors still propagate"
  - "The sweeper takes one oldest-first page per photo type per run; rows that keep failing are retried first, which the runbook documents"
  - "Added PHOTO_QUARANTINE_SWEEP_INTERVAL_MS as the env binding of app.photos.quarantine-sweep-interval-ms (the plan named the property only); test value is 86400000 so no background run races a test"

patterns-established:
  - "Plan 06 can seed REMOVED rows with removedAt, quarantineState and withMediumKey through ModerationTestSupport and read buckets through QuarantineTestSupport"

requirements-completed: [ADM-04]

coverage:
  - id: D1
    description: "After a removal commits, the original, thumbnail and medium objects are byte-identical in the private quarantine bucket, gone from the public bucket, the row keeps its keys and is DONE; anonymous GET on quarantined keys, on the old public keys and on the quarantine listing is not 200, while a control photo's public key is 200"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/AdminPhotoQuarantineIntegrationTest.kt#tracer - a removed photo moves byte for byte into the private quarantine bucket"
        status: pass
    human_judgment: false
  - id: D2
    description: "A failed copy (quarantine bucket missing) leaves public objects untouched and the row PENDING with the removal request unaffected; the sweeper finishes it later; repeated sweeps and re-runs on DONE rows do nothing"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineSweeperIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "Sweeper completes partial states, handles null medium key and keys missing everywhere, honours the 120 s grace and its exact boundary, orders by removal instant then id, batches 50 per type, and survives two concurrent callers"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineSweeperIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Startup refuses a blank or public-equal quarantine bucket without echoing values; the bucket is created with one plain request and no policy or ACL; no delete is issued before every copy returned"
    requirement: ADM-04
    verification:
      - kind: unit
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/PhotoQuarantineServiceConfigTest.kt"
        status: pass
    human_judgment: false
  - id: D5
    description: "Deleting a cat quarantines its REMOVED/PENDING photos first, never blocks on quarantine failure, and leaves ACTIVE-only cats exactly as before"
    requirement: ADM-04
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/CatProfileDeleteQuarantineIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D6
    description: "Retention and illegal-content handling of quarantined originals is an explicit open owner decision, documented in CONFIGURATION.md"
    requirement: ADM-04
    verification: []
    human_judgment: true
    rationale: "A legal and operational policy (retention period, purge, child-safety reporting) cannot be asserted by a test; the owner must decide before launch"

duration: 29min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 05: Photo Quarantine Summary

**A removed photo's objects now move, after commit, into a separate private bucket by copy-all-then-delete-then-mark, with a sweeper that finishes whatever a crash or storage outage left half done and a startup guard that keeps the bucket distinct and never public.**

## Performance

- **Duration:** 29 min (11 of them the final wave run)
- **Started:** 2026-12-13T17:37Z
- **Completed:** 2026-12-13T18:06Z
- **Tasks:** 3
- **Files modified:** 19 (9 created)

## Accomplishments
- Tracer: admin removal publishes `PhotoQuarantineRequestedEvent`; the async AFTER_COMMIT listener runs `PhotoQuarantineService.quarantine`, proven against real MinIO with byte comparison and anonymous HTTP checks, including a positive control.
- Failure safety: copies happen for every present key before any public delete; a missing quarantine bucket makes the copy fail, the public objects stay, the row stays PENDING and the removal answers 200. Unit tests prove the ordering with `verifyOrder` and `verify(exactly = 0)`.
- Sweeper (`app.photos.quarantine-sweep-interval-ms`, 120 s grace, 50 per type, injected Clock) with 15 integration tests: outage and retry, three partial states, null medium key, missing-everywhere, exact grace boundary, empty, stable order, batch, concurrency and cat photos.
- Cat profile deletion quarantines REMOVED/PENDING photos first, best effort.
- Docs: `S3_QUARANTINE_BUCKET` and sweeper rows, "Photo quarantine" runbook and a clearly marked open owner decision on retention.

## Task Commits

1. **Task 1: Tracer - removal commits, objects move to the private quarantine bucket** - `1fd0a76` (feat)
2. **Task 2: Expansion - sweeper and failure, partial-state and idempotency proofs** - `d6c8d67` (feat)
3. **Task 3: Expansion - cat delete hook, startup validation test, docs** - `7fabf5e` (feat)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Decisions Made
See `key-decisions` above. The tracer feedback gate ran in end-of-phase mode: the tracer `<verify>` is automated-only, it was re-run (both the new test and plan 04's removal test passed) and expansion continued.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Plan 04 removal test compared a row that the new quarantine now changes**
- **Found during:** Task 1
- **Issue:** `AdminPhotoRemovalIntegrationTest` "already removed photo" compared the whole row before and after a second call. Seeded photos have no objects, so the new after-commit quarantine flips `quarantine_state` PENDING to DONE in between, failing the byte-identical assertion (a race the plan's note about accepting PENDING or DONE did not cover).
- **Fix:** The comparison excludes `quarantine_state`; every other column, including `removed_at`, is still asserted identical.
- **Files modified:** `AdminPhotoRemovalIntegrationTest.kt`
- **Commit:** `1fd0a76`

**2. [Rule 3 - Blocking] Verification named test classes that do not exist**
- **Found during:** Task 3
- **Issue:** `<verify>` runs `--tests "*CatProfileControllerTest"`, which does not exist (Gradle would answer "No tests found").
- **Fix:** Ran the real cat tests `CatProfileIntegrationTest` and `CatCascadeDeleteIntegrationTest` alongside the plan's other classes; all pass. The wave run also covers every `cat.*` test.
- **Files modified:** none
- **Commit:** n/a

**3. [Rule 2 - Missing critical] Environment binding for the sweeper interval**
- **Found during:** Task 1 (config)
- **Issue:** The plan defined only the property `app.photos.quarantine-sweep-interval-ms`; operators of the other env-driven settings expect an env variable.
- **Fix:** Main `application.yml` binds it to `PHOTO_QUARANTINE_SWEEP_INTERVAL_MS` (default 300000); documented in the variable table.
- **Files modified:** `src/main/resources/application.yml`, `docs/CONFIGURATION.md`
- **Commit:** `1fd0a76`, `7fabf5e`

**Total deviations:** 3 (1 bug in a prior plan's test, 1 blocking verification naming, 1 small config addition). **Impact:** none on production behavior.

## Issues Encountered
- Wave run `com.catspell.api.moderation.*` + `cat.*` + `profile.*` finished BUILD SUCCESSFUL in 11 minutes: 386 tests (counted from the XML reports), 0 skipped, 0 failures, 0 errors.
- `git diff --exit-code -- build.gradle.kts` is clean (no dependency added).
- Known limit: the sweeper takes the oldest 50 PENDING rows per type each run, so 50 or more permanently failing rows would starve newer ones. Documented in the runbook; not expected before storage monitoring exists.

## Known Stubs

None.

## Threat Flags

None. T-21-22 and T-21-24 are covered by the tracer and sweeper integration tests (anonymous checks with a positive control, outage keeps public objects); T-21-23 by the unit test (no policy, no ACL, fail-fast name checks), the anonymous GET tests and the grep gate; T-21-25 by batch, grace and Clock tests; T-21-26 by the `.message` grep gate and id-only logs. T-21-27 stays accepted and flagged to the owner.

## User Setup Required
For real deployments: set `S3_QUARANTINE_BUCKET` to a bucket distinct from `S3_BUCKET`, keep Block Public Access (or the equivalent) enabled on it and use credentials not shared with any client. The retention and illegal-content policy for quarantined originals must be decided before launch (see Photo quarantine in `docs/CONFIGURATION.md`).

## Next Phase Readiness
- Plan 06 (read paths) can rely on removed photos being physically gone from the public bucket once DONE; it must still hide `status = 'REMOVED'` on every read path because quarantine is asynchronous.
- `ModerationTestSupport.seedUserPhoto` and `seedCatPhoto` accept `removedAt`, `quarantineState` and `withMediumKey`; the async quarantine can flip `quarantine_state` of a removed photo, so tests comparing whole rows should exclude that column.

## Self-Check: PASSED

All created and modified files exist; commits 1fd0a76, d6c8d67 and 7fabf5e are on the branch (`git rev-list --count` from the recorded base is 3); all task acceptance criteria and the plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
