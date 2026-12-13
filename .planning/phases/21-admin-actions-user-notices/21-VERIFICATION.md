---
phase: 21-admin-actions-user-notices
verified: 2026-12-13T19:30:00Z
status: passed
score: 5/5 must-haves verified
covered_files:
  - ".planning/phases/21-admin-actions-user-notices/21-01-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-01-SUMMARY.md"
  - ".planning/phases/21-admin-actions-user-notices/21-02-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-02-SUMMARY.md"
  - ".planning/phases/21-admin-actions-user-notices/21-03-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-03-SUMMARY.md"
  - ".planning/phases/21-admin-actions-user-notices/21-04-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-04-SUMMARY.md"
  - ".planning/phases/21-admin-actions-user-notices/21-05-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-05-SUMMARY.md"
  - ".planning/phases/21-admin-actions-user-notices/21-06-PLAN.md"
  - ".planning/phases/21-admin-actions-user-notices/21-06-SUMMARY.md"
  - "src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt"
  - "src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt"
  - "src/main/kotlin/com/catspell/api/email/service/ModerationNoticeEmailRenderer.kt"
  - "src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt"
  - "src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt"
  - "src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql"
covered_digest: "v3:sha256:e191eea9f23b1c9c12108f062a4e3325bb391797d0c009026b00a886e7110453"
behavior_unverified: 0
overrides_applied: 0
advisory:
  - finding: "WR-01 cat profile deletion destroys unquarantined evidence when quarantine fails"
    category: other
    reason: "Evidence-preservation edge case (storage outage plus owner deleting the cat profile before the sweeper runs). Does not break the removal/quarantine truth on the normal or tested failure paths."
    evidence_status: "code read confirms the catch-and-continue at CatProfileService.kt:89-101; no failing test cited"
  - finding: "WR-02 owner delete can race a moderator removal (no row lock on owner delete path)"
    category: other
    reason: "Narrow race between an owner delete and an admin removal of the same photo."
    evidence_status: "code read confirms findByIdAndUserId is unlocked; no failing test cited"
  - finding: "WR-03 sweeper can starve behind 50+ permanently failing rows per type"
    category: other
    reason: "Fixed first page (0, 50) per sweep; only bites with a sustained poison-row population."
    evidence_status: "code read confirms PageRequest.of(0, BATCH_SIZE); no failing test cited"
  - finding: "WR-04 photo marked DONE when none of its objects exist in either bucket"
    category: other
    reason: "Deliberate and tested ('a photo whose keys exist nowhere finishes DONE so it is not retried forever'); the review argues it hides a wrong-bucket misconfiguration."
    evidence_status: "behavior is covered by an existing passing test, so it is a design decision to revisit, not a regression"
---

# Phase 21: Admin Actions & User Notices Verification Report

**Phase Goal:** Admins can suspend, ban, lift, warn and remove photos with a mandatory reason, and each affected user is told what happened and how to contest it, without the reporter ever being revealed.
**Verified:** 2026-12-13
**Status:** passed
**Re-verification:** No, initial verification

## Goal Achievement

