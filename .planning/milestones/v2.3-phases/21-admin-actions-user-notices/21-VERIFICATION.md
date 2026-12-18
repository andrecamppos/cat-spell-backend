---
phase: 21-admin-actions-user-notices
verified: 2026-12-14T11:00:00Z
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
  - "src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt"
  - "src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt"
  - "src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt"
  - "src/main/kotlin/com/catspell/api/email/service/ModerationNoticeEmailRenderer.kt"
  - "src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt"
  - "src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt"
  - "src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt"
  - "src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt"
  - "src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql"
covered_digest: "v3:sha256:c70bfe94036f90728e59d1549fcef741c3ae060c77691b459aa8643a7acea2c3"
behavior_unverified: 0
overrides_applied: 0
re_verification:
  previous_status: passed
  previous_score: 5/5
  gaps_closed: []
  gaps_remaining: []
  regressions: []
advisory:
  - finding: "WR-02 fix (owner delete takes a PESSIMISTIC_WRITE row lock to serialize against an in-flight moderator removal) has no concurrency test"
    category: other
    reason: "REVIEW-FIX itself says the race is not covered by a new test and asks for human verification of the locking semantics. The static rule (owner DELETE of an already REMOVED photo is 404 and changes nothing) is tested. The lock is the same PESSIMISTIC_WRITE query shape used by the removal service, whose own concurrent-removal test passes."
    evidence_status: "code read confirms findByIdAndUserIdForUpdate in PhotoService.deletePhoto and CatPhotoService.deletePhoto; no racing test exists"
---

# Phase 21: Admin Actions & User Notices Verification Report

**Phase Goal:** Admins can suspend, ban, lift, warn and remove photos with a mandatory reason, and each affected user is told what happened and how to contest it, without the reporter ever being revealed.
**Verified:** 2026-12-14
**Status:** passed
**Re-verification:** Yes. The earlier report (2026-12-13) predates the WR-01..WR-04 review fixes, which changed `CatProfileService`, `PhotoService`, `CatPhotoService`, `PhotoQuarantineService`, `PhotoQuarantineSweeper` and both photo repositories. Every truth was re-checked against the code as it stands now, with extra scrutiny on the files the fixes touched.

## Goal Achievement

### Observable Truths (ROADMAP Success Criteria)

