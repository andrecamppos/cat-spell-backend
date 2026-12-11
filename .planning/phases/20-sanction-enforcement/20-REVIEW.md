---
phase: 20-sanction-enforcement
reviewed: 2026-12-11T00:00:00Z
depth: standard
files_reviewed: 58
files_reviewed_list:
  - docs/API.md
  - docs/CONFIGURATION.md
  - docs/openapi.yaml
  - src/main/kotlin/com/catspell/api/auth/model/RefreshTokenRepository.kt
  - src/main/kotlin/com/catspell/api/auth/service/AuthService.kt
  - src/main/kotlin/com/catspell/api/chat/config/WebSocketConfig.kt
  - src/main/kotlin/com/catspell/api/chat/service/ChatService.kt
  - src/main/kotlin/com/catspell/api/chat/session/StompSessionRegistry.kt
  - src/main/kotlin/com/catspell/api/chat/session/StompSessionTerminator.kt
  - src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt
  - src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt
  - src/main/kotlin/com/catspell/api/common/security/AccountRestrictionProblem.kt
  - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt
  - src/main/kotlin/com/catspell/api/common/security/WebSocketAuthInterceptor.kt
  - src/main/kotlin/com/catspell/api/discovery/model/SwipeRepository.kt
  - src/main/kotlin/com/catspell/api/discovery/service/DiscoveryService.kt
  - src/main/kotlin/com/catspell/api/match/service/MatchService.kt
  - src/main/kotlin/com/catspell/api/moderation/event/SanctionEnforcementListener.kt
  - src/main/kotlin/com/catspell/api/moderation/event/SanctionEvents.kt
  - src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt
  - src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt
  - src/main/kotlin/com/catspell/api/moderation/model/SanctionReasonCode.kt
  - src/main/kotlin/com/catspell/api/moderation/model/SanctionType.kt
  - src/main/kotlin/com/catspell/api/moderation/model/UserSanction.kt
  - src/main/kotlin/com/catspell/api/moderation/model/UserSanctionRepository.kt
  - src/main/kotlin/com/catspell/api/moderation/service/AccountAccessGate.kt
  - src/main/kotlin/com/catspell/api/moderation/service/ActiveRestriction.kt
  - src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt
  - src/main/kotlin/com/catspell/api/moderation/service/InteractionPolicy.kt
  - src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt
  - src/main/kotlin/com/catspell/api/push/presence/PresenceRegistry.kt
  - src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt
  - src/main/resources/application.yml
  - src/main/resources/db/migration/V27__create_user_sanctions.sql
  - src/test/kotlin/com/catspell/api/chat/ChatServiceDeliverUnreadTest.kt
  - src/test/kotlin/com/catspell/api/match/MatchServiceTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/AccountAccessGateTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailServiceTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/FeedSanctionPredicateIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/InteractionPolicyTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/PushSanctionSuppressionIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAccessTokenIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionActions.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAuthEnforcementIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionChatMatchEnforcementIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDiscoveryEnforcementIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDocsConsistencyTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionFixturesBaselineIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionMatchSemanticsIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionRouteSweepIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionServiceIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionTestSupport.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionVisibilityMatrixIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/StompForcedCloseIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/StompSanctionEnforcementIntegrationTest.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/StompTestSupport.kt
  - src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt
  - src/test/kotlin/com/catspell/api/push/PresenceRegistryTest.kt
  - src/test/kotlin/com/catspell/api/push/PushNotificationServiceTest.kt
findings:
  critical: 0
  warning: 4
  info: 6
  total: 10
status: issues_found
---

# Phase 20: Code Review Report

**Reviewed:** 2026-12-11
**Depth:** standard
**Files Reviewed:** 58
**Status:** issues_found

## Summary

All production files plus the docs were read in full; the large test suite was skimmed for reliability patterns (sleeps, vacuous assertions) and the docs-consistency test was read. The core enforcement surfaces hold up under review: the JWT filter gates after token validation and outside the token try block, the refresh gate runs before the revoked/reuse branch, STOMP frames are dropped by returning null (not throwing), the feed SQL predicate matches the gate's strict `ends_at > now` boundary, cache eviction runs AFTER_COMMIT, and every visibility surface routes through `InteractionPolicy`. No direct authentication bypass was found.

