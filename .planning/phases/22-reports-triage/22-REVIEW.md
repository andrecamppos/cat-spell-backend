---
phase: 22-reports-triage
reviewed: 2026-12-15T00:00:00Z
depth: standard
files_reviewed: 52
files_reviewed_list:
  - docs/CONFIGURATION.md
  - docs/openapi.yaml
  - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
  - src/main/kotlin/com/catspell/api/admin/report/AdminReportController.kt
  - src/main/kotlin/com/catspell/api/admin/report/AdminReportQueueController.kt
  - src/main/kotlin/com/catspell/api/admin/report/AdminReporterRevealController.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportClaimPolicy.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportGroupSql.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportOutcomeRefValidator.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportQueueDtos.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportTriageDtos.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReporterRevealDtos.kt
  - src/main/kotlin/com/catspell/api/admin/report/ReporterRevealService.kt
  - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt
  - src/main/kotlin/com/catspell/api/email/service/ReportEmailRenderer.kt
  - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
  - src/main/kotlin/com/catspell/api/moderation/controller/ReportController.kt
  - src/main/kotlin/com/catspell/api/moderation/event/ReportEvents.kt
  - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
  - src/main/kotlin/com/catspell/api/moderation/model/PhotoReportRequest.kt
  - src/main/kotlin/com/catspell/api/moderation/model/Report.kt
  - src/main/kotlin/com/catspell/api/moderation/model/ReportOutcome.kt
  - src/main/kotlin/com/catspell/api/moderation/model/ReportRepository.kt
  - src/main/kotlin/com/catspell/api/moderation/model/ReportStatus.kt
  - src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt
  - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
  - src/main/resources/application.yml
  - src/main/resources/db/migration/V30__reports_triage.sql
  - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
  - src/test/kotlin/com/catspell/api/moderation/triage/ (22 files, skimmed for reliability only)
findings:
  critical: 0
  warning: 4
  info: 5
  total: 9
status: issues_found
---

# Phase 22: Code Review Report

**Reviewed:** 2026-12-15
**Depth:** standard
**Files Reviewed:** 52 (30 main/doc files read in full; test directory skimmed for reliability only)
**Status:** issues_found

## Summary

The phase is solid on the areas asked about. No blocker was found.

- **Authorization.** Every new route sits under `/api/admin/**`. `AdminSecurityConfig` (order 1, `securityMatcher("/api/admin/**")`) requires `ROLE_ADMIN` for everything except the four public auth POST paths. The user chain has `/api/admin/**` as `denyAll()` as a backstop. No new route is permit-listed. `@AuthenticationPrincipal AdminPrincipal` is therefore never null on these routes.
- **SQL injection.** `ReportGroupSql` is built only from `const`/`val` fragments. `:status`, `:cNegOpen`, `:cSort`, `:cUser` and `:ids` are bound parameters. JPQL in `listUserReports` appends only constant fragments. No request string is concatenated into SQL.
- **Cursors.** Both cursor decoders reject anything that does not re-encode to the identical string. They also reject negative values and wrong part counts. They throw a fixed message that does not echo input. `-after.first` cannot overflow because `openCount >= 0` is enforced.
- **Race safety.** Claim, release and takeover are single conditional UPDATEs whose row count decides the winner. Resolve and bulk resolve lock rows with `PESSIMISTIC_WRITE ... ORDER BY id` and validate every row before the first write. Audit writes use `MANDATORY` propagation in the same transaction. A refused call writes no audit row because every rejection throws before `record`.
- **Reporter secrecy.** Reporter id, email and name appear only in `RevealedReporter`/`RevealReporterResponse`, produced by `ReporterRevealService`. No queue, detail or mutation DTO has a reporter field. Audit details name only the reported user id, or `reporterDeleted=`. The one exception is out-of-band (WR-01).
- **Migration.** V30 relies on the `DEFAULT 'OPEN'` plus the `chk_reports_state` CHECK. Legacy rows satisfy the OPEN branch, so the ALTER validates. The FK name `reports_reporter_id_fkey` is the PostgreSQL default for the inline FK in V21. The `DROP` has no `IF EXISTS`, so a wrong name fails loudly. `chk_reports_no_self` stays valid for NULL reporters.

