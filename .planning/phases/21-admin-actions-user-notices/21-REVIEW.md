---
phase: 21-admin-actions-user-notices
reviewed: 2026-12-13T00:00:00Z
depth: standard
files_reviewed: 30
files_reviewed_list:
  - .env.example
  - docs/API.md
  - docs/CONFIGURATION.md
  - docs/openapi.yaml
  - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
  - src/main/kotlin/com/catspell/api/admin/audit/AdminAuditAction.kt
  - src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt
  - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt
  - src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt
  - src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt
  - src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt
  - src/main/kotlin/com/catspell/api/email/service/ModerationNoticeEmailRenderer.kt
  - src/main/kotlin/com/catspell/api/moderation/controller/AdminModerationController.kt
  - src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeEvents.kt
  - src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt
  - src/main/kotlin/com/catspell/api/moderation/event/PhotoQuarantineEvents.kt
  - src/main/kotlin/com/catspell/api/moderation/event/PhotoQuarantineListener.kt
  - src/main/kotlin/com/catspell/api/moderation/model/AdminModerationDtos.kt
  - src/main/kotlin/com/catspell/api/moderation/model/PhotoKind.kt
  - src/main/kotlin/com/catspell/api/moderation/model/UserWarning.kt
  - src/main/kotlin/com/catspell/api/moderation/model/UserWarningRepository.kt
  - src/main/kotlin/com/catspell/api/moderation/service/ModerationAppealContact.kt
  - src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt
  - src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt
  - src/main/kotlin/com/catspell/api/moderation/service/WarningService.kt
  - src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt
  - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
  - src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt
  - src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt
  - src/main/resources/application.yml
  - src/main/resources/db/migration/V29__moderation_warnings_and_photo_removal.sql
findings:
  critical: 0
  warning: 4
  info: 4
  total: 8
status: issues_found
---

# Phase 21: Code Review Report

