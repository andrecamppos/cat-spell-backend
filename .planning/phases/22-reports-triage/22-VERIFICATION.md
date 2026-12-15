---
phase: 22-reports-triage
verified: 2026-12-15T18:30:00Z
status: human_needed
score: 4/4 must-haves verified
covered_files:
  - ".planning/phases/22-reports-triage/22-01-PLAN.md"
  - ".planning/phases/22-reports-triage/22-01-SUMMARY.md"
  - ".planning/phases/22-reports-triage/22-02-PLAN.md"
  - ".planning/phases/22-reports-triage/22-02-SUMMARY.md"
  - ".planning/phases/22-reports-triage/22-03-PLAN.md"
  - ".planning/phases/22-reports-triage/22-03-SUMMARY.md"
  - ".planning/phases/22-reports-triage/22-04-PLAN.md"
  - ".planning/phases/22-reports-triage/22-04-SUMMARY.md"
  - ".planning/phases/22-reports-triage/22-05-PLAN.md"
  - ".planning/phases/22-reports-triage/22-05-SUMMARY.md"
  - ".planning/phases/22-reports-triage/22-06-PLAN.md"
  - ".planning/phases/22-reports-triage/22-06-SUMMARY.md"
  - "src/main/kotlin/com/catspell/api/admin/report/ReportGroupSql.kt"
  - "src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt"
  - "src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt"
  - "src/main/kotlin/com/catspell/api/admin/report/ReporterRevealService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/controller/ReportController.kt"
  - "src/main/kotlin/com/catspell/api/moderation/model/ReportRepository.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt"
  - "src/main/resources/db/migration/V30__reports_triage.sql"
covered_digest: "v3:sha256:4ae30c2d12c0e2844720cc2ef030d2f0773959ddff56626f4f77d63a91910fc7"
behavior_unverified: 0
overrides_applied: 0
human_verification:
  - test: "Decide whether the operator report email may keep pairing Report ID with Reporter ID (code review WR-01)"
    expected: "Either drop reporterId from ReportEmailRenderer and ReportCreatedEvent, or record the decision explicitly against D-14/RPT-03 (the residual is currently documented in docs/CONFIGURATION.md line 271)"
    why_human: "RPT-03 says the reporter identity is shown to admins only as an audited reveal. The operator mailbox receives report id plus reporter id with no REPORTER_REVEALED row. This is out-of-band, predates the phase (Phase 14) and is documented as an accepted residual, but it is a product and security decision, not something grep can settle."
  - test: "Decide whether a victim who has been blocked by the photo owner, or a photo owned by a suspended or banned user, should be reportable (code review WR-03)"
    expected: "Reporting such a photo either stays 404 (D-12 literal, current behavior) or is allowed through a one-directional block check"
    why_human: "D-12 and plan truth 5 of 22-03 mandate InteractionPolicy.isHidden literally, so the code matches the plan. Whether that is the right safety behavior for ADM-07 is a product call."
---

# Phase 22: Reports Triage Verification Report

**Phase Goal:** Admins work user reports as a queue (grouped by reported user, filterable by status, claimable without collisions, closed with a recorded outcome), and users can report a specific photo into the same queue.
**Verified:** 2026-12-15
**Status:** human_needed (all four roadmap success criteria verified in code and by tests; two review warnings need an owner decision)
**Re-verification:** No, initial verification

## Goal Achievement

