# Phase 21: Admin Actions & User Notices - Context

**Gathered:** 2026-12-13
**Status:** Ready for planning

<domain>
## Phase Boundary

Admins can suspend (finite), ban, lift, warn, and remove a user or cat photo, each with a mandatory reason. Affected users are notified by email (plus push where device tokens exist) with the reason and how to contest, never revealing the reporter. Notices send async after commit and never roll back the action. Enforcement (Phase 20) and admin auth/audit (Phase 19) already exist; this phase adds the admin-facing actions, warning persistence, photo removal/quarantine, and notices. Reports triage (Phase 22) and the photo review queue (Phase 23) are out of scope.

</domain>

<decisions>
## Implementation Decisions

### Admin action API
- **D-01:** Routes are resource-oriented under the admin namespace: `POST /api/admin/users/{id}/suspend|ban|lift|warn` and `POST /api/admin/photos/{type}/{photoId}/remove` (`type` = `user` | `cat`).
- **D-02:** Suspension length is an explicit `durationDays` in the body; the server computes `endsAt` from the injected `Clock` (no client timestamps). A sane maximum is enforced (planner picks, e.g. 365) and must be ≥ 1.
- **D-03:** Every sanction/warn body requires both `reasonCode` (existing `SanctionReasonCode` enum) and a mandatory free-text `reason`. The free text is stored as `reasonText` and as the audit reason, and is what the user is told. It is subject to the existing 1000-char cap. Photo removal also requires a reason (and a reasonCode).
- **D-04:** `lift` lifts every open sanction (existing `SanctionService.lift`) and is idempotent: lifting a user with nothing open returns a no-op result and writes no audit row. Suspend stacks: suspending an already-suspended user appends a new row. Ban on an already-banned user returns the existing BAN (already implemented in `SanctionService.ban`).
- **D-05:** Every action writes its audit row in the same transaction as the mutation via the Phase 19 `AdminAuditService` (new `AdminAuditAction` entries), per Phase 19 D-08/D-09.

### Warnings
- **D-06:** Warnings persist in a new append-only `user_warnings` table (migration V29): user id, admin id, reason code, reason text, nullable `report_id`, created_at. An audit row is also written. No access change. Phase 22 can reference a warning as a report outcome.
- **D-07:** Warn uses the same `reasonCode` + mandatory `reason` model as sanctions, has no limits (allowed on any user including already-sanctioned ones), and has no auto-escalation.

### Notices
- **D-08:** Notices fire for exactly: photo removal, warn, suspend, ban (ADM-06). No notice on lift.
- **D-09:** Notice content: action taken, `reasonCode` label, the admin's free-text reason, end date for suspensions, and how to contest. Never any reporter identity or report id.
- **D-10:** "How to contest" is a configurable support email (`app.moderation.appeal-email`); the notice asks the user to write to it quoting a reference id. No appeal flow or URL in this phase. Property is required at startup (no silent blank).
- **D-11:** Delivery is async after commit, swallow-logged, no outbox: `@Async` + `@TransactionalEventListener(AFTER_COMMIT)` like `ReportNotificationListener`/`PushNotificationListener`, events carry ids/precomputed strings only. Failures log kind only (no PII), and never roll back the action (NOTE-02). A failed send is not retried. — **Reversibility:** reversible — an outbox can be added later behind the same event.
- **D-12:** Notice push goes to device tokens even for a suspended/banned user: Phase 20 D-10 kept device tokens and only skips match/message pushes, so notice pushes are exempt from that skip. Email goes to the account email.

### Photo removal & quarantine
- **D-13:** Removal sets `status = REMOVED` on `user_photos` / `cat_photos` (existing column) plus new `removed_at`, `removed_by_admin_id`, removal reason, and a `quarantine_state` (e.g. PENDING/DONE). Rows are kept (not hard-deleted). Readers already filter on ACTIVE, so the photo disappears everywhere and stops counting toward the upload cap (PHOTO-04); planner must verify every read path and the cap count filter on ACTIVE. — **Reversibility:** costly — migration plus all photo read paths depend on the status semantics.
- **D-14:** Quarantine is a separate private bucket (`storage.s3.quarantine-bucket`, created without the public-read policy that `StorageService` applies to the main bucket). A prefix in the public bucket is not private.
- **D-15:** After commit, an async step copies each of the photo's objects (original, medium, thumbnail — three keys) into the quarantine bucket, then deletes the public keys. A scheduled sweeper retries rows with `quarantine_state = PENDING`. Copy and delete are idempotent and a copy must succeed before its delete. Public URLs stop resolving once public keys are deleted; the DB row is hidden immediately regardless of S3 state.
- **D-16:** No renumbering of `display_order` on removal. The first ACTIVE photo by order is primary. The user may re-upload since the cap is freed.