| # | Truth | Status | Evidence |
| - | ----- | ------ | -------- |
| 1 | Admin can suspend (finite), ban, lift, each with a required reason; immediate effect, append-only storage, audit row each | VERIFIED | `AdminModerationController` exposes `/users/{id}/suspend`, `/ban`, `/lift`. Request DTOs require `reasonCode` (`@NotNull`) and `reason` (`@NotBlank`, `@Size(max=1000)`); `durationDays` is `@Min(1) @Max(365)`. `AdminModerationActions` locks the user row (`lockById`), delegates to `SanctionService` (revokes refresh tokens, ends matches, denylists the email on ban, evicts the gate), and writes one audit row (`USER_SUSPENDED`, `USER_BANNED`, `SANCTIONS_LIFTED`) through `AdminAuditService.record` in the same `@Transactional`. A suspend with an open BAN gives 409 `USER_ALREADY_BANNED`; a repeat ban gives `applied=false` with no audit row; a lift with nothing open writes no audit row. Rows are never deleted: lift stamps `lifted_at` and `lifted_by_admin_id` on the row, and the lift itself is recorded in the audit log. V28 `uq_user_sanctions_open_ban` backs the single-open-BAN rule. 16 tests in `AdminSanctionActionsIntegrationTest` pass, including a concurrent-ban case. |
| 2 | Admin can warn: notice plus audit entry, no change to access | VERIFIED | `/users/{id}/warn` goes through `AdminModerationActions.warn`, which appends a `user_warnings` row (V29, no update path, no triggers), writes a `USER_WARNED` audit row in the same transaction and publishes a `WARNING` notice. It touches neither `SanctionService` nor tokens. 9 tests in `AdminWarnIntegrationTest` pass. |
| 3 | Admin can remove a user or cat photo; hidden everywhere including renditions; originals preserved in a private quarantine with cleanup retried after commit; removed photo no longer counts toward the cap | VERIFIED | `PhotoRemovalService.remove` soft-removes under `findByIdForUpdate`: ACTIVE becomes REMOVED with admin id, time, reason and `quarantine_state=PENDING`, the row is kept and `display_order` is untouched. REMOVED is a no-op (`applied=false`); a non-ACTIVE photo is 409; an unknown id is 404. Read paths (`DiscoveryService`, `MatchService`, `ChatService`, `BlockService`, `PhotoService`, `CatPhotoService`, and the `SwipeRepository` feed SQL) filter `status == 'ACTIVE'`. Caps count only ACTIVE and PENDING (`PhotoService` lines 59-60, `CatPhotoService` lines 63-64). The quarantine runs after commit: `PhotoQuarantineService.quarantine` copies every present key, deletes the public keys only after all copies returned, then marks DONE with a conditional update. If no key exists in either bucket the row stays PENDING (WR-04). `PhotoQuarantineSweeper` retries PENDING rows older than 120 s, 50 per type, and pages past failing rows so they cannot starve newer ones (WR-03). The constructor refuses a blank quarantine bucket or one equal to the public bucket; the bucket is created with a plain create request (no policy, no ACL). Tests: `AdminPhotoQuarantineIntegrationTest` (real MinIO, anonymous GET of a quarantined key is not 200, positive control is 200), `PhotoQuarantineSweeperIntegrationTest` (16), `AdminPhotoVisibilityIntegrationTest` (6, each with positive controls), `PhotoRemovalOwnerRulesIntegrationTest` (13). |
| 4 | After removal, warning, suspension or ban the user gets an email (plus push where tokens exist) stating the reason and how to contest it, with no reporter identity | VERIFIED | `AdminModerationActions` publishes `ModerationNoticeEvent` for WARNING, SUSPENSION, BAN and PHOTO_REMOVED, and not for lift or any no-op. The event carries only user id, kind, reference id, reason label, reason text and `endsAt`, with no report or reporter field. `ModerationNoticeEmailRenderer` uses a fixed subject per kind, HTML-escapes every interpolated value, states the reason label and text, quotes the reference id and names the configured appeal address (`To contest this decision, email ... and quote reference ...`). It contains no URL other than that address. The push body carries the label and the appeal address but not the admin's free text. `PushNotificationService.notifyModerationNotice` skips the restricted-account gate so a just-sanctioned user still gets the notice. `ModerationAppealContact` plus the `application.yml` default (empty, so blank fails startup) are covered by `ModerationPropertiesStartupTest` (blank, no `@` and missing all fail). `ModerationNoticeFailureIntegrationTest` includes a case with a report against the user and asserts the notice contains no report or reporter detail. |
| 5 | Notices send asynchronously after commit; a failing email or push never rolls back the sanction or removal | VERIFIED | `ModerationNoticeListener.onNotice` is `@Async` plus `@TransactionalEventListener(AFTER_COMMIT)`. The email and push each sit in their own try/catch, so neither failure skips the other or propagates, and logs carry the kind only. `ModerationNoticeFailureIntegrationTest` has email-throws, push-throws and both-throw cases (the warn still returns 200 and the rows persist), a check that the warning row is visible to a second connection at send time, and a check that 400, 404 and 401 send nothing. The quarantine listener and sweeper run the same way (after commit, off the request thread). |

**Score:** 5/5 truths verified (0 present but behavior-unverified).

### Plan-level truths and prohibitions

All must-have truths in plans 01-06 were checked against code and tests. Each behavior-dependent one has a passing named test: concurrent ban, concurrent photo removal, after-commit visibility, channel isolation, copy-before-delete ordering, partial-state recovery and sweeper starvation. The judgment-tier prohibitions (no access change from a warning, no reporter in any notice, no free text in push, no URL other than the appeal address, no storage change in the request transaction, no public quarantine bucket, no public delete before all copies, owner cannot touch REMOVED photos, no audit or notice on no-ops and rejections, lift sends no notice) were checked by code reading and by the tests above. These verdicts are LLM-judge, so non-authoritative. The plans mark them `resolved`, and the human UAT (33 passed, 0 issues) and `21-SECURITY.md` (`threats_open: 0`) corroborate them.

### Required Artifacts

| Artifact | Status | Details |
| -------- | ------ | ------- |
| `V29__moderation_warnings_and_photo_removal.sql` | VERIFIED | `user_warnings` with FKs, no ON DELETE on user and admin, `report_id` ON DELETE SET NULL, removal columns on both photo tables, partial PENDING indexes. `ModerationV29MigrationTest` passes (8). |
| `AdminModerationActions.kt` | VERIFIED | warn, suspend, ban, lift and removePhoto, each transactional, with an audit row and a notice where required. |
| `AdminModerationController.kt` | VERIFIED | Five routes, acting admin from `@AuthenticationPrincipal AdminPrincipal`. |
| `PhotoRemovalService.kt`, `PhotoQuarantineService.kt`, `PhotoQuarantineSweeper.kt`, `PhotoQuarantineListener.kt` | VERIFIED | Substantive and wired (actions publish `PhotoQuarantineRequestedEvent`; the sweeper calls `quarantine(kind, id)`). |
| `ModerationNoticeListener.kt`, `ModerationNoticeEvents.kt`, `ModerationNoticeEmailRenderer.kt`, `PushNotificationService.notifyModerationNotice` | VERIFIED | The exhaustive `when` over `SanctionReasonCode` and `NoticeKind` breaks the build if a case is added unlabelled. |
| `PhotoService.kt`, `CatPhotoService.kt`, `CatProfileService.kt` | VERIFIED | Owner delete refuses REMOVED and renumbers only non-removed rows. Cat delete aborts when a removed photo is still PENDING (WR-01). |

