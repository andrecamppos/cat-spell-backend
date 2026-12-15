---
phase: 22-reports-triage
plan: 02
subsystem: api
tags: [postgres, jpa, spring-boot, admin, moderation, concurrency, config]

requires:
  - phase: 22-reports-triage
    provides: V30 schema, atomic claim, ReportTriageService, ReportTriageTestSupport (plan 01)
provides:
  - POST /api/admin/reports/{id}/release (claimer returns IN_REVIEW to OPEN, audited)
  - POST /api/admin/reports/{id}/takeover (any admin takes a claim at least the TTL old, audited)
  - ReportClaimPolicy with app.report.claim-ttl-minutes (default 240, fail-fast when not positive)
  - error codes REPORT_NOT_CLAIMED_BY_YOU, REPORT_NOT_IN_REVIEW, REPORT_CLAIM_NOT_STALE
affects: [22-03, 22-04, 22-05, 22-06]

actuals:
  tokens: 17000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Conditional @Modifying UPDATE whose predicate carries the caller's admin id (release) or the clock-derived stale cutoff (takeover)"
    - "Failed-UPDATE diagnosis by a follow-up status read: null is 404, wrong status is one 409 code, right status is the other"
    - "TTL read with an inline @Value default in a dedicated fail-fast component, because the test application.yml shadows main"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/report/ReportClaimPolicy.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportReleaseIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportTakeoverIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportClaimPolicyTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportClaimLifecycleRaceIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/moderation/model/ReportRepository.kt
    - src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt
    - src/main/kotlin/com/catspell/api/admin/report/AdminReportController.kt
    - src/main/resources/application.yml
    - docs/CONFIGURATION.md
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt

key-decisions:
  - "The takeover cutoff is staleCutoff(clock.instant()) from the injected Clock; stale means claimed_at <= now - TTL, so a claim exactly TTL old is taken over"
  - "The holder may take over its own stale claim (refreshes claimed_at, audited); asserted in a test so it is deliberate"
  - "Release and takeover audit details name only the reported user id, never a previous claimer or a reporter"
  - "A short Reports triage subsection was added to docs/CONFIGURATION.md so the TTL table row has a real anchor to point at"

patterns-established:
  - "Stale boundary tests seed claimed_at relative to the fixed clock anchor instead of advancing the clock four hours, which would also expire the admin access tokens"

requirements-completed: [RPT-02]

