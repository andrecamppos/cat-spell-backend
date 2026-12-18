# Phase 21: Admin Actions & User Notices - Research

**Researched:** 2026-12-13
**Domain:** Spring Boot 4 / Kotlin admin moderation actions, append-only warnings, S3 quarantine, async after-commit notices
**Confidence:** HIGH (codebase-grounded; the only non-codebase facts are the S3 CopyObject API and MinIO behaviour)

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

**Admin action API**
- **D-01:** Routes are resource-oriented under the admin namespace: `POST /api/admin/users/{id}/suspend|ban|lift|warn` and `POST /api/admin/photos/{type}/{photoId}/remove` (`type` = `user` | `cat`).
- **D-02:** Suspension length is an explicit `durationDays` in the body; the server computes `endsAt` from the injected `Clock` (no client timestamps). A sane maximum is enforced (planner picks, e.g. 365) and must be >= 1.
- **D-03:** Every sanction/warn body requires both `reasonCode` (existing `SanctionReasonCode` enum) and a mandatory free-text `reason`. The free text is stored as `reasonText` and as the audit reason, and is what the user is told. It is subject to the existing 1000-char cap. Photo removal also requires a reason (and a reasonCode).
- **D-04:** `lift` lifts every open sanction (existing `SanctionService.lift`) and is idempotent: lifting a user with nothing open returns a no-op result and writes no audit row. Suspend stacks: suspending an already-suspended user appends a new row. Ban on an already-banned user returns the existing BAN (already implemented in `SanctionService.ban`).
- **D-05:** Every action writes its audit row in the same transaction as the mutation via the Phase 19 `AdminAuditService` (new `AdminAuditAction` entries), per Phase 19 D-08/D-09.

**Warnings**
- **D-06:** Warnings persist in a new append-only `user_warnings` table (migration V29): user id, admin id, reason code, reason text, nullable `report_id`, created_at. An audit row is also written. No access change. Phase 22 can reference a warning as a report outcome.
- **D-07:** Warn uses the same `reasonCode` + mandatory `reason` model as sanctions, has no limits (allowed on any user including already-sanctioned ones), and has no auto-escalation.

**Notices**
- **D-08:** Notices fire for exactly: photo removal, warn, suspend, ban (ADM-06). No notice on lift.
- **D-09:** Notice content: action taken, `reasonCode` label, the admin's free-text reason, end date for suspensions, and how to contest. Never any reporter identity or report id.
- **D-10:** "How to contest" is a configurable support email (`app.moderation.appeal-email`); the notice asks the user to write to it quoting a reference id. No appeal flow or URL in this phase. Property is required at startup (no silent blank).
- **D-11:** Delivery is async after commit, swallow-logged, no outbox: `@Async` + `@TransactionalEventListener(AFTER_COMMIT)` like `ReportNotificationListener`/`PushNotificationListener`, events carry ids/precomputed strings only. Failures log kind only (no PII), and never roll back the action (NOTE-02). A failed send is not retried. - **Reversibility:** reversible - an outbox can be added later behind the same event.
- **D-12:** Notice push goes to device tokens even for a suspended/banned user: Phase 20 D-10 kept device tokens and only skips match/message pushes, so notice pushes are exempt from that skip. Email goes to the account email.

**Photo removal & quarantine**
- **D-13:** Removal sets `status = REMOVED` on `user_photos` / `cat_photos` (existing column) plus new `removed_at`, `removed_by_admin_id`, removal reason, and a `quarantine_state` (e.g. PENDING/DONE). Rows are kept (not hard-deleted). Readers already filter on ACTIVE, so the photo disappears everywhere and stops counting toward the upload cap (PHOTO-04); planner must verify every read path and the cap count filter on ACTIVE. - **Reversibility:** costly - migration plus all photo read paths depend on the status semantics.
- **D-14:** Quarantine is a separate private bucket (`storage.s3.quarantine-bucket`, created without the public-read policy that `StorageService` applies to the main bucket). A prefix in the public bucket is not private.
- **D-15:** After commit, an async step copies each of the photo's objects (original, medium, thumbnail - three keys) into the quarantine bucket, then deletes the public keys. A scheduled sweeper retries rows with `quarantine_state = PENDING`. Copy and delete are idempotent and a copy must succeed before its delete. Public URLs stop resolving once public keys are deleted; the DB row is hidden immediately regardless of S3 state.
- **D-16:** No renumbering of `display_order` on removal. The first ACTIVE photo by order is primary. The user may re-upload since the cap is freed.

### Claude's Discretion
Exact audit action names, DTO field names, max suspension days, error codes for validation failures, reference-id format in notices, email/push copy and template structure (follow `ReportEmailRenderer` conventions), quarantine key layout and sweeper cadence/batch size, how the quarantine S3 client/bucket is wired, and test layout.

### Deferred Ideas (OUT OF SCOPE)
- Notice on lift ("restriction lifted") - beyond ADM-06; could be added later.
- Persisted notice outbox with retry/delivery status - only if best-effort delivery proves insufficient.
- In-product appeal flow or appeal URL - current contest path is a support email.
- Auto-escalation from warnings to suspension - out of scope.
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| SANC-01 | Admin can suspend (finite), ban, lift; append-only `user_sanctions` | `SanctionService.suspend/ban/lift` already exist and are append-only; this phase adds an audited admin wrapper + controller (see Architecture, Pitfalls 3, 4) |
| SANC-07 | Admin can warn (notice + audit, no access change) | New `user_warnings` table (V29), `WarningService`, notice event (Pattern 4) |
| ADM-04 | Admin can remove a photo: hidden everywhere incl. renditions, three S3 objects copied to private quarantine, public keys deleted after commit with retries | `PhotoRemovalService` + `PhotoQuarantineService` + sweeper (Patterns 5, 6); all read paths already filter ACTIVE (verified, Pitfall 1) |
| PHOTO-04 | Removed photo does not count toward upload cap | Cap counts are `ACTIVE` + `PENDING` only (verified); REMOVED is excluded automatically |
| ADM-06 | Email (+ push where tokens) for photo removal, warning, suspension, ban; states reason + how to contest; never the reporter | `ModerationNoticeListener` + `ModerationNoticeEmailRenderer` + new gate-exempt push method (Pattern 4, Pitfalls 5, 6) |
| NOTE-02 | Notices async after commit; failure never rolls back | `@Async` + `@TransactionalEventListener(AFTER_COMMIT)`, swallow-log (Pattern 4) |
</phase_requirements>

## Summary

Almost everything this phase needs already exists and was read in this session. `SanctionService` already implements transactional append-only `suspend`, `ban` and `lift`; `AdminAuditService.record` is `Propagation.MANDATORY` so an audited wrapper must open the transaction; `EmailSender.sendLogged`, `PushSendService` and the `@Async` + `AFTER_COMMIT` listener pattern are in place; every photo read path and both cap counts already filter on `status = "ACTIVE"`. The new work is: an orchestrating admin action service plus controller, a `user_warnings` table, REMOVED-photo columns, a private quarantine bucket with copy-then-delete and a sweeper, a notice event/listener/renderer, and a gate-exempt push method.