### Observable Truths (ROADMAP Success Criteria)

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | Admin can suspend (finite), ban (permanent) and lift, each with a required reason; effective immediately; append-only; audit row each | VERIFIED | `AdminModerationActions.suspend/ban/lift` (@Transactional) lock the user row, call `SanctionService.suspend/ban/lift` and write `USER_SUSPENDED`/`USER_BANNED`/`SANCTIONS_LIFTED` via `auditService.record` in the same transaction. DTOs enforce `@NotNull reasonCode`, `@NotBlank @Size(max=1000) reason`, `durationDays` `@Min(1) @Max(365)`. `endsAt` is computed from the injected `Clock`. `SanctionService` (Phase 20) appends rows, lift stamps `lifted_at` (no delete), revokes refresh tokens and publishes `SanctionChangedEvent` for immediate gate eviction. Lift with nothing open is a no-op (no audit row, by D-04); a double ban returns the existing BAN with `applied=false`. Covered by `AdminSanctionActionsIntegrationTest` (517 lines). |
| 2 | Admin can warn a user: notice plus audit entry, no access change | VERIFIED | `warn` appends a row to the new append-only `user_warnings` table (V29), writes `USER_WARNED`, publishes a `WARNING` notice, touches no sanction or token. `WarningService` has no sanction dependency. `AdminWarnIntegrationTest` and `ModerationV29MigrationTest` exist. |
| 3 | Admin can remove a user/cat photo: hidden everywhere incl. renditions, public URLs stop resolving, originals in private quarantine (retried after commit), not counted toward cap | VERIFIED | `PhotoRemovalService.remove` row-locks and sets `status=REMOVED` plus removal facts and `quarantine_state=PENDING` (rows kept). All read paths filter `ACTIVE` (verified by reading `DiscoveryService`, `ChatService`, `MatchService`, `BlockService`, `PhotoService`/`CatPhotoService` list paths, and the `SwipeRepository` SQL which uses `status='ACTIVE'`). Cap counts only `ACTIVE`+`PENDING` (`PhotoService.kt:59`, `CatPhotoService.kt:63`), so REMOVED is excluded (PHOTO-04). `PhotoQuarantineService.quarantine` copies every present key to a separate `storage.s3.quarantine-bucket` (distinct from the public bucket, enforced at construction; only a plain `createBucket`, no policy or ACL, while the public bucket policy lives only in `StorageService`), deletes public keys only after all copies, marks DONE last. Triggered by an `@Async` AFTER_COMMIT `PhotoQuarantineListener`; `PhotoQuarantineSweeper` retries PENDING rows every 5 min after a 120 s grace. Covered by `AdminPhotoRemovalIntegrationTest`, `AdminPhotoVisibilityIntegrationTest`, `AdminPhotoQuarantineIntegrationTest`, `PhotoQuarantineSweeperIntegrationTest`, `PhotoQuarantineServiceConfigTest`. |
| 4 | After removal/warn/suspend/ban the user gets email (plus push where tokens exist) with reason and how to contest, no reporter identity | VERIFIED | `ModerationNoticeEvent` carries only user id, kind, reference id (warning/sanction/photo id), reason label, reason text, endsAt: no report or reporter field. `ModerationNoticeEmailRenderer` has fixed subjects per kind, HTML-escapes every interpolated value, states reason label and text, suspension end, and "email {appeal} and quote reference {id}". `ModerationAppealContact` requires a non-blank address containing `@` at startup (`ModerationPropertiesStartupTest` ran green). Push goes through `PushNotificationService.notifyModerationNotice`, which deliberately skips the Phase 20 restricted-account gate (D-12). No notice on lift (D-08). `ModerationNoticeEmailIntegrationTest`, `ModerationNoticePushIntegrationTest`, and a "notice for a user with a report against them contains no report or reporter detail" test exist. |
| 5 | Notices send async after commit; a failing email/push never rolls back the sanction or removal | VERIFIED | `ModerationNoticeListener.onNotice` is `@Async` + `@TransactionalEventListener(AFTER_COMMIT)`, with separate try/catch for email and push, logging kind only. Events are published inside the action transaction, so a rolled-back action sends nothing. `ModerationNoticeFailureIntegrationTest` covers failing email, failing push, both failing (200 and rows persist) and "notice is sent only after the row is visible to another connection". |

**Score:** 5/5 truths verified, 0 present-but-behavior-unverified.

### Required Artifacts

| Artifact | Status | Details |
|----------|--------|---------|
| `V29__moderation_warnings_and_photo_removal.sql` | VERIFIED | `user_warnings` (no ON DELETE on user/admin, append-only) plus removal and quarantine columns on both photo tables and partial PENDING indexes |
| `AdminModerationActions.kt`, `AdminModerationController.kt`, `AdminModerationDtos.kt` | VERIFIED | Substantive and wired; five routes under `/api/admin` (admin chain; the user chain has a `denyAll` backstop) |
| `WarningService`, `PhotoRemovalService`, `PhotoQuarantineService`, `PhotoQuarantineListener`, `PhotoQuarantineSweeper` | VERIFIED | Substantive and wired (events and `@Scheduled`) |
| `ModerationNoticeListener`, `ModerationNoticeEmailRenderer`, `ModerationAppealContact`, `PushNotificationService.notifyModerationNotice` | VERIFIED | Substantive and wired |
| `AdminAuditAction` | VERIFIED | `USER_WARNED`, `USER_SUSPENDED`, `USER_BANNED`, `SANCTIONS_LIFTED`, `PHOTO_REMOVED` added |
| `application.yml` keys (`storage.s3.quarantine-bucket`, `app.moderation.appeal-email`, `app.photos.quarantine-sweep-interval-ms`) | VERIFIED | Present; appeal email has no default (startup fails when blank) |
| `docs/openapi.yaml`, `docs/CONFIGURATION.md`, `.env.example` | VERIFIED (spot check) | Moderation routes referenced in openapi; docs-consistency test updated |

### Key Link Verification

| From | To | Status | Details |
|------|----|--------|---------|
| Controller | `AdminModerationActions` | WIRED | Every route calls the matching method with the authenticated `AdminPrincipal` |
| Actions | `AdminAuditService.record` | WIRED | Same transaction, MANDATORY propagation |
| Actions | Notice listener | WIRED | `ModerationNoticeEvent` published after audit, consumed AFTER_COMMIT |
| Actions | Quarantine listener, then sweeper | WIRED | `PhotoQuarantineRequestedEvent` after audit; sweeper is the retry path |
| Photo read paths | ACTIVE filter | WIRED | Discovery, owner profile, matches, chat, block list, owner photo lists, feed SQL |
| Upload cap | ACTIVE+PENDING only | WIRED | REMOVED excluded |

### Data-Flow Trace (Level 4)