### Observable Truths (ROADMAP success criteria, the contract)

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | Admin lists reports grouped by reported user, filters by OPEN / IN_REVIEW / RESOLVED; pre-existing reports show as OPEN | VERIFIED | `ReportGroupSql` aggregates `GROUP BY r.reported_id` with FILTER counts per status and an optional `HAVING ... status = :status`; `GET /api/admin/reports/groups` and `/groups/{reportedUserId}` in `AdminReportQueueController`; keyset on (-open_count, sort_at, reported_id). V30 adds `status NOT NULL DEFAULT 'OPEN'` plus `chk_reports_status`; `ReportsV30UpgradeTest` (5 tests) seeds rows at V29, migrates, asserts OPEN with no claim/outcome/photo. `ReportGroupListIntegrationTest` 15 tests pass. |
| 2 | Admin can claim; two concurrent claims give exactly one winner; resolving records the action taken | VERIFIED | `ReportRepository.claim` is a single conditional `UPDATE ... WHERE id AND status = :from`; `ReportTriageService.claim` throws 409 `REPORT_NOT_OPEN` on 0 rows before any audit write. `ReportClaimRaceIntegrationTest` (concurrent claim: one winner, one audit row) passes in my run. Resolve stores outcome, optional `outcomeRefId`, reason, resolver, time, in `resolveAll` under `PESSIMISTIC_WRITE ORDER BY id`, validated before first write; `ReportOutcomeRefValidator` checks the reference against warning, sanction or removed photo. `ReportBulkResolveIntegrationTest` 9 tests pass. |
| 3 | Admin can dismiss or bulk-resolve; reporter identity hidden by default and shown only via explicit reveal that writes an audit row | VERIFIED (with WR-01 caveat) | `dismiss` = resolve with `DISMISSED`, audited `REPORT_DISMISSED`; `bulkResolve` caps 1..100, distinct, all-or-nothing, one audit row per report. Reveal is `POST /{id}/reveal-reporter` in a separate controller, mandatory reason, `Cache-Control: no-store`, one `REPORTER_REVEALED` row per call, details `reporterDeleted=...` only. Grep of `src/main/kotlin/.../admin` finds the reporter relation read only in `ReporterRevealService`; the only other `reporter_id` hit is `COUNT(DISTINCT r.reporter_id)` in the group aggregate. `ReportReporterRevealIntegrationTest` 10 tests and the canary `ReportTriageEndToEndIntegrationTest` pass. See Human Verification item 1 for the operator email. |
| 4 | User can report a specific photo (user or cat), and it appears in the same queue | VERIFIED | `POST /api/reports/photos` -> `ReportService.reportPhoto`: owner derived server-side from `findActiveOwnerId` (ACTIVE only), request type has no reported-user field, persists `Report(photoType, photoId, reported = owner, status OPEN)` so it groups under the owner in the same table and queries. Shares `reporterBuckets` with `report()`. `PhotoReportEndpointIntegrationTest` 7 tests pass; detail DTO exposes `photoType`/`photoId`. |

**Score:** 4/4 roadmap truths verified (0 behavior-unverified; the race and lock-order invariants are backed by passing named integration tests)

PLAN-level truths were also checked and hold: release and takeover (`ReportRepository.release/takeover`, TTL from `ReportClaimPolicy` with `require(> 0)` and default 240 in `application.yml`, cutoff from injected `Clock`), reason validation via `ReportActionRequest`, V30 CHECKs (`chk_reports_status`, `chk_reports_state`, `chk_reports_photo_ref`), `reporter_id` nullable with `ON DELETE SET NULL`, warn/suspend/ban `reportId` link with `requireReportAbout`, six audit actions in `AdminAuditAction`, ten openapi operations present, `AdminDocsConsistencyTest` (12 tests) passing.

### Required Artifacts

| Artifact | Expected | Status | Details |
|----------|----------|--------|---------|
| `V30__reports_triage.sql` | status, claim, outcome, photo columns, CHECKs, nullable reporter, indexes | VERIFIED | Present, substantive, proven by Flyway upgrade test |
| `ReportRepository.kt` | conditional claim/release/takeover UPDATEs, locked fetch | VERIFIED | `@Modifying` single-statement predicates; `findAllByIdForUpdate` ordered by id |
| `ReportTriageService.kt` | audited claim, release, takeover, resolve, dismiss, bulk | VERIFIED | Audit via MANDATORY-propagation `AdminAuditService.record` after the guard |
| `AdminReportController.kt`, `AdminReportQueueController.kt`, `AdminReporterRevealController.kt` | nine admin routes | VERIFIED | Under `/api/admin/**` (admin chain, `denyAll` on the user chain) |
| `ReportGroupSql.kt`, `ReportQueueQueryService.kt` | constant native SQL, keyset paging | VERIFIED | Only constant fragments; values are bound parameters |
| `ReportService.kt` / `ReportController.kt` | photo report path | VERIFIED | Wired, shared rate-limit bucket |
| `docs/openapi.yaml`, `docs/CONFIGURATION.md` | operations, config, audit actions | VERIFIED | 10 operationIds present; docs consistency test green |

### Key Link Verification

| From | To | Status | Details |
|------|----|--------|---------|
| Controllers | `ReportTriageService` / `ReporterRevealService` | WIRED | direct calls with `AdminPrincipal` from the JWT |
| `ReportTriageService` | `AdminAuditService.record` | WIRED | same transaction, one row per success |
| `ReportController.reportPhoto` | `ReportService.reportPhoto` -> `reports` table | WIRED | same table the queue reads |
| `AdminModerationActions` | `reportRepository.findReportedUserId` | WIRED | `requireReportAbout` 404/400 |

### Data-Flow Trace (Level 4)

| Artifact | Data | Source | Real data | Status |
|----------|------|--------|-----------|--------|
| group list | counts, sort keys | native aggregate over `reports` | yes | FLOWING |
| user detail | report rows | JPQL on `Report` | yes | FLOWING |
| reveal | reporter id/email/name | `Report.reporter` -> `UserRepository` + profile | yes | FLOWING |