The non-obvious risks are all "existing code that does not know about REMOVED": the owner-facing `deletePhoto` and `CatProfileService.deleteCatProfile` would hard-delete or touch tombstone rows; `SanctionService.ban` returns the existing BAN without telling the caller it was a no-op (so a naive wrapper would audit and email twice); `suspend` does not check the user exists (FK violation = 500); `PushNotificationService` private fan-out is only reachable behind the restricted-user gate; and the existing test suite has three drift guards (audit coverage table, docs/openapi route list, audit-action docs) that will fail the build until updated.

**Primary recommendation:** Add one `@Transactional` orchestrator in `admin/action/` (lock user row, call existing services, write audit row, publish ONE notice event) and one separate photo-removal service; keep `SanctionService` unchanged and notice-free; keep all notice and quarantine side effects behind `AFTER_COMMIT` async listeners; add a Flyway-based V29 migration test because the default test schema is Hibernate `create-drop`.

## Project Constraints (from AGENTS.md; no CLAUDE.md exists)

- Podman, not Docker: `podman compose up -d` for Postgres + MinIO. [VERIFIED: AGENTS.md]
- Kotlin 2.4 / JVM 17, Spring Boot 4.0.6, PostgreSQL 16 + PostGIS 3.4, Flyway. [VERIFIED: AGENTS.md; build.gradle.kts `id("org.springframework.boot") version "4.0.6"`]
- Tests: `./gradlew test`; integration tests use Testcontainers (Postgres + MinIO via `BaseIntegrationTest`). [VERIFIED: AGENTS.md, BaseIntegrationTest.kt]
- Config keys bound via `@Value` / `@ConditionalOnProperty`; NO `@ConfigurationProperties`. [VERIFIED: AGENTS.md]
- User global rule: answer concisely.
- `.planning/config.json`: `security_enforcement: true`, `nyquist_validation: true`, `commit_docs: true`. [VERIFIED: .planning/config.json]

## Architectural Responsibility Map

This is a single-tier backend (Spring Boot API) over Postgres and S3; the meaningful split is inside the backend.

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Admin auth, role check | API / Backend (order-1 admin filter chain, `hasRole("ADMIN")`) | - | Already enforced for every `/api/admin/**` path; new routes inherit it |
| Sanction apply/lift, warning write, photo status flip, audit row | API / Backend (one transaction) | Database (append-only rows, FKs) | Audit must commit atomically with the mutation (`Propagation.MANDATORY`) |
| Photo hiding on every surface | Database / Storage (`status` column read by feed SQL + Kotlin readers) | API / Backend | Row is hidden at commit regardless of S3 state (D-15) |
| Quarantine copy + public delete | API / Backend (async after commit + scheduled sweeper) | Storage (private bucket) | Needs retry; S3 I/O must never run inside the DB transaction |
| Notice delivery (email, push) | API / Backend (async AFTER_COMMIT listener) | External providers (Resend, FCM) | Best-effort, never rolls back the action (NOTE-02) |
| Validation of reason / duration | API / Backend (Jakarta validation on request DTO) | - | Existing admin DTO pattern |

## Standard Stack

No new dependencies. Everything required is already on the classpath. [VERIFIED: build.gradle.kts]

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| Spring Boot | 4.0.6 | Web, JPA, security, `@Async`, `@TransactionalEventListener`, `@Scheduled` | Project stack; `@EnableAsync` is on `CatSpellApplication`, `@EnableScheduling` on `SchedulingConfig` |
| AWS SDK v2 `software.amazon.awssdk:s3` | 2.25.60 | `S3Client.copyObject`, `headObject`, `deleteObject`, `createBucket` | Already used by `StorageService`. `CopyObjectRequest.Builder` has `sourceBucket`, `sourceKey`, `destinationBucket`, `destinationKey` [VERIFIED: `javap` on s3-2.25.60.jar from the Gradle cache] |
| Flyway | via `spring-boot-flyway` + `flyway-core` | V29 migration | Existing; V28 is the latest migration [VERIFIED: `ls src/main/resources/db/migration`] |
| `org.springframework.web.util.HtmlUtils` | spring-web 7.0.7 | HTML-escape admin free text in the email body | Class present in the resolved spring-web jar [VERIFIED: `jar tf` on spring-web-7.0.7.jar] |
| MockK 1.13.11 + Awaitility | in `testImplementation` / transitively | Mock `EmailSender`, await async listeners | Existing pattern in `ReportNotificationIntegrationTest` (uses `org.awaitility.Awaitility.await`) |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| Same `S3Client` bean for both buckets | A second `S3Client` | Same endpoint/credentials, only the bucket differs; a second client buys nothing |
| `status = REMOVED` on existing column (locked D-13) | Separate `moderation_status` column (FEATURES.md suggestion) | Locked decision wins; note Phase 23 must not assume a separate moderation column |
| Outbox for notices | - | Deferred (D-11) |

**Installation:** none.

## Package Legitimacy Audit

No external packages are added by this phase; all libraries are existing dependencies. No `gsd-tools query package-legitimacy check` run is needed.

**Packages removed due to [SLOP] verdict:** none
**Packages flagged as suspicious [SUS]:** none

## Architecture Patterns

### System Architecture Diagram

```
Operator panel
   |  POST /api/admin/users/{id}/{suspend|ban|lift|warn}   POST /api/admin/photos/{user|cat}/{photoId}/remove
   v
Order-1 admin filter chain (admin JWT, live session, ROLE_ADMIN)  --> 401/403 before body is read
   v
AdminModerationController  (@Valid body; principal from @AuthenticationPrincipal; meta from AdminRequestMetaResolver)
   v
AdminModerationActions  (@Transactional -- ONE transaction)
   |-- userRepository.lockById(userId)  -> empty => 404 (also serializes with SanctionService.ban)
   |-- no-op checks (lift: nothing open; ban: open BAN exists; photo: already REMOVED) -> return, NO audit, NO event
   |-- SanctionService.suspend/ban/lift  |  WarningService.warn  |  PhotoRemovalService.remove
   |-- AdminAuditService.record(...)  (MANDATORY propagation: same tx)
   |-- eventPublisher.publishEvent(ModerationNoticeEvent)  [+ PhotoQuarantineRequestedEvent for photos]
   v
COMMIT  (the DB row is final: sanction/warning/REMOVED status + audit row)
   |
   +--> SanctionEnforcementListener (sync AFTER_COMMIT, existing: gate evict + close STOMP)
   +--> ModerationNoticeListener (@Async AFTER_COMMIT) -> userRepository.findById -> email via EmailSender.sendLogged
   |                                                      + PushNotificationService.notifyModerationNotice (no gate)
   +--> PhotoQuarantineListener (@Async AFTER_COMMIT) -> PhotoQuarantineService.quarantine(photo)
                                                              for each of 3 keys: copy -> quarantine bucket, then delete public key
                                                              then short tx: quarantine_state = DONE
   PhotoQuarantineSweeper (@Scheduled) --> rows with quarantine_state = PENDING and removed_at older than N min --> same service
```