The findings below are secondary defects: an identity-secrecy bypass through the existing operator email, unescaped HTML, a reporting-guard gap, and cursor drift under concurrent triage.

## Warnings

### WR-01: Operator email pairs the report id with the reporter id, which bypasses the audited reveal

**File:** `src/main/kotlin/com/catspell/api/email/service/ReportEmailRenderer.kt:27-28,42-43` (fed by `src/main/kotlin/com/catspell/api/moderation/event/ReportEvents.kt:13`)
**Issue:** The phase's stated invariant is that the reporter id appears only in the audited reveal response (D-14). Every new report still emails `Report ID` and `Reporter ID` together to `app.report.operator-email`. Anyone with access to that mailbox can map any report to its reporter with no `REPORTER_REVEALED` audit row, no admin login, and no reason. `docs/CONFIGURATION.md` lists this as an "accepted residual", but it makes the reveal's audit and mandatory-reason controls moot for the people who most plausibly abuse them. The new photo lines in this phase widen the email further, because the report is now tied to a specific photo as well. The reporter id is not needed to triage: the report id plus the audited reveal is enough.
**Fix:** Drop `reporterId` from the rendered email and from `ReportCreatedEvent`, since nothing else consumes it:
```kotlin
// ReportEmailRenderer: remove both "Reporter ID" lines
// ReportCreatedEvent: remove `val reporterId: UUID`
// ReportService.persistAndNotify: stop passing reporterId
```
If the product wants it kept, record the decision against D-14 explicitly. Also update the "Reporter anonymity" bullet in `docs/CONFIGURATION.md`, which currently says no response or audit row names a reporter.

### WR-02: Reporter-controlled `details` is interpolated into the operator HTML email without escaping

**File:** `src/main/kotlin/com/catspell/api/email/service/ReportEmailRenderer.kt:34`
**Issue:** `${event.details}` is free text (up to 1000 characters) written by an arbitrary authenticated user and placed straight into an HTML `<p>`. A reporter can inject markup: links that spoof an operator console, `<img src=...>` tracking pixels that leak the operator's IP and read time, or fake content. The sibling `ModerationNoticeEmailRenderer` already HTML-escapes untrusted text with `HtmlUtils.htmlEscape`, so this is an inconsistent pattern. The bug predates this phase, but the file is in scope and the phase extends the template.
**Fix:**
```kotlin
import org.springframework.web.util.HtmlUtils.htmlEscape
// ...
<p>${htmlEscape(event.details)}</p>
```
The text body can stay raw. Also escape the `$photoType $photoId` interpolations for consistency, even though they are fixed-format today.

### WR-03: The photo-report guard closes the reporting path to the people who most need it

**File:** `src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt:87` (`InteractionPolicy.isHidden`, `src/main/kotlin/com/catspell/api/moderation/service/InteractionPolicy.kt:21-22`)
**Issue:** `isHidden(viewer, owner)` is true when the owner has blocked the reporter, or when the owner is suspended or banned. In both cases `reportPhoto` returns 404 "Photo not found".
- A harasser who blocks their victim makes the victim unable to report the harasser's photos. The victim can still file a person report through `POST /api/reports`, which has no hidden-pair guard, so the two report paths behave inconsistently.
- A photo of an owner who is already under an open suspension cannot be reported at all.
The KDoc acknowledges the second case, but not the first. The "hidden" semantics (D-12) were written for discovery, not for safety reporting. The block direction owner-blocks-reporter is the abusive direction.
**Fix:** For reporting, use a one-directional check. Only 404 when the reporter has blocked the owner, if that is wanted at all. Do not 404 on restricted owners or on owner-blocks-reporter:
```kotlin
// replace interactionPolicy.isHidden(reporterId, ownerId) with a dedicated predicate, e.g.
// blockService.isBlockedBy(reporterId, ownerId)  // reporter blocked owner only
```
If D-12 is deliberately literal, this at least deserves an explicit product decision and a test of the victim case.

### WR-04: Group-queue keyset sorts on a key that triage itself mutates, so paging can skip or repeat groups

