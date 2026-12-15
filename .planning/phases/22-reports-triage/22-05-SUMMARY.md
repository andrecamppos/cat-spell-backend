---
phase: 22-reports-triage
plan: 05
subsystem: api
tags: [postgres, pessimistic-lock, admin, moderation, audit, jpa, spring-boot]

requires:
  - phase: 22-reports-triage
    provides: V30 schema (status, claim, outcome columns), claim/release/takeover, ReportTriageService, ReportTriageTestSupport
  - phase: 21-admin-actions-user-notices
    provides: AdminModerationActions warn/suspend/ban with optional reportId in the domain services, user_warnings.report_id
  - phase: 19-admin-identity-audit
    provides: AdminAuditService MANDATORY-propagation writer, AdminAuditIntegrationTest coverage table
provides:
  - POST /api/admin/reports/{id}/resolve, /{id}/dismiss and /bulk-resolve (record-only, audited, race-safe)
  - ReportRepository.findAllByIdForUpdate (ascending-id pessimistic lock)
  - ReportOutcomeRefValidator (outcome reference rules against warnings, sanctions and photos)
  - Optional validated reportId on the warn, suspend and ban admin requests
affects: [22-06, 23-photo-review-queue]

actuals:
  tokens: 20000
  tasks: 3
  commits: 3

plan_head_before: f63fa4725ba75ad5c7717bfa52acca0762a07360
plan_head_after: 59756cb1bb940e66314e455127e01662a522921b

tech-stack:
  added: []
  patterns:
    - "One locked resolve path shared by single and bulk: lock rows in ascending id order, validate every row and reference, then mutate and audit, so any failure changes nothing"
    - "Optional record-only link on audited actions: validated before any write and appended to audit details only when present"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/report/ReportOutcomeRefValidator.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportResolveIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportBulkResolveIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportOutcomeLinkIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/moderation/model/ReportRepository.kt
    - src/main/kotlin/com/catspell/api/admin/report/ReportTriageDtos.kt
    - src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt
    - src/main/kotlin/com/catspell/api/admin/report/AdminReportController.kt
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
    - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt

key-decisions:
  - "Resolve, dismiss and bulk share one private resolveAll: reference-allowed check, ascending-id FOR UPDATE, claimer and status check on the locked entities, reference match for every row, and only then the writes"
  - "Unknown ids in bulk are the same 409 REPORT_NOT_RESOLVABLE as foreign or not-in-review ids; a single unknown id is 404. The bulk message lists at most 20 of the caller's own ids; the single message is fixed"
  - "A WARNED reference need not carry this report's id; it only has to be a warning of the reported user, so one reference can serve several reports of one user"
  - "PHOTO_REMOVED references must be a REMOVED user photo or cat photo owned by the reported user and, for a photo report, the report's own photo; a missing reference is allowed"
  - "A ban with reportId on an already banned user returns applied=false and links nothing"

patterns-established:
  - "Triage code reads warnings, sanctions and photos through repositories only and never calls the Phase 21 action services"

requirements-completed: [RPT-02, RPT-03]

coverage:
  - id: D1
    description: "The claiming admin resolves a report with a recorded outcome; claim history preserved; one REPORT_RESOLVED audit row; other admins, OPEN, RESOLVED and released reports are 409 with nothing written"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportResolveIntegrationTest#the claimer resolves a report and one REPORT_RESOLVED audit row commits with it"
        status: pass
      - kind: integration
        ref: "ReportResolveIntegrationTest#an OPEN report an other-admin claim a released report and a resolved report are 409 REPORT_NOT_RESOLVABLE"
        status: pass
    human_judgment: false
  - id: D2
    description: "Dismiss is RESOLVED with outcome DISMISSED and writes REPORT_DISMISSED; no fourth status"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportResolveIntegrationTest#dismiss ends RESOLVED with outcome DISMISSED and writes one REPORT_DISMISSED row"
        status: pass
    human_judgment: false
  - id: D3
    description: "Bulk resolve of 1 to 100 reports is all-or-nothing with one audit row per report; opposite-order overlapping bulks and resolve versus takeover leave exactly one winner"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportBulkResolveIntegrationTest#overlapping bulks with ids in opposite order never deadlock and exactly one wins"
        status: pass
      - kind: integration
        ref: "ReportBulkResolveIntegrationTest#any open unknown or foreign-claimed id fails the whole call and resolves nothing"
        status: pass
    human_judgment: false
  - id: D4
    description: "Outcome references are validated against real warnings, sanctions and photos; warn, suspend and ban carry a validated optional reportId"
    requirement: RPT-02
    verification:
      - kind: integration
        ref: "ReportOutcomeLinkIntegrationTest#PHOTO_REMOVED accepts a REMOVED photo of the reported user or their cat and refuses everything else"
        status: pass
      - kind: integration
        ref: "ReportOutcomeLinkIntegrationTest#an unknown report a report about another user and a non-UUID reportId are refused with nothing written"
        status: pass
    human_judgment: false
  - id: D5
    description: "No resolve, dismiss or bulk response, error body or audit row names the reporter"
    requirement: RPT-03
    verification:
      - kind: integration
        ref: "ReportResolveIntegrationTest#no resolve body conflict body or audit column contains the reporter id or email"
        status: pass
      - kind: integration
        ref: "ReportBulkResolveIntegrationTest#no bulk body error body or audit column contains the reporter id or email"
        status: pass
    human_judgment: false

