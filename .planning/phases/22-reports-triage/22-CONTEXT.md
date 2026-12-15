# Phase 22: Reports Triage - Context

**Gathered:** 2026-12-14
**Status:** Ready for planning

<domain>
## Phase Boundary

Admins work user reports as a queue: grouped by reported user, filterable by status (`OPEN`, `IN_REVIEW`, `RESOLVED`), claimable without collisions, closed with a recorded outcome, dismissable and bulk-resolvable. The reporter's identity is hidden by default and shown only through an audited reveal. Users can also report a specific photo (user or cat photo) into the same queue. Requirements: ADM-03, RPT-02, RPT-03, ADM-07. Legacy reports become `OPEN`.

</domain>

<decisions>
## Implementation Decisions

### Resolve outcome & actions
- **D-01:** Resolve is **record-only**. The admin runs the Phase 21 action (warn/suspend/ban/photo remove) through its own endpoint; resolve takes an `outcome` enum (e.g. `WARNED`, `SUSPENDED`, `BANNED`, `PHOTO_REMOVED`, `NO_ACTION`, `DISMISSED`) plus an optional link to the resulting sanction/warning id. Phase 21's `user_warnings.report_id` is the existing link for warnings.
- **D-02:** Dismiss is **not a 4th status**: it is `RESOLVED` with outcome `DISMISSED`, and requires a reason. Status set stays exactly `OPEN` / `IN_REVIEW` / `RESOLVED`.
- **D-03:** Bulk-resolve applies **one outcome + one reason to many report ids**, capped (planner picks, e.g. 100), **all-or-nothing** in one transaction with one audit row per report. Any invalid or already-resolved id fails the whole call (409).
- **D-04:** Resolve/dismiss (single and bulk) require the report to be `IN_REVIEW` **claimed by the calling admin** (409 otherwise).

### Claim lifecycle
- **D-05:** Claim unit is a **single report** (atomic conditional `UPDATE ... WHERE status='OPEN'`; exactly one of two concurrent claimers wins, the loser gets 409). Stores claiming admin id and claimed_at.
- **D-06:** Claimer can **release** a report back to `OPEN`. Any admin can **take over a stale claim** (`IN_REVIEW` older than a configured TTL, planner picks default e.g. 4h). Release and takeover are audited with a reason.

### Grouped queue shape
- **D-07:** Group list is ordered by **open-report count desc, then oldest open report**, with **keyset pagination** and a bounded page size (same style as Phase 19 D-11).
- **D-08:** Each group row returns reported-user summary, **counts per status**, latest report time, category counts, and distinct-reporter count. The `status` filter keeps groups that have ≥1 report in that status. A separate per-user detail endpoint lists that user's reports (filterable by status).

### Photo reports (ADM-07)
- **D-09:** New endpoint `POST /api/reports/photos` with `{photoType: user|cat, photoId, category, details, alsoBlock}`. `reports` table gains nullable `photo_type` + `photo_id`; the **reported user is derived server-side** from the photo owner (cat photo → cat's owner). Photo reports land in the same queue and group under the owner.
- **D-10:** Reuses `ReportCategory`, the **same per-reporter rate-limit bucket** as `ReportService`, self-report (own photo) rejected with the same `SelfReportException`, no dedupe (Phase 14 D-04).
- **D-11:** Only `ACTIVE` photos are reportable; `REMOVED`/missing returns 404. Removing a photo later does **not** auto-resolve its reports; admins resolve them with outcome `PHOTO_REMOVED`.
- **D-12:** Reporter must be able to see the photo: existing block/interaction rules apply (blocked by the owner → pretend-not-exist 404). No match/swipe requirement.

### Reporter reveal (RPT-03)
- **D-13:** Reveal is **per report**: `POST /api/admin/reports/{id}/reveal-reporter` with mandatory `reason`, writes one audit row per call. No bulk or per-group reveal.
- **D-14:** Default lists/details contain **no reporter fields at all** (no id, email, pseudonym); only the distinct-reporter count at group level.
- **D-15:** Reveal on a report whose reporter was deleted/anonymized returns `reporter = null` and still writes the audit row (no 404).

### Cross-cutting (carried forward, not re-asked)
- **D-16:** All admin mutations (claim, release, takeover, resolve, dismiss, bulk, reveal) write an `AdminAuditService` row in the same transaction with a mandatory reason (Phase 19 D-08/D-09), under `/api/admin/**` with admin JWT. Migrations continue after V29.

### Claude's Discretion
Table/column names, outcome enum final values, TTL default, bulk cap, page size, cursor format, DTO field names, error codes, migration layout, new `AdminAuditAction` names, whether claim needs a reason (reason on claim is optional unless planner finds consistency demands it), test layout.

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Planning
- `.planning/ROADMAP.md` §Phase 22 — goal and success criteria
- `.planning/REQUIREMENTS.md` — ADM-03, RPT-02, RPT-03, ADM-07
- `.planning/phases/19-admin-identity-audit/19-CONTEXT.md` — admin auth, mandatory reason, audit-in-same-transaction, keyset pagination
- `.planning/phases/20-sanction-enforcement/20-CONTEXT.md` — sanction model, interaction policy
- `.planning/phases/21-admin-actions-user-notices/21-CONTEXT.md` — admin action API, warnings (`report_id`), photo removal

### Existing code
- `src/main/kotlin/com/catspell/api/moderation/model/Report.kt`, `ReportRepository.kt`, `ReportRequest.kt`, `ReportResponse.kt` — current report model
- `src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt` — rate limit, guard order, events
- `src/main/kotlin/com/catspell/api/moderation/controller/ReportController.kt`
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt` — Phase 21 admin routes
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt`, `AdminAuditAction.kt`

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `ReportService`: per-reporter `RateLimitBuckets` and guard order (self → exists → rate limit) to extend for photos.
- `AdminAuditService` / `AdminAuditAction`: audit writes in-transaction.
- `WarningService`, `SanctionService`, `PhotoRemovalService`: actions whose ids resolve outcomes link to.
- Phase 19 audit list: keyset pagination pattern to mirror.

### Established Patterns
- `Report` has no status today (reporter/reported/category/details/createdAt) → new migration adds status (default `OPEN`, so legacy rows are `OPEN`), claim fields, outcome fields, photo ref.
- Admin routes under `/api/admin/**`, resource-oriented, mandatory `reason`.
- Pretend-not-exist 404 for blocked visibility.

### Integration Points
- `reports` table migration (after V29); `ReportCreatedEvent` listener should stay intact.
- Admin controllers alongside `admin/action`.
- Photo repositories (`user_photos`, `cat_photos`) for owner lookup and ACTIVE check.

</code_context>

<specifics>
## Specific Ideas

No specific requirements — open to standard approaches.

</specifics>

<deferred>
## Deferred Ideas

None — discussion stayed within phase scope. (Reporter feedback and report anonymization remain out of scope per REQUIREMENTS.md.)

</deferred>

---

*Phase: 22-Reports Triage*
*Context gathered: 2026-12-14*
