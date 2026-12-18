---
phase: 22-reports-triage
plan: 06
subsystem: api
tags: [admin, moderation, audit, reporter-anonymity, openapi, docs, spring-boot]

requires:
  - phase: 22-reports-triage
    provides: report triage routes (claim, release, takeover, resolve, dismiss, bulk), group and detail queue, photo reports, outcome links
  - phase: 19-admin-identity-audit
    provides: AdminAuditService MANDATORY-propagation writer, AdminAuditIntegrationTest coverage table, admin JWT chain
provides:
  - POST /api/admin/reports/{id}/reveal-reporter (audited per-report reporter lookup, Cache-Control no-store, null for a deleted account)
  - ReporterRevealService as the only reader of the report reporter relation in the admin package
  - End-to-end canary proof that a reporter's identity appears only in the reveal response
  - docs/openapi.yaml, AdminDocsConsistencyTest and docs/CONFIGURATION.md covering everything Phase 22 added
affects: [23-photo-review-queue]

actuals:
  tokens: 32000
  tasks: 3
  commits: 3

plan_head_before: f86acf6eefd126e9d093fc9682609451ac402d74
plan_head_after: 208c72adf81bdb8ca91254a7f151a139c3beac80

tech-stack:
  added: []
  patterns:
    - "Identity-bearing types live in one file and one service: RevealedReporter and RevealReporterResponse are returned only by the audited reveal, and a grep gate keeps every other admin type reporter-free"
    - "Cross-plan canary test: the full body of every admin call plus every admin_audit_log column is scanned for a reporter's id, email and display name"
    - "Docs test enumerates AdminAuditAction against the OpenAPI audit filter enum, so a new audit action cannot ship undocumented"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/report/ReporterRevealDtos.kt
    - src/main/kotlin/com/catspell/api/admin/report/ReporterRevealService.kt
    - src/main/kotlin/com/catspell/api/admin/report/AdminReporterRevealController.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportReporterRevealIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/triage/ReportTriageEndToEndIntegrationTest.kt
  modified:
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
    - docs/openapi.yaml
    - docs/CONFIGURATION.md

key-decisions:
  - "Reveal is allowed for any signed-in admin on a report in any status without a claim: the mandatory reason and one audit row per call already attribute every reveal"
  - "The reveal audit details hold only reporterDeleted=true|false, never an id, email or name; a deleted reporter still writes the row and answers 200 with reporter null"
  - "The reveal lives in its own controller and service so the queue and triage code stay free of any reporter datum"
  - "Docs were consolidated in this final plan, as the plan intended: openapi.yaml, the docs consistency test and the Reports triage section of CONFIGURATION.md"

patterns-established:
  - "Grep gate for anonymity: only ReporterRevealService may reference reporterId or the reporter relation under the admin package"

requirements-completed: [RPT-03, ADM-03, RPT-02, ADM-07]

coverage:
  - id: D1
    description: "An admin reveals one report's reporter with a mandatory reason; the call is audited without identity, uncached, repeats honestly, and a deleted reporter gives a null reporter instead of 404"
    requirement: RPT-03
    verification:
      - kind: integration
        ref: "ReportReporterRevealIntegrationTest#reveal returns the reporter, is uncached and writes one audit row that carries no identity"
        status: pass
      - kind: integration
        ref: "ReportReporterRevealIntegrationTest#a report whose reporter was deleted answers 200 with a null reporter and still writes one audit row"
        status: pass
      - kind: integration
        ref: "ReportReporterRevealIntegrationTest#two reveals of one report write two audit rows"
        status: pass
    human_judgment: false
  - id: D2
    description: "No bulk, per-group or per-user reveal route exists; refusals (unknown report, bad reason, bad id, no token, app-user token) write no audit row"
    requirement: RPT-03
    verification:
      - kind: integration
        ref: "ReportReporterRevealIntegrationTest#there is no bulk per-group or per-user reveal route and a GET never reveals"
        status: pass
      - kind: integration
        ref: "ReportReporterRevealIntegrationTest#a missing null empty blank or oversized reason is a 400 with no audit row and no change"
        status: pass
    human_judgment: false
  - id: D3
    description: "Across the whole workflow (user and photo reports, queue, claim, release, conflicts, warn link, resolve, photo removal, bulk dismiss) the reporter's identity appears only in the reveal response; photo removal does not resolve its report and resolve never creates a warning or sanction"
    requirement: ADM-03
    verification:
      - kind: integration
        ref: "ReportTriageEndToEndIntegrationTest#the whole triage workflow leaves the reporter identity in the reveal response and nowhere else"
        status: pass
    human_judgment: false
  - id: D4
    description: "docs/openapi.yaml documents ten operations, the new schemas, reportId on warn, suspend and ban, six audit actions and the report conflict codes; the docs test lists the nine admin routes and checks the audit filter and reportId link"
    requirement: ADM-07
    verification:
      - kind: integration
        ref: "AdminDocsConsistencyTest#every admin route has an operation and no extra admin route is documented"
        status: pass
      - kind: integration
        ref: "AdminDocsConsistencyTest#the audit action filter lists every audit action"
        status: pass
    human_judgment: false
  - id: D5
    description: "docs/CONFIGURATION.md Reports triage section covers statuses, queue, claim TTL, outcomes, bulk cap, reveal and photo reports"
    requirement: RPT-02
    verification:
      - kind: other
        ref: "grep -c '^### Reports triage' docs/CONFIGURATION.md prints 1; grep -c app.report.claim-ttl-minutes prints 2"
        status: pass
    human_judgment: true
    rationale: "Prose accuracy of the operator guide is not asserted by a test; only the section's presence and the audit action tokens are"