duration: 40min
completed: 2026-12-15
status: complete
---

# Phase 22 Plan 05: Resolve, Dismiss and Bulk Resolve Summary

**Record-only report resolution: the claiming admin resolves, dismisses or bulk-closes (up to 100, all-or-nothing, ascending-id locks) reports with a validated outcome reference and one audit row per report, and warn, suspend and ban can link back to the report they answer.**

## Performance

- **Duration:** about 40 min of work, plus a 23 min wave check
- **Tasks:** 3 (1 tracer, 2 expansion)
- **Files:** 12 changed (4 created, 8 modified)

## Accomplishments

- Tracer: `POST /api/admin/reports/{id}/resolve` with `findAllByIdForUpdate` and `ReportOutcomeRefValidator`; the report ends RESOLVED with outcome, optional reference, trimmed reason, resolver and clock time, claim columns kept as history, and one `REPORT_RESOLVED` audit row in the same transaction.
- Dismiss and bulk: `/{id}/dismiss` is resolve with outcome DISMISSED (`REPORT_DISMISSED`); `/bulk-resolve` takes 1 to 100 distinct ids, rejects nulls, duplicates and oversize lists before any lock, validates every row before the first write and answers 409 `REPORT_NOT_RESOLVABLE` for the whole call on any unknown, not-in-review or foreign-claimed id.
- Race safety: five-round service-level races prove opposite-order overlapping bulks never deadlock (one winner, one conflict, one audit row per report) and a resolve racing a takeover of a stale claim leaves one winner and a consistent row.
- Link plumbing: optional `reportId` on warn, suspend and ban, validated (404 unknown, 400 report about another user) before any write, stored in `user_warnings.report_id` and `user_sanctions.report_id`, and appended to audit details only when present.
- The three new routes are in the `AdminAuditIntegrationTest` coverage table (one row per call and reason 400 hold).

## Task Commits

1. **Task 1: Tracer - claiming admin resolves one report** - `975581b` (feat)
2. **Task 2: Dismiss, bulk resolve and race safety** - `30ad23b` (feat)
3. **Task 3: Link warn, suspend and ban to the report; outcome reference matrix** - `59756cb` (feat)

## Verification

- `./gradlew test --tests "*ReportResolveIntegrationTest" --tests "*AdminAuditIntegrationTest"`: pass (13 and 6 tests after Task 2).
- `./gradlew test --tests "*ReportBulkResolveIntegrationTest"`: pass (9 tests).
- `./gradlew test --tests "*ReportOutcomeLinkIntegrationTest" --tests "*AdminWarnIntegrationTest" --tests "*AdminSanctionActionsIntegrationTest" --tests "*AdminAuditIntegrationTest"`: pass (10, 9, 16, 6).
- Wave check `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"`: BUILD SUCCESSFUL (includes unchanged Phase 21 tests).
- Grep gates: no `WarningService|SanctionService|PhotoRemovalService`, no `reporterId|.reporter`, no `Instant.now` in the triage code; `git diff -- build.gradle.kts` empty.

## Deviations from Plan

None - plan executed exactly as written. The dismiss test cases of Task 2 were placed in `ReportResolveIntegrationTest` only in the Task 2 commit (the route does not exist in Task 1), as the plan's own task split implies.

## Known Stubs

None.

## Threat Flags

None. The new surface (three admin routes, optional `reportId` on three admin routes) is covered by the plan's threat model (T-22-19 to T-22-23).

## Notes for Later Plans

- `docs/openapi.yaml`, `AdminDocsConsistencyTest.ADMIN_ROUTES` and `docs/CONFIGURATION.md` do not yet document the resolve, dismiss and bulk-resolve routes or the `reportId` field; they were outside this plan's declared files and the docs consistency test still passes. Plan 22-06 or a docs follow-up should add them.
- The reveal (RPT-03) is plan 22-06; this plan only preserves reporter anonymity on every resolve path.

## Self-Check: PASSED

- Created files exist: `ReportOutcomeRefValidator.kt`, `ReportResolveIntegrationTest.kt`, `ReportBulkResolveIntegrationTest.kt`, `ReportOutcomeLinkIntegrationTest.kt`.
- Commits `975581b`, `30ad23b`, `59756cb` are on the branch.