**File:** `src/main/kotlin/com/catspell/api/admin/report/ReportGroupSql.kt:44-50` and `src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt:18-19,71`
**Issue:** The cursor is `(open_count, sort_at, reported_id)` of the last row. `open_count` and `sort_at` change whenever an admin claims or resolves a report, or a user files a new one. That is exactly what admins do while paging through the queue. Between page requests:
- A group on a later page whose `open_count` rises (a new report) jumps ahead of the cursor and is never shown in this walk.
- A group on an earlier page whose count drops moves behind the cursor and is shown again.
The KDoc and docs claim "following `nextCursor` visits every group exactly once even through ties". That holds only for a static data set. The risk is a missed high-priority group with several open reports. A client should not treat a complete walk as proof that nothing is outstanding.
**Fix:** At minimum, narrow the documented guarantee ("exactly once on a static set; the queue is a live ordering, refetch from the first page to see changes") in `ReportGroupSql`, `ReportQueueQueryService`, `docs/CONFIGURATION.md` and `docs/openapi.yaml`. A stronger fix is to page on a stable key (for example `reported_id` only) and sort client-side, or to snapshot the sort key.

## Info

### IN-01: openapi `resolveReport` says it is audited as `REPORT_RESOLVED`, but `outcome=DISMISSED` through this route audits `REPORT_DISMISSED`

**File:** `docs/openapi.yaml:2464-2480` (behaviour in `src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt:221`)
**Issue:** `resolveAll` picks the action from the outcome, so `POST /{id}/resolve` with `DISMISSED` writes `REPORT_DISMISSED`. The description and the "Resolve and dismiss" bullet in `docs/CONFIGURATION.md` imply resolve is always `REPORT_RESOLVED`.
**Fix:** State "`REPORT_RESOLVED`, or `REPORT_DISMISSED` when the outcome is `DISMISSED`".

### IN-02: `distinctReporterCount` silently undercounts after reporter-account deletion

**File:** `src/main/kotlin/com/catspell/api/admin/report/ReportGroupSql.kt:30`
**Issue:** `COUNT(DISTINCT r.reporter_id)` ignores NULLs, which is what V30 produces for deleted accounts. A group whose reports all come from deleted accounts shows `distinctReporterCount = 0` next to a non-zero report count. This can mislead the "how many independent people reported this" signal.
**Fix:** Add `+ COUNT(*) FILTER (WHERE r.reporter_id IS NULL)`, or document that the number counts live accounts only.

### IN-03: `SORT_SENTINEL` constant is duplicated by a hand-written SQL literal and is used only by tests

**File:** `src/main/kotlin/com/catspell/api/admin/report/ReportGroupSql.kt:19,29`
**Issue:** The Kotlin constant `"9999-12-31T00:00:00Z"` and the SQL literal `TIMESTAMPTZ '9999-12-31 00:00:00+00'` must stay equal, because cursors carry the Kotlin value back into the SQL comparison. Only tests reference the constant. Nothing in production enforces that the two agree.
**Fix:** Build the SQL fragment from the constant, for example `"COALESCE(MIN(...), CAST('$SORT_SENTINEL' AS timestamptz))"`. It is a compile-time constant, so there is still no injection surface.

### IN-04: `V30` leaves `idx_reports_reported` redundant

**File:** `src/main/resources/db/migration/V30__reports_triage.sql:48`
**Issue:** `idx_reports_reported (reported_id)` from V21 is now a strict prefix of `idx_reports_reported_status (reported_id, status)`. It costs write overhead for no read benefit.
**Fix:** `DROP INDEX idx_reports_reported;` in a later migration, or here.

### IN-05: Internal invariant failures surface as 409 Conflict

**File:** `src/main/kotlin/com/catspell/api/admin/report/ReportTriageService.kt:65,88,119` and `src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt:183`
**Issue:** `requireNotNull(...)` and `error(...)` throw `IllegalStateException`. `GlobalExceptionHandler` maps that exception to 409 "Invalid state", so a genuine server defect (unexpected temporal type, a missing row after a successful UPDATE) would look to the client like a business conflict instead of a 500. These paths should be unreachable, but if they are ever reached the failure will be mislabelled and unlogged.
**Fix:** Throw a dedicated unchecked exception that falls through to the 500 handler, or log it before rethrowing.

---

_Reviewed: 2026-12-15_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
