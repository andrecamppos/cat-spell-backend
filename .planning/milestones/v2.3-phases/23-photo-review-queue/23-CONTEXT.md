# Phase 23: Photo Review Queue - Context

**Gathered:** 2026-12-16
**Status:** Ready for planning

<domain>
## Phase Boundary

Photos go live the moment they are uploaded (confirmed ACTIVE) and are reviewed afterward. Admins work one queue of not-yet-reviewed user and cat photos, reported photos first, can approve a photo (it leaves the queue) or remove it using the Phase 21 removal. Queue depth is exposed as a metric. Photos that exist before deploy start approved so the queue begins empty. Requirements: ADM-02, PHOTO-02. No pre-approval gate, no AI screening, no role split.

</domain>

<decisions>
## Implementation Decisions

### Review state model
- **D-01:** Review state is a **column on both `user_photos` and `cat_photos`**: `review_status` (`PENDING_REVIEW` / `APPROVED`) plus `reviewed_at` and `reviewed_by_admin_id`, mirroring Phase 21's removal columns. A partial index per table (`WHERE review_status = 'PENDING_REVIEW'`) backs the queue. No separate review table.
- **D-02:** A photo enters the queue when it transitions to `ACTIVE` on confirm (`PhotoService` / `CatPhotoService`): app code sets `PENDING_REVIEW` explicitly there. Presigned-but-unconfirmed (`PENDING` status) uploads never appear. Queue = visible-but-unreviewed.
- **D-03:** Migration (after V30) adds the columns and **backfills every existing row (all statuses, incl. REMOVED) to `APPROVED`**, so the queue starts empty. The queue query additionally filters `status = 'ACTIVE'`; a photo removed via Phase 21 drops out by status.

### Queue API & ordering
- **D-04:** `GET /api/admin/photos/review-queue` under the admin JWT chain, listing user and cat photos together, optional `photoType=user|cat` filter, bounded page size, **keyset cursor** (Phase 19 D-11 style).
- **D-05:** Ordering: **open-report count desc**, then **oldest upload first** (FIFO). Reported photos therefore sort ahead of unreported ones; unreported are pure FIFO.
- **D-06:** "Open report" = a Phase 22 photo report (`reports.photo_type` + `photo_id`) with status `OPEN` or `IN_REVIEW` (anything not `RESOLVED`).
- **D-07:** Each row returns: photo type, photo id, owner summary (user id; for cat photos the cat + owner), rendition storage keys (`s3Key`, `thumbnailS3Key`, `mediumS3Key`, as existing DTOs return them; amended from "rendition URLs" at plan-phase on 2026-12-16 by user decision, no URL builder or new config key), uploadedAt, `openReportCount`. No reporter fields (Phase 22 D-14).

### Approve / remove semantics
- **D-08:** `POST /api/admin/photos/{type}/{photoId}/approve` (`type` = `user` | `cat`, same convention as Phase 21 remove). **Reason optional**, idempotent: approving an already-approved photo is a no-op (no audit row); a `REMOVED` photo returns 409. Otherwise sets `APPROVED` + reviewer fields and writes an `AdminAuditService` row in the same transaction (new `AdminAuditAction`).
- **D-09:** Removal from the queue **reuses the Phase 21 endpoint** `POST /api/admin/photos/{type}/{photoId}/remove` (mandatory reason + reasonCode, notice, quarantine). No new queue-scoped route; removed photos leave the queue by the `ACTIVE` filter.
- **D-10:** Approve/remove **never auto-resolve reports** (consistent with Phase 22 D-11). An approved photo with open reports stays in the reports queue until an admin resolves them (outcome `PHOTO_REMOVED` / `NO_ACTION`). Approve is not blocked by open reports.

### Queue-depth metric
- **D-11:** Micrometer gauge `photo.review.queue.depth` tagged `type=user|cat` and `reported=true|false` (low cardinality); sum = total depth.
- **D-12:** Values are **cached**: a scheduled job (alongside `common/scheduling`) runs the count queries every ~30–60s (planner picks) into atomics read by the gauges, so scrapes never hit the DB.
- **D-13:** Register via `MeterRegistry` only; **no new Prometheus dependency**. Planner verifies which `/actuator` endpoints are exposed and how they are secured today and wires only what is needed to read the metric.

### Cross-cutting (carried forward, not re-asked)
- **D-14:** Admin mutations audit in the same transaction under `/api/admin/**` with admin JWT (Phase 19). Photo visibility to users is unchanged by review state (PENDING_REVIEW photos are fully visible). Migrations continue after V30.

### Claude's Discretion
Column/index names, enum storage, cursor format and page size, scrape-refresh interval, DTO field names, new `AdminAuditAction` names, error codes, whether the count queries use one grouped query, test layout.

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Planning
- `.planning/ROADMAP.md` §Phase 23 — goal and 4 success criteria
- `.planning/REQUIREMENTS.md` — ADM-02, PHOTO-02 (also ADM-04, PHOTO-04, ADM-07 as dependencies)
- `.planning/phases/19-admin-identity-audit/19-CONTEXT.md` — audit-in-transaction, keyset pagination, admin routes
- `.planning/phases/21-admin-actions-user-notices/21-CONTEXT.md` — photo removal route, REMOVED semantics, quarantine
- `.planning/phases/22-reports-triage/22-CONTEXT.md` — photo reports (`photo_type`/`photo_id`), report statuses, no auto-resolve

### Existing code
- `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt`, `cat/service/CatPhotoService.kt` — confirm → ACTIVE transition (queue entry point)
- `src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt` and the user photo entity — status + removal columns to extend
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt` — Phase 21 remove
- `src/main/kotlin/com/catspell/api/admin/report/ReportQueueQueryService.kt`, `ReportGroupSql.kt` — keyset/SQL pattern to mirror
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt`, `AdminAuditAction.kt`
- `src/main/kotlin/com/catspell/api/moderation/model/Report.kt` — `photoType`, `photoId`
- `src/main/kotlin/com/catspell/api/common/scheduling/` — scheduled job conventions
- `src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql`, `V30__reports_triage.sql`

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- Phase 22 keyset/grouped SQL (`ReportQueueQueryService`) for the cursor and report-count join.
- `AdminAuditService` in-transaction audit; Phase 21 photo removal service for the remove path.
- `common/scheduling` jobs for the metric refresh.

### Established Patterns
- Photo status lifecycle `PENDING` → `ACTIVE` (→ `REMOVED`); readers filter on ACTIVE.
- Config via `@Value` (no `@ConfigurationProperties`); Flyway migrations, next is V31.
- `spring-boot-starter-actuator` is present; no Micrometer meters are registered anywhere yet.

### Integration Points
- Photo confirm paths set `review_status`; queue query UNIONs both photo tables left-joined to open photo reports.
- New admin controller beside `admin/action` or `admin/report`.

</code_context>

<specifics>
## Specific Ideas

No specific requirements — open to standard approaches.

</specifics>

<deferred>
## Deferred Ideas

None — discussion stayed within phase scope. (Pre-approval gate, AI auto-screening and moderator/admin role split remain out of scope per REQUIREMENTS.md.)

</deferred>

---

*Phase: 23-Photo Review Queue*
*Context gathered: 2026-12-16*