coverage:
  - id: D1
    description: "The claimer releases a report: IN_REVIEW to OPEN, claim columns cleared, one REPORT_RELEASED audit row with reason; the other admin can then claim it"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportReleaseIntegrationTest#the claimer releases a report to OPEN and one audit row commits with it; #after a release the other admin can claim the same report"
        status: pass
    human_judgment: false
  - id: D2
    description: "Release by another admin, of an OPEN or RESOLVED report, unknown id, bad reason, bad id and missing token are all refused without change or audit row"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportReleaseIntegrationTest (7 tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Takeover boundary is exact under the injected clock: TTL minus one second is 409 REPORT_CLAIM_NOT_STALE, exactly TTL is taken over with claimed_at equal to the clock and one REPORT_TAKEN_OVER row"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportTakeoverIntegrationTest#a claim exactly one TTL old is taken over and one second younger is refused"
        status: pass
    human_judgment: false
  - id: D4
    description: "Takeover refusals: not IN_REVIEW is REPORT_NOT_IN_REVIEW, second takeover is not stale, previous holder cannot release, unknown id 404, reason 400, 401; holder self-takeover refreshes claimed_at"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportTakeoverIntegrationTest (7 tests)"
        status: pass
    human_judgment: false
  - id: D5
    description: "A non-positive claim TTL is refused at construction without echoing the value; the default cutoff is exactly 240 minutes before now"
    requirement: RPT-02
    verification:
      - kind: unit
        ref: "ReportClaimPolicyTest (3 tests)"
        status: pass
    human_judgment: false
  - id: D6
    description: "Two concurrent takeovers, and a release racing a takeover, each give exactly one winner, one audit row and a row consistent with the winner (five rounds each)"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportClaimLifecycleRaceIntegrationTest (2 tests)"
        status: pass
    human_judgment: false
  - id: D7
    description: "Release and takeover appear in the audit coverage table: one row per call with action, actor, reason and target; reason 400 leaves nothing"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "AdminAuditIntegrationTest (6 tests); AdminDocsConsistencyTest (10 tests)"
        status: pass
    human_judgment: false

duration: 75min
completed: 2026-12-15
status: complete
commits: 3
plan_head_before: cd97d0808e1c288c5d2998adc00875aaeb8ed80f
plan_head_after: 6df5ebcfa4c9b173cbeaef682d05f786ba97f3fb
---

# Phase 22 Plan 02: Report Claim Lifecycle Summary

**The claimer can release a report back to OPEN and any admin can take over a claim at least the configured TTL old (`app.report.claim-ttl-minutes`, default 240, startup fails if not positive), each race-safe through a conditional UPDATE and each audited with a mandatory reason.**

## Performance

- **Duration:** about 75 min (most of it Gradle test runs, including the final wave check)
- **Tasks:** 3
- **Files modified:** 11 (5 created, 6 modified)

## Accomplishments
- `ReportRepository.release` (predicate includes the caller's admin id), `takeover` (IN_REVIEW and `claimed_at <= cutoff`) and `findStatusById`; the row count decides every winner.
- `ReportTriageService.release` and `takeOver`; a refused or losing call throws before the audit write, so it leaves no row. `rejectUnchanged` now takes the 409 code and message.
- `ReportClaimPolicy`: fail-fast TTL with a fixed message that never echoes the value; the cutoff is computed from the injected clock only.
- Two controller routes sharing the claim request and response types; `REPORT_CLAIM_TTL_MINUTES` documented with a new Reports triage section in `docs/CONFIGURATION.md`.
- Both routes added to the `AdminAuditIntegrationTest` coverage table with a fresh seeded report per prepare call.
- Five-round race tests for takeover versus takeover and release versus takeover.

## Task Commits

1. **Task 1: Tracer - claimer releases a report back to OPEN** - `8e9c0b2` (feat)
2. **Task 2: Takeover of a stale claim with a configured TTL** - `eb0418f` (feat)
3. **Task 3: Concurrent takeover and release-versus-takeover races** - `6df5ebc` (test)

**Plan metadata:** committed separately after this file (docs: complete plan).

## Decisions Made
See `key-decisions` above. The three flagged assumptions of the plan (inline TTL default, holder self-takeover allowed, no previous claimer in audit details) were implemented as written.

## Deviations from Plan

None - plan executed exactly as written.

Two in-flight corrections that are not deviations: a stray `post(` call left after a rename in the release test and a `String?` list in the race test were fixed before their commits. In the takeover test the plan said to advance the clock to TTL minus one second; the test instead seeds `claimed_at` that far before the clock anchor and advances the clock only the final second, because moving the clock four hours would also expire the admin access tokens. The boundary asserted is identical.

**Total deviations:** 0 auto-fixed. **Impact:** none.

## Issues Encountered
- Gradle runs longer than 180 s are backgrounded by the tool; verification used log files and wait loops. No product impact.
- The `docs/CONFIGURATION.md` row had to point at a "Reports triage" section that did not exist yet, so a short section was added (docs only).

## Known Stubs

None.

## Threat Flags

None. The two new routes are covered by the plan threat model (T-22-06, T-22-07, T-22-08, T-22-09); `build.gradle.kts` is unchanged (T-22-SC).

## Verification

- Task 1: `ReportReleaseIntegrationTest` (7), `AdminAuditIntegrationTest` (6): green.
- Task 2: `ReportTakeoverIntegrationTest` (7), `ReportClaimPolicyTest` (3), `AdminAuditIntegrationTest` (6), `AdminDocsConsistencyTest` (10): green.
- Task 3: `ReportClaimLifecycleRaceIntegrationTest` (2, five rounds each): green.
- Wave check `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"` and `git diff --exit-code -- build.gradle.kts`: both pass (BUILD SUCCESSFUL in 25m 43s; build.gradle.kts diff empty).
- Acceptance greps met: `claim-ttl-minutes` 1 in main `application.yml` and 0 in the test one, `staleCutoff` in the service, no `Instant.now` in service or policy, `repeat(5)` twice in the race test.

## Next Phase Readiness

Plans 22-03 to 22-06 can add resolve, dismiss, bulk and reveal to `ReportTriageService` and `AdminReportController`; the service constructor already holds `ReportClaimPolicy`. `docs/openapi.yaml` and the `ADMIN_ROUTES` set in `AdminDocsConsistencyTest` still list neither the claim, release nor takeover route; the docs plan of this phase owns that.

## Self-Check: PASSED

- Created files exist on disk: ReportClaimPolicy.kt and the four new test classes (verified by the test runs that executed them).
- Commits `8e9c0b2`, `eb0418f`, `6df5ebc` are ancestors of HEAD; `commits: 3` measured from the persisted ledger.