**Reviewed:** 2026-12-13
**Depth:** standard
**Files Reviewed:** 30 (plus a skim of the phase's test files for weak assertions)
**Status:** issues_found

## Summary

The audited-action wrapper, soft-removal service, quarantine service, notice listener and renderer are well constructed. Audit rows are written in the same transaction as the mutation. Notices and quarantine moves run only after commit. The HTML notice is escaped, subjects are fixed text, and logs avoid keys and reason text. Photo visibility filters (discovery SQL, match, chat, block list, owner views) all filter on `status = 'ACTIVE'`, so removed photos do not leak. No security vulnerabilities were found.

Four robustness defects remain. They are all in the evidence-preservation path (D-13/D-15), which is the main safety property of this phase:

- An owner-side delete can destroy evidence in a race.
- Deleting a cat profile destroys evidence exactly when quarantine failed.
- The sweeper can starve behind permanently failing rows.
- A photo whose objects are absent from both buckets is silently marked DONE.

## Warnings

### WR-01: Cat profile deletion destroys unquarantined evidence when quarantine fails

**File:** `src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt:89-101`
**Issue:** The quarantine attempt for REMOVED/PENDING photos is wrapped in a catch that only logs. The next loop then deletes every key of every photo from the public bucket, and `deleteAll` removes the rows. If quarantine failed (storage outage, missing quarantine bucket, the exact conditions the sweeper exists for), the evidence objects and the removal facts (who, why, when) are permanently destroyed. This defeats the stated purpose of the block (the comment says the evidence must not vanish with the cascade). The failure path is the one where it matters.
**Fix:** After a failed quarantine, do not delete that photo's objects and do not proceed silently. Either abort the deletion with a retryable error, or skip the storage delete for photos still PENDING:
```kotlin
val unquarantined = mutableSetOf<UUID>()
photos.filter { it.status == PhotoStatus.REMOVED && it.quarantineState == QuarantineState.PENDING }.forEach { photo ->
    val done = try { photoQuarantineService.quarantine(PhotoKind.CAT, requireNotNull(photo.id)) || /* re-read state */ false }
    catch (e: Exception) { false }
    if (!done) unquarantined += requireNotNull(photo.id)
}
if (unquarantined.isNotEmpty()) throw IllegalStateException("Cat has removed photos awaiting quarantine; retry later")
```
The row deletion also loses the DB evidence, so failing the request is the safer choice.

### WR-02: Owner delete can race a moderator removal and destroy the evidence

**File:** `src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt:127-141` and `src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt:130-146`
**Issue:** `deletePhoto` loads the photo with `findByIdAndUserId` (no lock) and checks `status == REMOVED`. A moderator removal that commits between the load and the delete is not seen. The owner's transaction still sees ACTIVE, deletes the S3 objects and the row. Consequences:
- The evidence is gone.
- The admin gets a success response with an audit row and a notice for a photo that no longer exists.
- The queued quarantine event finds no row and silently no-ops.

The removal service takes a row lock (`findByIdForUpdate`) to serialize against other removals, but the owner path does not take part in that lock.
**Fix:** Load under the same lock in the delete paths (or add a locking variant of `findByIdAndUserId`) so the status check happens after any in-flight removal commits:
```kotlin
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT p FROM UserPhoto p WHERE p.id = :id AND p.user.id = :userId")
fun findByIdAndUserIdForUpdate(id: UUID, userId: UUID): UserPhoto?
```
The same applies to `confirmUpload`, which is less critical because removal requires ACTIVE.

### WR-03: Quarantine sweeper can starve behind permanently failing rows

**File:** `src/main/kotlin/com/catspell/api/common/scheduling/PhotoQuarantineSweeper.kt:46-51` (queries at `UserPhotoRepository.kt:48-52`, `CatPhotoRepository.kt:50-54`)
**Issue:** Each run fetches the same first page (`PageRequest.of(0, 50)`, oldest `removedAt` first). A row that fails every time keeps its place at the head: a 403 on `headObject` (rethrown by `existsIn`), a key the store rejects, or a poison row. With 50 or more such rows per type, every newer PENDING row is never reached and stays public indefinitely. The failure is logged only as a warning with no escalation.
**Fix:** Page past failures within a run (keyset on `(removedAt, id)`), or track attempts and back off. A minimal version is to loop pages using the last seen `(removedAt, id)` until a page comes back short, so a poison row costs one retry per sweep and does not block others.

### WR-04: A photo is marked DONE when none of its objects exist in either bucket

**File:** `src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt:86-111`
**Issue:** If every key is missing from the source (`copyToQuarantine` returns false) and absent from quarantine (`existsIn` returns false), `present` is empty and Phase 3 still marks the row DONE. `existsIn` treats any 404 from `headObject` as "missing", and HEAD has no body, so a missing quarantine bucket also looks like a missing key. A transient or misconfigured source answering NoSuchKey (for example a wrong `storage.s3.bucket` after a config change) therefore finalizes rows with evidence never preserved, and the sweeper will never revisit them. The only trace is one warn line per key.
**Fix:** Do not mark DONE when the row has keys but none could be confirmed in quarantine; leave it PENDING (or use a distinct terminal state such as `MISSING`) so an operator can see it:
```kotlin
if (keys.isNotEmpty() && present.isEmpty()) {
    log.warn("No photo object found in storage, left pending: kind={} photoId={}", kind, photoId)
    return false
}
```

## Info

### IN-01: Suspension end rendered as raw ISO instant in the push body

**File:** `src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt:68`
**Issue:** `" until $it"` produces `2026-12-20T10:15:30.123456789Z` on a lock screen (and the same in the email). Readable by developers, poor for users.
**Fix:** Format with a fixed `DateTimeFormatter` (for example UTC date and time truncated to minutes, labelled UTC) in both the push and the renderer.

### IN-02: Duplicated user/cat branches and a throwaway `Removal` holder in `PhotoRemovalService`

**File:** `src/main/kotlin/com/catspell/api/moderation/service/PhotoRemovalService.kt:37-77`
**Issue:** The two `mark` lambdas assign the same six fields on two entity types. The private `Removal` class only exists to carry values to them. Adding a field (a new removal column) has to be changed in two places. This is a maintainability risk, not a bug.
**Fix:** Extract a small private function per entity, or put a shared interface/mapper for the removal columns on both entities.

### IN-03: `ensureBucket` logs a misleading message when another instance wins the create

**File:** `src/main/kotlin/com/catspell/api/moderation/service/PhotoQuarantineService.kt:72-79`
**Issue:** With several instances starting together, the loser gets `BucketAlreadyOwnedByYou`/`BucketAlreadyExists` and logs "Could not create the photo quarantine bucket", which reads like a failure and pages operators for a benign race.
**Fix:** Catch `BucketAlreadyOwnedByYouException` (and treat `BucketAlreadyExistsException` like it) and log at info or debug.

### IN-04: `ModerationNoticeEvent` auto-generated `toString` includes the free-text reason and user id

**File:** `src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeEvents.kt:19-26`
**Issue:** The class contract says logs never carry the reason text, but the data class `toString()` prints it. Any debug-level event logging, framework error message or future `log.x("{}", event)` would leak the admin's free text and the user id.
**Fix:** Override `toString()` to print only `kind` and `referenceId`, or exclude `reasonText` from it.

---

_Reviewed: 2026-12-13_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