### Claude's Discretion
Exact audit action names, DTO field names, max suspension days, error codes for validation failures, reference-id format in notices, email/push copy and template structure (follow `ReportEmailRenderer` conventions), quarantine key layout and sweeper cadence/batch size, how the quarantine S3 client/bucket is wired, and test layout.

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Planning docs
- `.planning/ROADMAP.md` §Phase 21 — goal and 5 success criteria
- `.planning/REQUIREMENTS.md` — SANC-01, SANC-07, ADM-04, PHOTO-04, ADM-06, NOTE-02
- `.planning/phases/19-admin-identity-audit/19-CONTEXT.md` — audit row contract (D-08/D-09), mandatory reason, admin routes/JWT
- `.planning/phases/20-sanction-enforcement/20-CONTEXT.md` — sanction semantics (D-04/D-05/D-07/D-09/D-10), append-only, enforcement already live

### Existing code to extend
- `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt` — suspend/ban/lift already implemented
- `src/main/kotlin/com/catspell/api/moderation/model/SanctionReasonCode.kt`, `UserSanction.kt`, `UserSanctionRepository.kt`
- `src/main/kotlin/com/catspell/api/moderation/event/ReportNotificationListener.kt` — async AFTER_COMMIT notification pattern
- `src/main/kotlin/com/catspell/api/admin/audit/AdminAuditService.kt`, `AdminAuditAction.kt` — audit writer
- `src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt` — existing admin action controller pattern
- `src/main/kotlin/com/catspell/api/email/service/EmailSender.kt` — `EmailMessage`, `sendLogged`
- `src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt`, `push/event/PushEvents.kt`
- `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt`, `StorageService.kt`, `cat/service/CatPhotoService.kt` — photo lifecycle, MAX_PHOTOS cap, S3 operations
- `src/main/resources/db/migration/V5__create_user_photos.sql`, `V7__create_cat_photos.sql`, `V25__add_medium_s3_key_to_photos.sql`, `V27`, `V28` — schema; next migration is V29

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `SanctionService.suspend/ban/lift`: transactional, append-only, publishes `SanctionChangedEvent`; takes `reasonCode`, `reasonText`, `reportId`.
- `AdminAuditService`: same-transaction audit writer with mandatory reason.
- `EmailSender.sendLogged` + renderer pattern (`ReportEmailRenderer`); `ReportNotificationListener` as the async AFTER_COMMIT template.
- `StorageService`: `deleteObject`, `getObject`, `putObject`, `objectExists`; needs copy support and a second (private) bucket.
- `user_photos` / `cat_photos` already have `status`, `s3_key`, `thumbnail_s3_key`, and (V25) a medium key.

### Established Patterns
- Events carry ids/strings only, listeners are `@Async` + AFTER_COMMIT and swallow-log failures.
- Admin routes under `/api/admin/**` use the admin JWT chain; mutations require a reason and audit in-transaction.
- Config via `@Value` / `@ConditionalOnProperty` (no `@ConfigurationProperties`).
- Migrations are Flyway, next is V29.

### Integration Points
- New admin controller(s) calling `SanctionService`, a new warning service, and a photo-removal service.
- `PhotoService` / `CatPhotoService` cap counts and all photo read paths (profile, discovery, matches, chat DTOs) must exclude REMOVED.
- Notice listener consumes new events and uses `EmailSender` + `PushNotificationService`.
- Scheduled quarantine sweeper alongside existing `common/scheduling`.

</code_context>

<specifics>
## Specific Ideas

No specific requirements — open to standard approaches.

</specifics>

<deferred>
## Deferred Ideas

- Notice on lift ("restriction lifted") — beyond ADM-06; could be added later.
- Persisted notice outbox with retry/delivery status — only if best-effort delivery proves insufficient.
- In-product appeal flow or appeal URL — current contest path is a support email.
- Auto-escalation from warnings to suspension — out of scope.

</deferred>

---

*Phase: 21-admin-actions-user-notices*
*Context gathered: 2026-12-13*