The gaps are around the email denylist and data-integrity of the sanction rows: the denylist can be bypassed through the email-change flow, denylist rows are not reference counted across sanctions, a concurrent double ban can write duplicate open BAN rows, and the register endpoint discloses ban status for arbitrary mailboxes to unauthenticated callers.

## Warnings

### WR-01: Denylist bypass via email change (banned mailbox can be attached to a fresh account)

**File:** `src/main/kotlin/com/catspell/api/auth/service/EmailChangeService.kt:64` and `src/main/kotlin/com/catspell/api/auth/service/AuthService.kt:227-245`
**Issue:** The denylist is enforced only in `AuthService.register`. `EmailChangeService.requestChange` checks only `existsByEmail(newEmail)` and `confirmEmailChange` swaps the address without consulting `BannedEmailService.isDenied`. A banned person can register any account with a clean mailbox, verify it, then change its email to the banned mailbox (confirm link is delivered to the banned mailbox they control). The mailbox the ban was meant to lock out ends up on an active account, contradicting the documented guarantee ("a banned person cannot register again... under any spelling"). Only the reverse direction (a banned account swapping away) is handled.
**Fix:** Reject denied targets in both steps, with the same 403 used at register:
```kotlin
// EmailChangeService.requestChange, after the existsByEmail check
if (bannedEmailService.isDenied(newEmail)) throw AccountRestrictedException(SanctionType.BAN)

// AuthService.confirmEmailChange, before markUsed / the swap
if (bannedEmailService.isDenied(request.newEmail)) throw AccountRestrictedException(SanctionType.BAN)
```

### WR-02: Concurrent `ban()` can write duplicate open BAN rows (no uniqueness guarantee)

**File:** `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt:90-106`, `src/main/resources/db/migration/V27__create_user_sanctions.sql:28`
**Issue:** Idempotency is a read-then-insert (`findOpenByUserIds` then `save`) in a READ COMMITTED transaction with no lock and no database constraint. Two concurrent bans of the same user (double-click in the operator panel, retry after timeout) both pass the check and both append a BAN row, both publish events, and the second `deny` is a silent no-op. The KDoc promises "nothing else is written or published" for an already-banned user. `lift` copes (it lifts all open rows) but the audit history is polluted and `source_sanction_id` points at only one of them (see WR-03).
**Fix:** Add a partial unique index and treat the conflict as the idempotent path:
```sql
CREATE UNIQUE INDEX uq_user_sanctions_open_ban ON user_sanctions (user_id)
    WHERE type = 'BAN' AND lifted_at IS NULL;
```
Catch `DataIntegrityViolationException` around the save (or lock the user row with `SELECT ... FOR UPDATE` before the check) and return the existing open BAN.

### WR-03: Denylist rows are not reference counted; lifting one ban can unblock a mailbox another active ban still owns

**File:** `src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt:30-41`, `src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt:13-31`
**Issue:** The hash is keyed on the normalized address (trim, lowercase, strip `+suffix`), so distinct accounts `a@x.com` and `a+1@x.com` (both legal because `existsByEmail` compares raw strings) map to one row. `insertIfAbsent` makes the second ban a no-op, so the row's `source_sanction_id` is the first ban only. Lifting the first ban deletes the row (`deleteBySourceSanctionId`) while the second account is still banned, and the mailbox becomes registrable again. The same applies to the email-change path (`deny(request.newEmail, ...)` with an already present hash).
**Fix:** Key rows by (email_hash, source_sanction_id) so each sanction owns its own row, and have `isDenied` use `existsByEmailHash`; or on release, re-point the row to another still-open BAN that references the same hash instead of deleting it.

### WR-04: Unauthenticated ban-status oracle for arbitrary mailboxes on register

**File:** `src/main/kotlin/com/catspell/api/auth/service/AuthService.kt:57-62`
**Issue:** `register` answers 403 `ACCOUNT_BANNED` for any denied mailbox with no credentials. Anyone can probe whether a given person's email is banned (and, via the 409 on the next branch, whether it has an account), which is a disclosure the login path deliberately avoids ("sanction status is never revealed to someone who does not know the password"). The age gate and invite gate run first but do not rate-limit this probe beyond the generic limiter.
**Fix:** If the product accepts this tradeoff, document it as an accepted risk and make sure the register rate limit covers it. Otherwise return the generic outcome used for a duplicate/unverified signup (same body and status as a normal registration, and send no verification mail) so a banned mailbox is indistinguishable from a fresh one.

