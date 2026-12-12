---
phase: 20-sanction-enforcement
reviewed: 2026-12-12T00:00:00Z
depth: standard
files_reviewed: 19
files_reviewed_list:
  - docs/API.md
  - docs/CONFIGURATION.md
  - docs/openapi.yaml
  - src/main/kotlin/com/catspell/api/auth/model/UserRepository.kt
  - src/main/kotlin/com/catspell/api/auth/service/AuthService.kt
  - src/main/kotlin/com/catspell/api/auth/service/EmailChangeService.kt
  - src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt
  - src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt
  - src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt
  - src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt
  - src/main/resources/db/migration/V28__harden_sanction_integrity.sql
  - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailServiceTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailV28UpgradeTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionConcurrentBanIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDenylistOwnershipIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDocsConsistencyTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionEmailChangeDenylistIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionServiceBanLockTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt
findings:
  critical: 1
  warning: 1
  info: 3
  total: 5
status: issues_found
---

# Phase 20: Code Review Report

**Reviewed:** 2026-12-12
**Depth:** standard
**Files Reviewed:** 19
**Status:** issues_found

## Summary

The per-sanction denylist ownership (V28 composite key, `insertIfAbsent` with `ON CONFLICT (email_hash, source_sanction_id)`, `deleteBySourceSanctionId`), the open-BAN partial unique index and the `FOR NO KEY UPDATE` serialization inside `SanctionService.ban` are sound for the paths they cover. Denylist checks in `register`, `requestChange` and `confirmEmailChange` are ordered correctly and match the docs. The remaining defects are all one theme: `ban()` documents "every writer of BAN rows must go through it" and relies on the users-row lock, but two other writers of denylist state (`AuthService.confirmEmailChange` and `SanctionService.lift`) do not take that lock. Confirm also decides from the TTL-cached gate instead of the database.

## Critical Issues

### CR-01: `confirmEmailChange` writes a ban-owned denylist row without the user lock, from a cached gate read (permanent orphan row / undenied new mailbox)

**File:** `src/main/kotlin/com/catspell/api/auth/service/AuthService.kt:247-251`
**Issue:** After swapping the email, the code calls `accountAccessGate.restrictionOf(user.id!!)` and, if it reports a BAN, calls `bannedEmailService.deny(newEmail, userId, sanctionId)`. This has no serialization with `ban()` / `lift()` and reads the Caffeine cache (up to 60 s stale, evicted only after commit of the other transaction), not the database. Two interleavings:

1. **Orphaned, unreleasable denylist row.** Confirm reads the gate and sees an open BAN. Before confirm commits, `lift()` commits, stamping `lifted_at` and calling `releaseForSanction(banId)`. Confirm then inserts `(hash(newEmail), banId)`. That sanction is already lifted, so no later `lift` can ever delete the row. The mailbox is denied permanently, with no operator path short of manual SQL. This is the exact failure WR-03 set out to remove. A stale cache hit (ban already lifted, entry not yet evicted) produces the same result.
2. **New mailbox not denied.** `ban()` locks the users row (nothing in the confirm transaction has flushed an UPDATE of `users` yet, because Hibernate defers it and the gate query touches a different table), reads the OLD email and denies it. Confirm concurrently reads the gate before the ban commits (empty or cached-empty), swaps to the new email and commits. The banned account now holds an email that is not on the denylist, which is Pitfall 10 reopened.

The window includes the ban's match teardown, so it is not negligible.

**Fix:** Serialize confirm with the same lock and read sanctions from the database inside that lock.
```kotlin
// AuthService.confirmEmailChange, before the swap
val request = ...                       // existing lookup + expiry + isDenied + markUsed
userRepository.lockById(request.user.id!!)          // same lock as ban()/lift()
val ban = userSanctionRepository.findOpenByUserIds(listOf(request.user.id!!), clock.instant())
    .firstOrNull { it.type == SanctionType.BAN }
// ... swap email ...
ban?.let { bannedEmailService.deny(request.newEmail, user.id!!, it.id!!) }
```
Add a concurrent test (confirm racing `ban` and confirm racing `lift`) next to `SanctionDenylistOwnershipIntegrationTest`. No current test covers either interleaving.

## Warnings

### WR-01: `SanctionService.lift` does not take the user-row lock, so a racing `ban()` can silently lose the ban

**File:** `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt:126-139`
**Issue:** `ban()` serializes on `lockById`, but `lift()` reads and stamps open rows with no lock. If `lift` has read the open BAN but not committed, a concurrent `ban()` takes the lock, sees the BAN as still open and returns it as the idempotent result, writing nothing. `lift` then commits. The operator's second `ban` call returns success, but the user ends with no open sanction, no denylist row and no event. Two concurrent `lift` calls also both publish an event and both return the full count.
**Fix:** Take the lock first, then read.
```kotlin
@Transactional
fun lift(userId: UUID, adminId: UUID): Int {
    if (userRepository.lockById(userId).isEmpty()) return 0
    val now = clock.instant()
    val open = userSanctionRepository.findOpenByUserIds(listOf(userId), now)
    ...
```

## Info

### IN-01: `ban()` fetches the user twice

**File:** `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt:93,98`
**Issue:** `lockById` already runs a statement against the users row; `findById` then loads it again only to read `email`. The second `orElseThrow` is unreachable after a non-empty lock result.
**Fix:** Keep the `lockById` guard and read the email from the single `findById`, or have the lock query also return `email`.

### IN-02: V28 migration hard-codes the PK constraint name and aborts startup on legacy duplicates

**File:** `src/main/resources/db/migration/V28__harden_sanction_integrity.sql:24,31`
**Issue:** `DROP CONSTRAINT banned_emails_pkey` depends on Postgres' default name from V27. `CREATE UNIQUE INDEX` fails the whole deployment if any environment holds two open BANs for one user. The header documents the precondition, and `BannedEmailV28UpgradeTest` pins the failure, so this is deliberate. It is still a startup-blocking outcome for any environment that does not match the "no production rows" assumption (for example staging seeded by hand).
**Fix:** Use `DROP CONSTRAINT IF EXISTS`, and confirm staging and production have no duplicate open BANs before release (`SELECT user_id FROM user_sanctions WHERE type='BAN' AND lifted_at IS NULL GROUP BY 1 HAVING COUNT(*)>1`).

### IN-03: V28 upgrade test is brittle and leaks databases

**File:** `src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailV28UpgradeTest.kt:29-38,185`
**Issue:** The two scratch databases are never dropped (only `DROP IF EXISTS` on the next run), and the assertion matches `banned_emails_pkey` inside the driver's error message text. Both are harmless today but break if Postgres wording or the constraint name changes.
**Fix:** Drop the databases in `@AfterEach`, and assert on `SQLException.sqlState == "23505"` instead of message text.

---

_Reviewed: 2026-12-12_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