### Recommended Project Structure
```
src/main/kotlin/com/catspell/api/
├── admin/action/AdminModerationActions.kt        # @Transactional orchestrator: lock, no-op checks, service call, audit, event
├── admin/audit/AdminAuditAction.kt               # + USER_SUSPENDED, USER_BANNED, SANCTIONS_LIFTED, USER_WARNED, PHOTO_REMOVED
├── moderation/controller/AdminModerationController.kt   # the 5 routes (users + photos), DTOs in moderation/model/AdminModerationDtos.kt
├── moderation/model/UserWarning.kt, UserWarningRepository.kt
├── moderation/service/WarningService.kt          # append-only insert
├── moderation/service/PhotoRemovalService.kt     # flips status on user_photos / cat_photos, resolves owner
├── moderation/service/PhotoQuarantineService.kt  # copy-then-delete, idempotent; markDone in its own short tx
├── moderation/event/ModerationNoticeEvents.kt    # ModerationNoticeEvent, PhotoQuarantineRequestedEvent
├── moderation/event/ModerationNoticeListener.kt  # @Async AFTER_COMMIT: email + push, swallow-log
├── moderation/event/PhotoQuarantineListener.kt   # @Async AFTER_COMMIT
├── email/service/ModerationNoticeEmailRenderer.kt
├── common/scheduling/PhotoQuarantineSweeper.kt   # beside PendingPhotoCleanupJob
├── push/service/PushNotificationService.kt       # + notifyModerationNotice (gate-exempt)
├── profile/model/UserPhoto.kt, cat/model/CatPhoto.kt   # + removal columns
└── profile/service/StorageService.kt             # (unchanged; quarantine bucket gets its own class, see Pattern 6)
src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql
```
Controller placement follows precedent: `InviteAdminController` lives in the domain package (`invite/controller`) and calls `admin/action/AdminOperatorActions`. [VERIFIED: InviteAdminController.kt imports `com.catspell.api.admin.action.AdminOperatorActions`]

### Pattern 1: Audited admin wrapper (copy `AdminOperatorActions`)
**What:** One `@Transactional` method per action; run the domain call inside it, then `auditService.record(...)`. Business rejections throw BEFORE the audit write, leaving no row (only auth events carry FAILURE, assumption A8 in Phase 19). [VERIFIED: AdminOperatorActions.kt class doc]
**Request DTOs** copy the nullable-with-default validation style so a missing field is a 400 with `violations`, not a deserialization error:
```kotlin
// Source: pattern from src/main/kotlin/com/catspell/api/admin/account/AdminAccountDtos.kt (AdminActionRequest)
data class SuspendUserRequest(
    @field:NotNull val reasonCode: SanctionReasonCode? = null,
    @field:NotBlank @field:Size(max = 1000) val reason: String? = null,
    @field:NotNull @field:Min(1) @field:Max(365) val durationDays: Int? = null
)
data class LiftSanctionRequest(@field:NotBlank @field:Size(max = 1000) val reason: String? = null)  // no reasonCode on lift
```
An unknown `reasonCode` string becomes `HttpMessageNotReadableException` -> 400 "Malformed or missing request body" via `GlobalExceptionHandler`. [VERIFIED: GlobalExceptionHandler.kt `handleHttpMessageNotReadable`]
**Audit row shape:** `targetType` max 32 chars, `targetId` max 64, `reason` max 1000 (writer truncates). Use `USER` + userId; `USER_PHOTO` / `CAT_PHOTO` + photoId (36 chars). Put non-secret ids in `details` (`sanctionId=...; reasonCode=...; endsAt=...`); never a reporter id or report id. [VERIFIED: AdminAuditService.kt constants `MAX_TARGET_TYPE = 32`, `MAX_TARGET_ID = 64`, `MAX_REASON = 1000`]

### Pattern 2: No-op detection (lift and ban)
`SanctionService.lift` returns `Int` (0 = nothing open, nothing published) so the wrapper skips audit/notice on 0. `SanctionService.ban` returns the existing open BAN with nothing written, but the return type cannot say "no-op". Recommended: in the wrapper, call `userRepository.lockById(userId)` first (the row lock is held to end of transaction and `ban` re-takes it re-entrantly), then check `userSanctionRepository.findOpenByUserIds(listOf(userId), clock.instant()).any { it.type == SanctionType.BAN }`; if true return `alreadyBanned = true` with no audit/notice, else call `ban`. This leaves `SanctionService` signatures (used by Phase 20 tests via `SanctionActions`) untouched.

### Pattern 3: Suspend wrapper specifics
`endsAt = clock.instant().plus(Duration.ofDays(durationDays.toLong()))` using the injected `Clock` bean (`AdminClockConfig` defines `Clock.systemUTC()`; tests swap a `@Primary` `MutableClock`). [VERIFIED: AdminClockConfig.kt] `SanctionService.suspend` itself `require`s `endsAt` strictly in the future, which `durationDays >= 1` guarantees.

### Pattern 4: Notice event, listener, renderer
- One event type: `ModerationNoticeEvent(userId, kind (PHOTO_REMOVED|WARNING|SUSPENSION|BAN), referenceId: UUID, reasonCode: String, reasonText: String, endsAt: Instant?)`. IDs and strings only, no JPA entities, no email address (resolve the address in the listener). Reference id = the record's own UUID (sanction id / warning id / photo id), never a report id.
- Publish from the admin wrapper (inside the transaction), NOT from `SanctionService`: this keeps lift silent (D-08), keeps the ban no-op silent, and lets Phase 22 reuse the same wrapper.
- Listener copies `ReportNotificationListener`: `@Async` + `@TransactionalEventListener(phase = AFTER_COMMIT)`, one `try/catch (e: Exception)` around email and a separate one around push so an email failure does not skip the push; log kind and ids only, never the address or text.
```kotlin
// Source: pattern from moderation/event/ReportNotificationListener.kt
@Async
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
fun onNotice(event: ModerationNoticeEvent) {
    val email = userRepository.findById(event.userId).orElse(null)?.email ?: return
    try { emailSender.sendLogged(renderer.render(email, event, appealEmail), "moderation-notice") }
    catch (e: Exception) { log.warn("Moderation notice email failed: kind={}", event.kind) }
    try { pushNotificationService.notifyModerationNotice(event.userId, payload) }
    catch (e: Exception) { log.warn("Moderation notice push failed: kind={}", event.kind) }
}
```
- Renderer follows `ReportEmailRenderer` (a `@Component` returning `EmailMessage(to, subject, htmlBody, textBody)`), but MUST `HtmlUtils.htmlEscape` every interpolated value in the HTML part (admin free text, reason label, reference id). `ReportEmailRenderer` does not escape (its `${event.details}` is raw); do not copy that part.
- Map `SanctionReasonCode` to a user-facing label with an exhaustive `when` (compiler-enforced if a code is added). Codes: `HARASSMENT, SPAM, FAKE_PROFILE, INAPPROPRIATE_CONTENT, TERMS_VIOLATION, OTHER`. [VERIFIED: SanctionReasonCode.kt:3-10, quoted: `HARASSMENT, SPAM, FAKE_PROFILE, INAPPROPRIATE_CONTENT, TERMS_VIOLATION, OTHER`]
- Email content (D-09): what happened, reason label, admin's text, end date (suspension only, format as ISO UTC instant), "to contest, email {appeal-email} quoting reference {id}". Subject is fixed text per kind (no user text in the subject: header-injection and spam-filter hygiene).
- Push: add `PushNotificationService.notifyModerationNotice(userId, payload)` which calls the existing private `pushToAllDevices` WITHOUT the `accountAccessGate.isRestricted` check. `PushPayload(title, body, data = mapOf("type" to "moderation_notice", "kind" to ...))`. Recommended copy omits the free-text reason (lock-screen privacy) and carries action + reason label + "details and how to contest were emailed to you" + the appeal address. `FcmPushProvider.buildMessage` only sets a channel for `"message"` and `"match"` types, so a new `type` falls through to the platform default channel; do not add a channel id unless the mobile app creates it. [VERIFIED: FcmPushProvider.kt `when (payload.data["type"])`]