## Info

### IN-01: Unsalted SHA-256 of an email is reversible by dictionary attack

**File:** `src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt:25-28`
**Issue:** Email addresses are low entropy and enumerable; an attacker with read access to `banned_emails` (backup, SQL injection elsewhere) can confirm membership of known addresses, and breach corpora make bulk recovery feasible. "No plaintext stored" overstates the protection.
**Fix:** Use HMAC-SHA256 with a server-side secret (pepper) from configuration instead of a bare digest, keeping the 64-char hex format so the schema is unchanged.

### IN-02: `suspend()` does not verify the target user exists; behaviour differs from `ban()`

**File:** `src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt:41-70`
**Issue:** `ban` throws `ResourceNotFoundException` for an unknown user, but `suspend` inserts directly. In production the FK raises `DataIntegrityViolationException` (mapped to a generic 500), while in the Hibernate-generated test schema (no FK, per the `UserSanction` KDoc) it silently succeeds, so tests cannot catch it. Same for `adminId`.
**Fix:** `userRepository.existsById(userId)` check up front (throw `ResourceNotFoundException`), mirroring `ban`.

### IN-03: `endMatch` timestamps with `Instant.now()` while the rest of the phase uses the injected `Clock`

**File:** `src/main/kotlin/com/catspell/api/match/service/MatchService.kt:85`
**Issue:** `ban()` goes through `endMatch`, which stamps `endedAt` with the wall clock, unlike the sanction timestamps taken from `Clock`. A frozen/offset test clock yields inconsistent `ended_at` vs `starts_at`.
**Fix:** Inject `Clock` into `MatchService` and use `clock.instant()`.

### IN-04: After a suspension ends, a stale client refresh token triggers the reuse branch and signs out other sessions

**File:** `src/main/kotlin/com/catspell/api/auth/service/AuthService.kt:121-126`
**Issue:** Suspension revokes all refresh tokens and the refresh gate returns 403 without discarding them. Once the suspension ends, a device still holding a revoked token gets 401 "Token reuse detected" and `revokeAllUserTokens` kills any session the user has since created on another device. Behaviour is consistent with D-09 but surprising; the API doc should tell clients to drop the stored refresh token on `ACCOUNT_SUSPENDED`/`ACCOUNT_BANNED`, or the reuse branch should skip tokens revoked by a sanction.
**Fix:** Document the client obligation in `docs/API.md`, or record a `revoked_reason` and skip reuse-revocation for sanction-revoked tokens.

### IN-05: Forced STOMP close misses sessions not yet in `PresenceRegistry`

**File:** `src/main/kotlin/com/catspell/api/chat/session/StompSessionTerminator.kt:28-30`, `src/main/kotlin/com/catspell/api/push/presence/StompPresenceListener.kt:24-29`
**Issue:** `closeAllFor` enumerates `PresenceRegistry`, which is populated on `SessionConnectedEvent` (after CONNECT is processed). A session whose CONNECT passed the gate just before the commit but whose CONNECTED event has not fired is not closed. The per-frame gate still drops its next inbound frame (the documented floor), and no outbound content reaches it because the other party is hidden, so impact is a lingering idle socket. Closing by user via `StompSessionRegistry` (store the user id at CONNECT) would remove the window.
**Fix:** Track user id in `StompSessionRegistry` at CONNECT time and iterate that, or accept and document the window.

### IN-06: Fixed `Thread.sleep` in negative-assertion tests

**File:** `src/test/kotlin/com/catspell/api/moderation/sanction/StompSanctionEnforcementIntegrationTest.kt:119,165,213`
**Issue:** 2000 ms and 500 ms sleeps are used to prove "nothing happened". They slow the suite and are timing-dependent (a slow CI box can persist the frame after the assertion). The positive control send before the sleep mitigates but does not eliminate this.
**Fix:** Use Awaitility `during(...)`/`atMost` with a poll on the absence condition, or wait on the control message arriving after the dropped one (ordering is preserved per session, but across sessions use the observable closed-session signal already asserted).

---

_Reviewed: 2026-12-11_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_