### Key Link Verification

| From | To | Status |
| ---- | -- | ------ |
| Controller | `AdminModerationActions` (all five actions) | WIRED |
| `AdminModerationActions` | `AdminAuditService.record` (same transaction) | WIRED |
| `AdminModerationActions` | `SanctionService.suspend/ban/lift` and `PhotoRemovalService.remove` | WIRED |
| `AdminModerationActions` | `ModerationNoticeListener` (publishEvent, after commit) | WIRED |
| `AdminModerationActions` | `PhotoQuarantineListener` (`PhotoQuarantineRequestedEvent`) | WIRED |
| `ModerationNoticeListener` | `EmailSender` and `PushNotificationService.notifyModerationNotice` | WIRED |
| `PhotoQuarantineSweeper` | `PhotoQuarantineService.quarantine` | WIRED |

### Data-Flow Trace (Level 4)

| Artifact | Data | Source | Real data | Status |
| -------- | ---- | ------ | --------- | ------ |
| Notice email and push | reason label, reason text, reference id, `endsAt`, appeal address | admin request, persisted row id, injected Clock, `app.moderation.appeal-email` | yes | FLOWING |
| Quarantine | keys | `user_photos` and `cat_photos` rows, real S3 copy and delete | yes (MinIO integration test) | FLOWING |
| Hidden photos | status filters | DB queries (`SwipeRepository`) and entity filters | yes | FLOWING |

### Behavioral Spot-Checks

| Behavior | Evidence | Status |
| -------- | -------- | ------ |
| Phase-21 test suites | Gradle result XMLs dated 2026-12-14 for all 15 `moderation.admin` classes, `AdminAuditIntegrationTest` and `AdminDocsConsistencyTest`: 0 failures, 0 errors, 0 skipped. The caller reported the full suite green (1118 tests, 0 failures, 1 skipped). No `src/` change since the last commit. | PASS |

I read the existing result files and did not re-run the suite.

### Probe Execution

SKIPPED. The phase declares no `probe-*.sh`.

### Requirements Coverage

| Requirement | Source Plan | Description | Status | Evidence |
| ----------- | ----------- | ----------- | ------ | -------- |
| SANC-01 | 21-03 | Suspend, ban, lift; append-only | SATISFIED | Truth 1 |
| SANC-07 | 21-01 | Warn: notice plus audit, no access change | SATISFIED | Truth 2 |
| ADM-04 | 21-04, 21-05, 21-06 | Remove photo; hidden; quarantine; retries | SATISFIED | Truth 3 |
| PHOTO-04 | 21-06 | Removed photo does not count toward the upload cap | SATISFIED | Truth 3, cap tests (user and cat) |
| ADM-06 | 21-02, 21-03, 21-04 | Email and push with reason and how to contest, no reporter | SATISFIED | Truth 4 |
| NOTE-02 | 21-02 | Async after commit; failure never rolls back | SATISFIED | Truth 5 |

All six IDs appear in plan frontmatter and are marked Complete in REQUIREMENTS.md. No orphaned requirement is mapped to Phase 21.

### Anti-Patterns Found

No `TBD`, `FIXME` or `XXX` markers were found in the phase's files. No stubs: every artifact is substantive and wired.

### Deferred Items

None. Phase 22 (report triage) and Phase 23 (photo review queue) do not own any Phase 21 truth.

### Human Verification Required

None outstanding. The UAT is complete: 33 passed, 0 issues.

### Gaps Summary

No gaps. Advisory only (see frontmatter): the WR-02 row lock on owner delete has no racing test, and REVIEW-FIX asks for a human to confirm the locking semantics. It does not block the phase, because the plan truths concern the already-REMOVED case and that is tested.

Design notes, not gaps:
- SC1 says "lifting adds a record". The implementation stamps `lifted_at` on the existing sanction row (the Phase 20 D-07 design) and adds a `SANCTIONS_LIFTED` audit record. Nothing is deleted.
- The admin's free-text reason goes verbatim into the notice email. Keeping reporter details out of that text is an operator responsibility, which the code cannot enforce.

---

_Verified: 2026-12-14_
_Verifier: Claude (gsd-verifier)_