### Behavioral Spot-Checks (targeted, not the full suite)

| Behavior | Command | Result | Status |
|----------|---------|--------|--------|
| Claim race, V30 upgrade, e2e canary, reveal, photo endpoint, group list, docs consistency, bulk resolve | `./gradlew test --tests` on those 8 classes (fresh results in `build/test-results/test`, timestamps 2026-12-15) | 60 tests, 0 failures, 0 errors, 0 skipped | PASS |

### Probe Execution

Step 7c: SKIPPED (no probes declared by the phase).

### Requirements Coverage

| Requirement | Source Plans | Description | Status | Evidence |
|-------------|--------------|-------------|--------|----------|
| ADM-03 | 22-01, 22-04, 22-06 | Grouped list, status filter, legacy -> OPEN | SATISFIED | V30 default + upgrade test; group SQL; list tests |
| RPT-02 | 22-01, 22-02, 22-05, 22-06 | Atomic claim, resolve records action | SATISFIED | conditional UPDATE, race test, `outcome`/`outcomeRefId` stored |
| RPT-03 | 22-05, 22-06 | Dismiss, bulk-resolve, audited reveal | SATISFIED in admin API; see WR-01 for the email channel | reveal service/tests; operator email residual |
| ADM-07 | 22-03, 22-06 | Report a specific photo into same queue | SATISFIED | photo endpoint, same table; see WR-03 |

All four IDs appear in plan frontmatter and in REQUIREMENTS.md (checked `[x]`, traceability table "Complete", Phase 22). No orphaned requirement IDs.

### Anti-Patterns Found

No `TBD`/`FIXME`/`XXX` or stub patterns in the phase's main or test files (grep over `admin/report`, `moderation`, V30, `triage` tests returned nothing). No reporter field in any admin DTO.

### Code Review Findings (22-REVIEW.md: 0 critical, 4 warning, 5 info), weighed against must-haves

| ID | Finding | Effect on must-haves |
|----|---------|----------------------|
| WR-01 | `ReportEmailRenderer` (lines 28, 43) emails Report ID and Reporter ID together to `app.report.operator-email`; confirmed in code (`ReportCreatedEvent.reporterId` still present). No `REPORTER_REVEALED` row for this path. | The 22-06 canary truth is scoped to admin response bodies and `admin_audit_log` columns, so it holds. But RPT-03 ("shown to admins only as an audited reveal") and ROADMAP SC3 are weakened for anyone with the operator mailbox. The email predates the phase (Phase 14), and `docs/CONFIGURATION.md:271` documents it as an accepted residual. Not a gap in what was planned; flagged for owner decision. |
| WR-02 | `details` interpolated unescaped into operator HTML email | Not a must-have; pre-existing; security hygiene fix recommended |
| WR-03 | `isHidden` makes photo reports 404 when the owner blocked the reporter or the owner is restricted | Matches plan truth (D-12 literal, orchestrator resolution 4), so SC4 holds; harassment-victim reportability is a product decision |
| WR-04 | Group keyset cursor sorts on mutable keys (open count, oldest open) | Truth "visits every group exactly once even through ties" holds on a static set (tested); under concurrent triage a group can be skipped or repeated. Documented guarantee is stronger than reality; recommend narrowing the wording |

Info items IN-01 to IN-05 (doc wording on dismiss audit action, undercounted distinct reporters for deleted accounts, duplicated sentinel literal, redundant index, `IllegalStateException` mapped to 409) do not affect any must-have.

### Human Verification Required

1. **Operator email pairing report id with reporter id (WR-01).** Test: review whether `app.report.operator-email` should still receive `Reporter ID`. Expected: either remove it (drop `reporterId` from `ReportEmailRenderer` and `ReportCreatedEvent`, update the "Reporter anonymity" bullet) or accept it explicitly against D-14. Why human: security/product decision about an out-of-band channel that sidesteps the audited reveal.
2. **Reportability of photos when the victim is blocked by the owner or the owner is sanctioned (WR-03).** Test: as user A blocked by user B, POST `/api/reports/photos` for B's active photo. Expected: today 404 "Photo not found" (per D-12); decide whether that is intended. Why human: product/safety policy.

### Gaps Summary

No must-have failed. All four ROADMAP success criteria and the PLAN-level truths are implemented, wired, and exercised by passing integration tests (60 targeted tests re-run today, 0 failures; the 22-06 executor's full-suite figure of 1248 tests / 0 failures was not re-run). Status is `human_needed` solely because two code-review warnings (WR-01, WR-03) bear on RPT-03 and ADM-07 intent and need an owner decision; WR-02 and WR-04 are recommended follow-ups.

---

_Verified: 2026-12-15_
_Verifier: Claude (gsd-verifier)_