duration: 69min
completed: 2026-12-15
status: complete
---

# Phase 22 Plan 06: Reporter Reveal, End-to-End Proof and Docs Summary

**Audited per-report reporter reveal (reason mandatory, one identity-free audit row per call, no-store, null for a deleted account), a canary run through every Phase 22 endpoint proving the reporter appears only in the reveal response, and OpenAPI, docs test and operator guide covering the whole phase.**

## Performance

- **Duration:** about 69 min, of which 48 min was the full `./gradlew test` phase gate
- **Tasks:** 3 (1 tracer, 2 expansion)
- **Files:** 9 changed (5 created, 4 modified)

## Accomplishments

- Tracer: `POST /api/admin/reports/{id}/reveal-reporter` returns the report id and `{userId, email, displayName}` (display name null without a profile) for a report in any status and for any signed-in admin, with `Cache-Control: no-store`. Each call, repeated ones included, writes exactly one `REPORTER_REVEALED` row with the reason, target type `REPORT`, the report id and details that are only `reporterDeleted=true|false`. A report whose reporter was deleted answers 200 with `reporter` null and still writes its row. Unknown report is 404; bad reason, bad id, no token and an app-user token write nothing. There is no bulk, per-group or per-user variant (tested).
- The route is in the `AdminAuditIntegrationTest` coverage table, so the discovery test proves it writes one row and enforces the mandatory reason.
- End-to-end canary: one test drives user report, photo report, group list, detail, claim, release, claim conflicts, warn with `reportId`, resolve WARNED with the warning id, photo removal that leaves its report IN_REVIEW, resolve PHOTO_REMOVED, bulk dismiss and the reveal. Neither the collected admin bodies (4xx included) nor any `admin_audit_log` column contain a reporter's id, email or display name; exact audit counts hold (REPORT_CLAIMED 6, RELEASED 1, RESOLVED 3, DISMISSED 2, USER_WARNED 1, PHOTO_REMOVED 1) and resolve created no warning, sanction or photo change beyond the two explicit Phase 21 calls.
- Docs: `docs/openapi.yaml` gains ten operations (`reportPhoto` plus nine admin), fifteen schemas, the four shared query and path parameters, `reportId` on the warn, suspend and ban requests, the six audit actions in the audit filter and the report conflict codes; `AdminDocsConsistencyTest` lists the nine admin routes and the new schemas and gained two tests (audit filter enumerates every `AdminAuditAction`; warn, suspend and ban define an optional `reportId`); `docs/CONFIGURATION.md` Reports triage section now covers statuses, queue, claim TTL, outcomes, bulk cap, anonymity and reveal, photo reports and the accepted residual.

## Task Commits

1. **Task 1: Tracer - audited per-report reporter reveal** - `5e54794` (feat)
2. **Task 2: End-to-end workflow with a reporter canary** - `4710176` (test)
3. **Task 3: OpenAPI, docs consistency test and operator guide** - `208c72a` (docs)

## Verification

- `./gradlew test --tests "*ReportReporterRevealIntegrationTest" --tests "*AdminAuditIntegrationTest"`: pass (10 and 6 tests).
- `./gradlew test --tests "*ReportTriageEndToEndIntegrationTest"`: pass (1 test).
- `./gradlew test --tests "*AdminDocsConsistencyTest" --tests "*SanctionDocsConsistencyTest"`: pass (12 and 13 tests).
- Phase gate `./gradlew test`: BUILD SUCCESSFUL in 47m 55s, 1248 tests, 0 failures, 0 errors, 1 skipped (pre-existing).
- Acceptance greps: `REPORTER_REVEALED` and `reporterDeleted=` in the reveal service, `no-store` in the controller, 0 reporter references in the admin package outside `ReporterRevealService.kt`, no `Instant.now` in the reveal service, 10 operationIds and 6 audit action list items in `docs/openapi.yaml`, `### Reports triage` once, `app.report.claim-ttl-minutes` twice.
- `git diff --exit-code -- build.gradle.kts`: empty (no dependency change).

## Deviations from Plan

None - plan executed exactly as written. The existing Reports triage section in `docs/CONFIGURATION.md` (added by plan 02) was extended in place rather than inserted new, and the six audit action rows from plan 01 were already present.

## Requirements

RPT-03, ADM-03, RPT-02 and ADM-07 are all declared by plans of this phase that now have SUMMARYs, so the shared-ID gate allows marking them complete.

## Known Stubs

None.

## Threat Flags

None. The one new surface (the reveal route) is covered by the plan's threat model (T-22-24 to T-22-27); T-22-28 (operator email names the reporter id) stays an accepted, documented residual.

## Notes for Later Phases

- Phase 23 (photo review queue) can rely on photo reports landing in the same queue and on resolve outcome `PHOTO_REMOVED` linking a REMOVED photo.
- The reveal has no per-admin throttle beyond the existing admin API rate limit; the audit trail is the deterrent (T-22-24).

## Self-Check: PASSED

- Created files exist: `ReporterRevealDtos.kt`, `ReporterRevealService.kt`, `AdminReporterRevealController.kt`, `ReportReporterRevealIntegrationTest.kt`, `ReportTriageEndToEndIntegrationTest.kt`.
- Commits `5e54794`, `4710176`, `208c72a` are on the branch (3 commits measured from `f86acf6`).