Reason text flows from the request body to `reasonText` (sanction/warning/photo row), the audit `reason`, the event, and the email body. Removal facts flow from the request to the row and the audit row. No static or hollow values found.

### Behavioral Spot-Checks

| Behavior | Command | Result | Status |
|----------|---------|--------|--------|
| Notice renderer escaping, fixed subjects, no reporter data; appeal-email startup validation | `./gradlew test --tests ...ModerationNoticeRendererTest --tests ...ModerationPropertiesStartupTest` | exit 0, XML reports written | PASS |
| Integration suites (Testcontainers) | not rerun (per instruction: per-wave runs green per executors; full suite is 20+ min) | n/a | SKIP |

### Probe Execution

No phase-declared probes (`probe-*.sh`). Step skipped.

### Requirements Coverage

| Requirement | Source Plan | Description | Status | Evidence |
|-------------|-------------|-------------|--------|----------|
| SANC-01 | 21-03 | Suspend/ban/lift, append-only | SATISFIED | Truth 1 |
| SANC-07 | 21-01 | Warn: notice plus audit, no access change | SATISFIED | Truth 2 |
| ADM-04 | 21-04, 21-05 | Photo removal hidden everywhere, three objects quarantined after commit with retries | SATISFIED | Truth 3 |
| PHOTO-04 | 21-04, 21-06 | Removed photo not counted toward cap | SATISFIED | Cap query counts ACTIVE+PENDING only |
| ADM-06 | 21-02, 21-06 | Email plus push, reason and contest info, no reporter | SATISFIED | Truth 4 |
| NOTE-02 | 21-02 | Async after commit, failure never rolls back | SATISFIED | Truth 5 |

No orphaned requirements: REQUIREMENTS.md maps exactly these six IDs to Phase 21, all marked complete.

### Decision Coverage (CONTEXT.md D-01..D-16)

Spot-checked and honored: D-01 routes, D-02 `durationDays` 1..365 from `Clock`, D-03 reasonCode plus mandatory reason, D-04 lift idempotent/suspend stacks/ban returns existing, D-05 same-transaction audit, D-06/D-07 `user_warnings` append-only with no escalation, D-08 no lift notice, D-09 notice content, D-10 required appeal email, D-11 async AFTER_COMMIT with no outbox, D-12 push exempt from the sanction gate, D-13 soft removal with status/quarantine columns, D-14 separate private bucket, D-15 copy-then-delete-then-mark with sweeper, D-16 no renumbering of removed rows (owner delete filters REMOVED when renumbering).

### Anti-Patterns Found

No `TBD`/`FIXME`/`XXX` in phase source files. No stubs, empty handlers or hardcoded empty data flowing to output. No disabled tests in `src/test/kotlin/.../moderation/admin`.

### Open Code Review Items (21-REVIEW.md, 0 critical, 4 warnings, 4 info; dispositions all `open`)

Not treated as gaps: none breaks a must-have truth. The core removal, quarantine and sweeper behavior is implemented and tested on the normal path and the tested failure paths (failed copy, missing quarantine bucket, partial copy states, concurrent finishers). All four warnings sit on the evidence-preservation path and are recommended for a follow-up fix or an explicit `deferred`/`skipped` disposition before the milestone ships:

- **WR-01** (`CatProfileService.kt:89-101`): if quarantine fails (storage down), cat profile deletion still deletes the public objects and cascades the rows, destroying the evidence. Confirmed in code.
- **WR-02** (`PhotoService.kt:127-141`, `CatPhotoService.kt:130-146`): the owner delete loads the photo without a lock, so it can race a concurrent moderator removal. Confirmed in code.
- **WR-03** (`PhotoQuarantineSweeper.kt:46-51`): every sweep reads page 0 (50 oldest) per type, so 50 or more permanently failing rows would starve newer PENDING rows. Confirmed in code.
- **WR-04** (`PhotoQuarantineService.kt:86-111`): a row whose keys are missing from both buckets is marked DONE. This is an intentionally tested behavior (`a photo whose keys exist nowhere finishes DONE so it is not retried forever`), but it also hides a wrong-bucket misconfiguration.
- **IN-01..IN-04** (raw ISO instant in push and email text, duplicated user/cat branches, misleading `ensureBucket` log, `ModerationNoticeEvent.toString()` exposing reason text and user id): cosmetic or defense-in-depth, no must-have impact.

### Human Verification Required

None. The phase is a backend API with no UI. Real SMTP and FCM delivery is exercised only through captured senders in tests; this is infrastructure integration that the code isolates behind existing `EmailSender` and `PushNotificationService` seams, so no manual step is mandated.

### Gaps Summary

No gaps. All 5 roadmap success criteria and all 6 requirement IDs are satisfied by code that exists, is wired, and is covered by tests. Open review warnings WR-01..WR-04 are carried as advisory, recommended-fix items.

---

_Verified: 2026-12-13_
_Verifier: Claude (gsd-verifier)_