### Pattern 5: Photo removal (DB transaction)
`PhotoRemovalService.remove(kind, photoId, adminId, reasonCode, reasonText)` inside the wrapper transaction:
1. `findById` (not the owner-scoped finder); missing -> `ResourceNotFoundException` (404).
2. Resolve owner: `UserPhoto.user.id` / `CatPhoto.catProfile.user.id` (both lazy ManyToOne, fine inside the transaction). The notice goes to the user (cat photo: the cat's owner).
3. Status rules (recommended): `ACTIVE` -> remove. Already `REMOVED` -> no-op result (no audit, no notice, consistent with D-04 lift). `PENDING` -> 409 (no renditions exist yet; owner's `confirmUpload` would still work, so do not tombstone it). Strings are the raw column values `"ACTIVE"`, `"PENDING"`, new `"REMOVED"` (column is `status VARCHAR(20)` with no CHECK, so `REMOVED` needs no schema change). [VERIFIED: V5__create_user_photos.sql `status VARCHAR(20) NOT NULL DEFAULT 'PENDING'`; PhotoService.kt:114 `photo.status = "ACTIVE"`]
4. Set `status = "REMOVED"`, `removedAt = clock.instant()`, `removedByAdminId`, `removalReasonCode`, `removalReason`, `quarantineState = "PENDING"`. Do NOT touch `displayOrder` (D-16) and do NOT null the key columns (the sweeper needs them).
5. Publish `PhotoQuarantineRequestedEvent(kind, photoId)` + the notice event.

### Pattern 6: Quarantine bucket, copy-then-delete, sweeper
- **Wiring (discretion, recommended):** a new `PhotoQuarantineService` that injects the existing `S3Client`, `@Value("\${storage.s3.bucket}")` (source) and `@Value("\${storage.s3.quarantine-bucket}")`. `@PostConstruct` creates the quarantine bucket if missing (same try/catch-and-warn shape as `StorageService.createBucketIfNotExists`) and NEVER calls `putBucketPolicy`. Do not reuse `StorageService` (its `@PostConstruct` applies the public-read policy to its one bucket, and it is hard-wired to that bucket). [VERIFIED: StorageService.kt `setPublicReadPolicy` with `"Principal": "*"`, `"Action": "s3:GetObject"`]
- **Key layout (recommended):** quarantine key = the same key as the public key (`photos/{userId}/{uuid}.{ext}`, `thumbnails/{userId}/{photoId}.jpg`, `PhotoRenditions.userMediumKey(...)`, `cats/{catId}/{uuid}.{ext}`, `thumbnails/cats/{catId}/{photoId}.jpg`, `PhotoRenditions.catMediumKey(...)`). Keys are UUID-based and never reused, so copy is naturally idempotent and no new key columns are needed; evidence stays identifiable even if the DB row is later cascaded away.
- **Per-key algorithm** (original, thumbnail, medium; skip null keys): `copyObject(src=public,key -> dst=quarantine,key)`; on `NoSuchKeyException` check `headObject` on quarantine: exists -> already copied, continue; missing in both -> log warn and treat as done (nothing left to preserve, avoids an infinite retry loop); then `deleteObject(public,key)` (S3 delete of a missing key succeeds). Only after all keys: short `@Transactional` update `quarantine_state = 'DONE'` (+ optional `quarantined_at`). Never hold the DB transaction open across S3 I/O.
- **Sweeper:** `@Scheduled(initialDelayString/fixedDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}")` in `common/scheduling/` next to `PendingPhotoCleanupJob` (copy its try/catch-log shape and property-with-default style). Query rows `quarantine_state = 'PENDING' AND removed_at < now - 2 min` in both tables, bounded batch (e.g. 50), process each in its own try/catch. The 2 min grace avoids racing the immediate AFTER_COMMIT attempt; because every step is idempotent a race is still safe (a losing copy sees `NoSuchKey`, finds the quarantine copy, continues). [VERIFIED: PendingPhotoCleanupJob.kt pattern; `SchedulingConfig` carries `@EnableScheduling`]
- Add a partial index `WHERE quarantine_state = 'PENDING'` on both tables. Production is a single instance today (docs assumption A11), so no `SKIP LOCKED` is required; idempotency covers an accidental overlap.

### Pattern 7: V29 migration (sketch, Claude's discretion on names)
```sql
CREATE TABLE user_warnings (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID          NOT NULL REFERENCES users(id),          -- no ON DELETE: history is never hard-deleted (as V27)
    admin_id    UUID          NOT NULL REFERENCES admins(id),
    reason_code VARCHAR(32)   NOT NULL,
    reason_text VARCHAR(1000) NOT NULL,
    report_id   UUID REFERENCES reports(id) ON DELETE SET NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_user_warnings_user ON user_warnings (user_id, created_at DESC);
-- optional: BEFORE UPDATE OR DELETE trigger mirroring admin_audit_log_immutable() in V26 (do NOT add a BEFORE TRUNCATE trigger; see Pitfall 9)

ALTER TABLE user_photos ADD COLUMN removed_at TIMESTAMPTZ, ADD COLUMN removed_by_admin_id UUID REFERENCES admins(id),
    ADD COLUMN removal_reason_code VARCHAR(32), ADD COLUMN removal_reason VARCHAR(1000), ADD COLUMN quarantine_state VARCHAR(10);
-- same five columns on cat_photos
CREATE INDEX idx_user_photos_quarantine_pending ON user_photos (removed_at) WHERE quarantine_state = 'PENDING';
CREATE INDEX idx_cat_photos_quarantine_pending  ON cat_photos  (removed_at) WHERE quarantine_state = 'PENDING';
```
`reports(id)` exists (V21) and `admins(id)` exists (V26) [VERIFIED: V27 already references both]. Entity columns must match (`ddl-auto: validate` in main config). [VERIFIED: application.yml `ddl-auto: validate`]

### Anti-Patterns to Avoid
- **Publishing notice events from `SanctionService`:** it would notify on no-op ban and on Phase 22 paths, and mixes concerns; publish from the admin wrapper.
- **S3 I/O inside the DB transaction:** a slow or failed copy would hold the transaction or roll back the removal, violating NOTE-02/D-15.
- **Calling the gated push path for notices:** `notifyMatch`/`notifyMessage` early-return for restricted users; reusing them silently drops exactly the notices this phase must send to suspended/banned users.
- **Putting the quarantine copy behind a prefix in the public bucket:** the public policy is `Principal: *` on `bucket/*`, so a prefix stays world-readable (D-14).
- **Deleting the public key before the copy is confirmed.**

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Audit trail | A second audit table/writer | `AdminAuditService.record` | Mandatory-tx, truncation, DB immutability triggers already exist |
| Sanction apply/lift/denylist/token revocation/match teardown | New sanction logic | Existing `SanctionService.suspend/ban/lift` | Already locked, append-only, publishes gate-eviction event |
| After-commit async delivery | Custom thread pool / outbox | `@Async` + `@TransactionalEventListener(AFTER_COMMIT)` | Matches project pattern; do NOT register an `Executor` bean (see `WaitlistService` comment: it would silently take over every `@Async` listener) |
| Email sending/logging | New sender | `EmailSender.sendLogged` | Never logs address/body; covers disabled-email dev mode (`LoggingEmailSender`) |
| Push fan-out + stale-token pruning | New FCM loop | `PushSendService.send` via `pushToAllDevices` | Already prunes `UNREGISTERED` tokens |
| S3 copy | Download + re-upload bytes | `S3Client.copyObject` | Server-side copy, no memory, atomic per key |
| HTML escaping | Regex/`replace` | `HtmlUtils.htmlEscape` | Correct entity set |
| Admin IP/UA capture | Reading headers directly | `AdminRequestMetaResolver.from(request)` | Uses trusted-proxy-aware resolver |

**Key insight:** this phase is wiring and invariants, not new mechanisms. Every hand-rolled alternative loses an invariant the previous two phases paid for (audit atomicity, gate eviction, trusted IP, token revocation).

## Runtime State Inventory

Not a rename/refactor phase, but it introduces a status value the old code never wrote. Existing-state check:

| Category | Items Found | Action Required |
|----------|-------------|------------------|
| Stored data | Existing `user_photos`/`cat_photos` rows have `status` `ACTIVE`/`PENDING` only; no row is `REMOVED` yet [VERIFIED: grep of main sources found no writer of `REMOVED`] | Migration adds nullable columns; no backfill |
| Live service config | MinIO/S3: quarantine bucket does not exist yet | Created by `@PostConstruct` on startup (code), but in production the S3 credential must be allowed to create/read/write it; document in CONFIGURATION.md |
| OS-registered state | None - verified: no scheduler beyond in-JVM `@Scheduled` | None |
| Secrets/env vars | New env: `MODERATION_APPEAL_EMAIL` (required), `S3_QUARANTINE_BUCKET` | Add to `application.yml`, `.env.example`, `docs/CONFIGURATION.md` |
| Build artifacts | None | None |

## Common Pitfalls

### Pitfall 1: Owner-facing code that touches REMOVED tombstones
**What goes wrong:** `PhotoService.deletePhoto` and `CatPhotoService.deletePhoto` look the row up with `findByIdAndUserId` / `findByIdAndCatProfileId` (no status filter), delete the S3 keys and `repository.delete(photo)`. A user could delete their own REMOVED photo, destroying the removal record and the sweeper's PENDING marker. They also renumber `display_order` over ALL remaining rows (`findByUserIdOrderByDisplayOrderAsc`), including REMOVED ones. `CatProfileService.deleteCatProfile` deletes every photo row of the cat (`findByCatProfileId`) and all three public keys, and the FK is `ON DELETE CASCADE`. [VERIFIED: PhotoService.kt deletePhoto, CatPhotoService.kt deletePhoto, CatProfileService.kt deleteCatProfile, V7 `REFERENCES cat_profiles(id) ON DELETE CASCADE`]
**How to avoid:** owner `deletePhoto` (both services) throws `ResourceNotFoundException` when `status == "REMOVED"` (also recommended in `.planning/research/ARCHITECTURE.md`); renumber only non-REMOVED rows (`filter { it.status != "REMOVED" }`). For `deleteCatProfile`, before the cascade run a best-effort synchronous `PhotoQuarantineService.quarantine` for that cat's REMOVED photos with `quarantine_state = 'PENDING'` (swallow + warn on failure), then let the existing loop run. Residual: if S3 is down at that instant the original is deleted without being preserved; accept and document.
**Warning signs:** a test that removes a photo then calls the owner delete route and expects 404.

### Pitfall 2: Read paths and the cap (verified clean, keep it that way)
Every Kotlin reader filters ACTIVE and both feed SQL branches filter `status = 'ACTIVE'` on photo selection AND on the eligibility `EXISTS`. [VERIFIED: ChatService.kt:215-221, MatchService.kt:129-135, BlockService.kt:61-63, DiscoveryService.kt:132-139 and 174-181, SwipeRepository.kt `cph.status = 'ACTIVE'` / `uph.status = 'ACTIVE'`, `EXISTS (SELECT 1 FROM user_photos uph2 ... uph2.status = 'ACTIVE')`] Caps count only `"ACTIVE"` + `"PENDING"` [VERIFIED: PhotoService.kt:59-60; CatPhotoService.kt same shape]. **Consequences to plan for:**
- A user whose LAST ACTIVE user photo is removed disappears from the discovery feed (feed eligibility `EXISTS ACTIVE user photo`); a cat whose last photo is removed drops that cat from the feed card branch. STATE.md flagged this as a research item; the behaviour is already correct and desirable (no photo = not discoverable), re-uploading restores it. Test it.
- `PhotoMediumBackfill` queries `status = 'ACTIVE'` so it never revives a REMOVED row. [VERIFIED: UserPhotoRepository.kt `findActiveMissingMedium`]
- `PhotoService.reorderPhotos` requires the request to match all ACTIVE ids exactly; a client holding a stale list that includes a removed id gets `IllegalArgumentException` -> 400. Acceptable.
- New uploads set `displayOrder = findBy...OrderAsc(...).size` (counts REMOVED rows), producing gaps, not collisions; order is only used for sorting. Harmless.

### Pitfall 3: `ban` no-op is indistinguishable from success
`SanctionService.ban` returns an existing open BAN without writing anything, but it returns a `UserSanction` either way. A wrapper that just calls it then audits/notifies will email a banned user again on every retry/double submit. Use the lock + pre-check in Pattern 2.

### Pitfall 4: Missing-user and FK errors
`suspend` never checks the user exists; a bad id raises an FK `DataIntegrityViolationException` -> 500 via the generic handler. `warn` has the same FK. `ban` throws `ResourceNotFoundException("User not found")` itself. The wrapper must `lockById(userId).isEmpty()` -> `ResourceNotFoundException("User not found")` (404) first. Note the sanction FKs also require a REAL admin row (`created_by_admin_id REFERENCES admins(id)`); Phase 20 tests used `UUID.randomUUID()` because the Hibernate test schema has no FKs, so Phase 21 HTTP tests must use `AdminTestSupport.authenticated()` admins. [VERIFIED: V27 `created_by_admin_id UUID NOT NULL REFERENCES admins(id)`; SanctionActions.kt `val adminId: UUID = UUID.randomUUID()`]

### Pitfall 5: Gate-exempt push
`PushNotificationService.notifyMatch/notifyMessage` return early when `accountAccessGate.isRestricted(...)`. `pushToAllDevices` is `private`. Add a new public method rather than loosening the existing ones, and add a unit test with a restricted user proving the notice still fires while a match push is still suppressed (extend `PushSanctionSuppressionIntegrationTest` pattern).

### Pitfall 6: Reporter leakage and HTML injection in the notice
The notice carries the admin's free text verbatim (D-09). Nothing in the event/email may include report id, reporter id or `report_id` (the sanction row's `reportId` stays null in this phase; do not read it). Admin text is untrusted for HTML purposes: escape it. The admin form should warn operators not to paste reporter details into the reason (it is shown to the user); this cannot be enforced in code. Test: grep the rendered subject/html/text for the reporter's id and email.

### Pitfall 7: AFTER_COMMIT listener never fires without a transaction
`@TransactionalEventListener(AFTER_COMMIT)` without `fallbackExecution` is dropped when published outside a transaction. Tests that call the orchestrator through the HTTP layer are fine; tests must NOT be `@Transactional` (the commit never happens; same note appears in `SanctionRouteSweepIntegrationTest`'s class doc). [VERIFIED: SanctionEnforcementListener.kt uses `fallbackExecution = true` precisely for this]

### Pitfall 8: Required property and the shadowed test `application.yml`
`src/test/resources/application.yml` fully shadows the main one (the gate reads inline defaults for that reason). `app.moderation.appeal-email` is required with no silent blank (D-10), so: main yml `appeal-email: ${MODERATION_APPEAL_EMAIL:}` with an `init { require(appealEmail.isNotBlank()) }` in the component that reads it (copy `WaitlistService` init `require` messages and `AdminBeansConfig`'s fail-at-bean-build), a real value in the TEST yml, a commented entry in `.env.example` (dev profile loads `.env`), and a startup-failure test modelled on `AdminPropertiesStartupTest`. Do the same for `storage.s3.quarantine-bucket` (main yml `${S3_QUARANTINE_BUCKET:catspell-quarantine}`; test yml `catspell-quarantine`). [VERIFIED: src/test/resources/application.yml has its own `storage.s3` and `app.report` blocks; .env.example]

### Pitfall 9: Default test schema is Hibernate `create-drop`, V29 is otherwise untested
Flyway is disabled in the standard test profile, so FKs, CHECKs, partial indexes and triggers are never exercised, and entity-vs-DDL drift only shows with `ddl-auto: validate`. Add a Flyway-enabled migration test modelled on `UserSanctionMigrationTest` (`spring.flyway.enabled=true`, `spring.jpa.hibernate.ddl-auto=validate`, does NOT extend `BaseIntegrationTest`). Also note `BaseIntegrationTest.cleanDatabase` TRUNCATEs every table, which would fail on any table with a BEFORE TRUNCATE trigger if the Flyway schema were used there; skip the truncate trigger on `user_warnings`.

### Pitfall 10: Existing drift guards that fail the build for new admin routes/actions
- `AdminAuditIntegrationTest` asserts the discovered mutating admin routes EQUAL its coverage `table()` (set equality, failure message "the coverage table lists routes that no longer exist"), and for each entry asserts exactly one audit row with action/actor/reason/target, and that a missing/blank/oversized `reason` is a 400 with no audit row and no state change. Add one `Entry` per new route (5 entries) with seeded prerequisites (user + open sanction for `lift`, a photo row for `remove`) and a state probe. Bodies must include the other required fields (`reasonCode`, `durationDays`). [VERIFIED: AdminAuditIntegrationTest.kt `mutatingAdminRoutes()` and the `assertEquals(discovered, covered, ...)`]
- `AdminDocsConsistencyTest.ADMIN_ROUTES` must list the five new routes, `docs/openapi.yaml` must define an `operationId` for each with `security: - adminBearer: []`, and every `AdminAuditAction` name must appear in `docs/CONFIGURATION.md` as a backticked token. The openapi audit `action` enum (near `- WAITLIST_CONVERTED`, ~line 2071) must also gain the new actions. [VERIFIED: AdminDocsConsistencyTest.kt; `grep` found `WAITLIST_CONVERTED` at docs/CONFIGURATION.md:331 and docs/openapi.yaml:2071]
- Stale sentences to rewrite: docs/API.md ("this API exposes no route that applies or lifts one") and docs/CONFIGURATION.md "Who applies sanctions ... it adds no endpoint that applies or lifts one". `SanctionDocsConsistencyTest` requires phrases in the Account Sanctions section ("single instance", "denylist", "email change", "last of their bans", "one open ban"); keep them when editing.
- `SanctionRouteSweepIntegrationTest` excludes admin routes (`!it.isAdmin`), so the new routes need no change there.

### Pitfall 11: Suspending a banned user
Unspecified in CONTEXT. Appending a SUSPENSION to a banned account is meaningless and the "you are suspended" email would be confusing. Recommend rejecting with 409 and a code (e.g. `USER_ALREADY_BANNED`) using the existing `AdminConflictException(code, message)` -> 409 + `code` property. [VERIFIED: GlobalExceptionHandler.kt `handleAdminConflict`] (flagged A3).

## Code Examples

### Copy-then-delete of one key (idempotent)
```kotlin
// Source: software.amazon.awssdk.services.s3.S3Client / CopyObjectRequest.Builder (s3-2.25.60, methods verified via javap)
private fun quarantineKey(key: String) {
    try {
        s3Client.copyObject(
            CopyObjectRequest.builder()
                .sourceBucket(publicBucket).sourceKey(key)
                .destinationBucket(quarantineBucket).destinationKey(key)
                .build()
        )
    } catch (e: NoSuchKeyException) {
        val alreadyThere = try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(quarantineBucket).key(key).build()); true
        } catch (_: NoSuchKeyException) { false }
        if (!alreadyThere) { log.warn("Nothing to quarantine for key (missing in both buckets)"); return }
    }
    s3Client.deleteObject(DeleteObjectRequest.builder().bucket(publicBucket).key(key).build())
}
```
(`StorageService.objectExists` catches only `NoSuchKeyException` from `headObject`; mirror that.)

### Wrapper skeleton (ban)
```kotlin
// Source: pattern from admin/action/AdminOperatorActions.kt
@Transactional
fun ban(principal: AdminPrincipal, userId: UUID, req: BanUserRequest, meta: AdminRequestMeta): BanResult {
    if (userRepository.lockById(userId).isEmpty()) throw ResourceNotFoundException("User not found")
    val now = clock.instant()
    userSanctionRepository.findOpenByUserIds(listOf(userId), now).firstOrNull { it.type == SanctionType.BAN }
        ?.let { return BanResult(it.id!!, alreadyBanned = true) }          // no audit, no notice
    val reason = req.reason!!.trim()
    val s = sanctionService.ban(userId, principal.adminId, req.reasonCode!!, reason)
    auditService.record(action = AdminAuditAction.USER_BANNED, outcome = AdminAuditOutcome.SUCCESS,
        actorAdminId = principal.adminId, meta = meta, targetType = "USER", targetId = userId.toString(),
        reason = reason, details = "sanctionId=${s.id}; reasonCode=${req.reasonCode}")
    eventPublisher.publishEvent(ModerationNoticeEvent(userId, NoticeKind.BAN, s.id!!, req.reasonCode.name, reason, null))
    return BanResult(s.id!!, alreadyBanned = false)
}
```

### Async notice test (copy `ReportNotificationIntegrationTest`)
Replace `EmailSender` with a `@Primary` MockK bean via `@TestConfiguration`, call the HTTP route with an admin token, then `await().atMost(Duration.ofSeconds(5)).untilAsserted { verify(exactly = 1) { emailSender.send(match { it.to == userEmail }) } }`; for NOTE-02 make `every { emailSender.send(any()) } throws RuntimeException(...)` and assert the sanction row, audit row and `200` still exist. [VERIFIED: ReportNotificationIntegrationTest.kt]

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| Hard-delete removed photos (`PhotoService.deletePhoto`) | Tombstone row (`REMOVED`) + private quarantine | this phase | Owner delete path must refuse tombstones |
| Raw interpolation in emails (`ReportEmailRenderer`) | Escape any user/admin text | this phase | Do not copy the unescaped pattern |

**Deprecated/outdated:** `.planning/research/ARCHITECTURE.md` proposes a `photo_reviews` table and "default is delete" for evidence; superseded by D-13/D-14 (status on the photo row + private quarantine bucket). Phase 23 should be told the removal columns live on the photo rows.

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | MinIO creates a new bucket as private (no anonymous access) when no policy is set | Pattern 6 | Quarantined evidence readable by anyone. Mitigation: integration test doing an anonymous HTTP GET on a quarantined key and expecting 403/404, run against the Testcontainers MinIO; for real S3, Block Public Access on that bucket |
| A2 | A no-op ban (already banned) and a no-op remove (already REMOVED) should write no audit row and send no notice (mirrors D-04 lift) | Pattern 2, 5 | If product wants an audit row per attempt, add it; low risk |
| A3 | Suspending an already-banned user should be rejected with 409 `USER_ALREADY_BANNED` | Pitfall 11 | If product wants stacking on banned accounts, drop the check |
| A4 | Removing a `PENDING` photo is rejected with 409; only `ACTIVE` is removable | Pattern 5 | Admin cannot pre-empt a pending upload; low risk |
| A5 | Push body omits the admin free text (lock-screen privacy) but includes reason label + appeal address; email carries the full text | Pattern 4 | ADM-06 says notices "state the reason": the reason label satisfies it in push; if the owner wants full text in push, include it |
| A6 | `lift` body is `reason` only (no `reasonCode`, D-03 lists reasonCode for sanction/warn creation) | Pattern 1 | A client sending `reasonCode` on lift is ignored by Jackson only if unknown props are tolerated; confirm `FAIL_ON_UNKNOWN_PROPERTIES` is off (Boot default) |
| A7 | Quarantine retention window / CSAM-illegal-content escalation duty are NOT handled in this phase (originals are kept indefinitely; no reporting workflow) | Open Questions | Legal exposure in some jurisdictions; STATE.md flags it for the owner |
| A8 | Single production instance, so no `SKIP LOCKED` on the sweeper (idempotency covers overlap) | Pattern 6 | Duplicate work only, not corruption |

## Open Questions (RESOLVED)

1. **Quarantine retention and illegal-content duty**
   - What we know: STATE.md lists "quarantine retention window, CSAM/illegal-content escalation duty (raise with owner)" as a Phase 21 research flag; CONTEXT is silent.
   - What's unclear: how long originals are kept, who may access the bucket, whether a legal reporting duty applies.
   - Recommendation: ship keep-indefinitely with bucket access limited to the app credential, document it in CONFIGURATION.md, and raise the policy question with the owner (not a code blocker). **RESOLVED:** plan 21-05 ships keep-indefinitely; the policy decision is an owner-level item flagged in plan 21-05 and docs/CONFIGURATION.md.
2. **`deleteCatProfile` vs un-quarantined REMOVED photos** - see Pitfall 1; recommended best-effort synchronous quarantine before cascade. **RESOLVED:** adopted in plan 21-05.
3. **Quarantine bucket permissions in production** - the S3 credential must be able to `CreateBucket`/`PutObject`/`CopyObject` on it; if the bucket is pre-provisioned, `@PostConstruct` create failure is only logged (matches `StorageService` behaviour) but copies will then fail and rows stay PENDING. Recommend an `S3HealthIndicator`-style check for the quarantine bucket (optional). **RESOLVED:** documented as a deployment prerequisite in plan 21-05 runbook docs.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 toolchain | Build/test | ✓ (javap/jar ran) | JDK on PATH | - |
| Podman + Testcontainers images (PostGIS, MinIO) | Integration tests | not probed (not needed for research) | - | `docker-compose.yml` services Postgres 5432, MinIO 9002/9001 [VERIFIED: docker-compose.yml] |
| MinIO CopyObject | Quarantine tests | ✓ by documentation | - | MinIO lists CopyObject as supported [CITED: https://docs.min.io/community/minio-object-store/reference/s3-api-compatibility.html] |
| Resend / FCM | Real notices | n/a in tests | - | `LoggingEmailSender` / `LoggingPushProvider` when disabled (default `email.enabled=false`, `push.enabled=false`) |

**Missing dependencies with no fallback:** none identified.

## Validation Architecture

### Test Framework
| Property | Value |
|----------|-------|
| Framework | JUnit 5 + Spring Boot Test + MockMvc + MockK 1.13.11 + Awaitility, Testcontainers 1.20.6 (Postgres/PostGIS + MinIO) [VERIFIED: build.gradle.kts] |
| Config file | `src/test/resources/application.yml` (shadows main), `BaseIntegrationTest.kt` |
| Quick run command | `./gradlew test --tests "com.catspell.api.moderation.admin.*"` (new package; adjust to chosen test package) |
| Full suite command | `./gradlew test` |

### Phase Requirements -> Test Map
| Req ID | Behavior | Test Type | Automated Command | File Exists? |
|--------|----------|-----------|-------------------|-------------|
| SANC-01 | suspend (durationDays -> endsAt from Clock), ban, lift each require reason; row appended; sanction enforced at once; lift idempotent no-audit; suspend stacks; ban twice returns existing, no 2nd audit/email | integration (MockMvc + `AdminTestSupport`) | `./gradlew test --tests "*AdminSanctionActionsIntegrationTest"` | ❌ Wave 0 |
| SANC-01 | 400 on missing/blank/oversize reason, `durationDays` 0 / >max / null, unknown reasonCode; 404 unknown user; 401 without admin token | integration | same class | ❌ Wave 0 |
| SANC-07 | warn writes `user_warnings` row + audit row, access unchanged (user token still works), allowed on a sanctioned user | integration | `./gradlew test --tests "*AdminWarnIntegrationTest"` | ❌ Wave 0 |
| ADM-04 | remove user + cat photo: status REMOVED + columns set, hidden from feed/owner profile/matches/chat/blocks/own list, public keys 404 and 3 objects in quarantine, `quarantine_state` DONE, anonymous GET on quarantine bucket denied | integration (Testcontainers MinIO) | `./gradlew test --tests "*AdminPhotoRemovalIntegrationTest"` | ❌ Wave 0 |
| ADM-04 | sweeper retries a PENDING row after an injected copy failure; re-run is idempotent; owner delete of REMOVED -> 404; cat-profile delete path | integration | `./gradlew test --tests "*PhotoQuarantineSweeperIntegrationTest"` | ❌ Wave 0 |
| PHOTO-04 | user at 6 ACTIVE photos, admin removes one, `requestUploadUrl` succeeds; cat at 10 | integration | in `AdminPhotoRemovalIntegrationTest` | ❌ Wave 0 |
| ADM-06 | email to account email + push to device tokens for photo removal, warn, suspend, ban; none on lift; push still sent to a suspended/banned user while a match push is suppressed; content has reason label, text, end date, appeal email, reference id; no reporter id/email | integration (MockK `EmailSender`/`PushProvider` `@Primary`) + unit for renderer | `./gradlew test --tests "*ModerationNotice*"` | ❌ Wave 0 |
| NOTE-02 | email throws / push throws -> HTTP 200, sanction/warning/REMOVED row and audit row persist; notice sent after commit not before | integration | same | ❌ Wave 0 |
| (cross) | V29 applies on pristine DB with `ddl-auto=validate`; FKs enforced | migration (no `BaseIntegrationTest`) | `./gradlew test --tests "*ModerationV29MigrationTest"` | ❌ Wave 0 |
| (cross) | startup fails when `app.moderation.appeal-email` blank | context test | `./gradlew test --tests "*ModerationPropertiesStartupTest"` | ❌ Wave 0 |
| (cross) | audit coverage table + docs/openapi route list + audit-action docs | existing tests, edited | `./gradlew test --tests "*AdminAuditIntegrationTest" --tests "*AdminDocsConsistencyTest"` | ✅ exist, must be edited |

### Sampling Rate
- **Per task commit:** the targeted `--tests` class for the touched area
- **Per wave merge:** `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*" --tests "com.catspell.api.push.*"`
- **Phase gate:** full `./gradlew test` green before `/gsd-verify-work`

### Wave 0 Gaps
- [ ] Test classes listed above (none exist)
- [ ] `src/test/resources/application.yml`: add `app.moderation.appeal-email` and `storage.s3.quarantine-bucket`
- [ ] A test helper to seed a REMOVED-eligible photo (upload via `SanctionTestSupport.addUserPhoto/addCatPhoto`, which drive the real endpoints and MinIO) and to read S3 object existence in each bucket
- [ ] A way to force a copy failure for the sweeper test (e.g. temporarily point at a non-existent quarantine bucket via a test subclass/`@MockkBean`-style `@Primary` `PhotoQuarantineService` wrapper, or delete the bucket) - pick one in planning
- [ ] Extend `AdminAuditIntegrationTest.table()` (5 entries) and `AdminDocsConsistencyTest.ADMIN_ROUTES`

## Security Domain

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | no (existing admin JWT chain) | Inherited; new routes sit under `/api/admin/**` which requires `hasRole("ADMIN")` [VERIFIED: AdminSecurityConfig.kt `it.anyRequest().hasRole("ADMIN")`] |
| V3 Session Management | no (inherited) | - |
| V4 Access Control | yes | Acting admin only from `@AuthenticationPrincipal AdminPrincipal`, never from the body; path `{type}` strictly `user`/`cat` |
| V5 Input Validation | yes | Jakarta validation on DTOs (`@NotBlank @Size(max=1000)`, `@Min/@Max` on `durationDays`, `@NotNull` enum), UUID path variables, strict `type` parsing |
| V6 Cryptography | no | Nothing new (no hand-rolled crypto) |
| V7 Error handling / logging | yes | Log notice failures with kind + ids only; never address, reason text, or report ids |
| V12 Files / resources | yes | Quarantine bucket must be private; keys derived from DB-stored keys only (never from request input) |

### Known Threat Patterns

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Reporter identity disclosed to the sanctioned user | Information disclosure | Notice event/renderer take no report/reporter field; test greps output; sanction `reportId` unread |
| HTML/script injection through admin free text in the email body | Tampering | `HtmlUtils.htmlEscape` on every interpolated value; fixed subjects |
| Quarantined evidence publicly readable | Information disclosure | Separate bucket, never `putBucketPolicy`, anonymous-GET integration test |
| Repudiation of moderation actions | Repudiation | Same-transaction audit row with actor, reason, IP/UA (`AdminRequestMetaResolver`) |
| Double submit / race (two bans, two removals) | Tampering | `lockById` row lock + no-op detection; `uq_user_sanctions_open_ban` is the DB backstop [VERIFIED: V28] |
| Path/enum abuse on `{type}` | Tampering | Explicit `when` over `"user"`/`"cat"`, else 400 |
| User deletes own tombstone to destroy evidence | Repudiation | Owner delete -> 404 for REMOVED (Pitfall 1) |
| Notice spam / mail amplification | DoS | Only admin-triggered, one email per action; admin API rate limit (`rate-limit.admin-api-capacity`) already applies |

## Sources

### Primary (HIGH confidence)
- Codebase files read this session: `SanctionService.kt`, `SanctionReasonCode.kt`, `UserSanction(.Repository).kt`, `SanctionEvents.kt`, `SanctionEnforcementListener.kt`, `AccountAccessGate.kt`, `AdminAuditService.kt`, `AdminAuditAction.kt`, `AdminAuditLog.kt`, `AdminOperatorActions.kt`, `InviteAdminController.kt`, `AdminAccountController/Dtos.kt`, `AdminSecurityConfig.kt`, `AdminClockConfig.kt`, `PhotoService.kt`, `CatPhotoService.kt`, `CatProfileService.kt`, `StorageService.kt`, `S3Config.kt`, `UserPhoto/CatPhoto(+Repository).kt`, `PendingPhotoCleanupJob.kt`, `ReportNotificationListener.kt`, `ReportEmailRenderer.kt`, `EmailSender.kt`, `ResendEmailSender.kt`, `PushNotificationService.kt`, `PushNotificationListener.kt`, `PushSendService.kt`, `FcmPushProvider.kt`, `GlobalExceptionHandler.kt`, `Exceptions.kt`, `SwipeRepository.kt`, `ChatService/MatchService/DiscoveryService/BlockService` photo reads, migrations V5, V7, V25, V26, V27, V28, `application.yml`, test `application.yml`, `BaseIntegrationTest`, `AdminAuditIntegrationTest`, `AdminDocsConsistencyTest`, `SanctionDocsConsistencyTest`, `SanctionRouteSweepIntegrationTest`, `SanctionTestSupport`, `SanctionActions`, `AdminTestSupport`, `ReportNotificationIntegrationTest`, `UserSanctionMigrationTest`.
- `javap`/`jar tf` against the Gradle-cached `s3-2.25.60.jar` and `spring-web-7.0.7.jar`.

### Secondary (MEDIUM confidence)
- [MinIO S3 API compatibility](https://docs.min.io/community/minio-object-store/reference/s3-api-compatibility.html) - CopyObject listed as supported.

### Tertiary (LOW confidence)
- MinIO default-private bucket behaviour (A1): from training knowledge, not confirmed this session; gated by an anonymous-GET test.

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH - no new dependencies; APIs verified against jars.
- Architecture: HIGH - every integration point read in source; patterns copied from existing phase code.
- Pitfalls: HIGH for code-derived ones (1-6, 8-10); MEDIUM for 11 and the A-list product choices.

**Research date:** 2026-12-13
**Valid until:** 2027-01-12 (stable internal code; re-check only if Phases 22/23 land first and touch the same tables)
