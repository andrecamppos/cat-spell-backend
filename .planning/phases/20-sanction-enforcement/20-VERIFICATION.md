---
phase: 20-sanction-enforcement
verified: 2026-12-12T02:10:00Z
status: human_needed
score: 5/5 must-haves verified
covered_files:
  - ".planning/phases/20-sanction-enforcement/20-01-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-01-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-02-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-02-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-03-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-03-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-04-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-04-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-05-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-05-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-06-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-06-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-07-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-07-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-08-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-08-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-09-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-09-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-10-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-10-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-11-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-11-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-12-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-12-SUMMARY.md"
  - ".planning/phases/20-sanction-enforcement/20-13-PLAN.md"
  - ".planning/phases/20-sanction-enforcement/20-13-SUMMARY.md"
  - "docs/API.md"
  - "docs/CONFIGURATION.md"
  - "docs/openapi.yaml"
  - "src/main/kotlin/com/catspell/api/auth/model/UserRepository.kt"
  - "src/main/kotlin/com/catspell/api/auth/service/AuthService.kt"
  - "src/main/kotlin/com/catspell/api/auth/service/EmailChangeService.kt"
  - "src/main/kotlin/com/catspell/api/chat/service/ChatService.kt"
  - "src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt"
  - "src/main/kotlin/com/catspell/api/common/security/WebSocketAuthInterceptor.kt"
  - "src/main/kotlin/com/catspell/api/discovery/service/DiscoveryService.kt"
  - "src/main/kotlin/com/catspell/api/match/service/MatchService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt"
  - "src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/AccountAccessGate.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/InteractionPolicy.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt"
  - "src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt"
  - "src/main/resources/db/migration/V28__harden_sanction_integrity.sql"
covered_digest: "v3:sha256:00bdb0d6c490c241ba8e3659262979a46d7832cc97dd0bf4fa830666b58b84cb"
behavior_unverified: 0
re_verification:
  previous_status: human_needed
  previous_score: 5/5
  gaps_closed:
    - "WR-01 (prior): change-email request and confirm now refuse a denied mailbox with 403 ACCOUNT_BANNED (plan 20-10)"
    - "WR-02 (prior): one open BAN per user, enforced by SanctionService.ban users-row lock plus uq_user_sanctions_open_ban (plans 20-11, 20-12)"
    - "WR-03 (prior): banned_emails rows owned per sanction, lift releases only its own rows (plan 20-11, V28)"
  gaps_remaining: []
  regressions: []
human_verification:
  - test: "Decide on CR-01 and WR-01 (new review): concurrency holes in the denylist write paths"
    expected: "Either accept both as known limitations until Phase 21 exposes admin ban/lift endpoints, or open a small gap plan (or fold it into Phase 21) so that (a) AuthService.confirmEmailChange calls userRepository.lockById and reads open sanctions from the database instead of the TTL-cached gate before denying the new mailbox, and (b) SanctionService.lift calls userRepository.lockById before reading open rows. Add one race test for confirm-vs-ban, confirm-vs-lift and lift-vs-ban."
    why_human: "No must-have truth fails and the windows need either two concurrent operator/user actions or a cross-instance stale cache entry, but both writers sit on the SANC-06 and one-open-BAN guarantees that plans 20-11 and 20-12 set out to make airtight. Whether the residual risk is acceptable before the admin endpoints land is a product/risk call."
---

# Phase 20: Sanction Enforcement Verification Report

**Phase Goal:** A suspended or banned user is locked out everywhere on the user side (login, existing sessions, live chat, and every path by which another user could see or reach them) before any admin endpoint can create a sanction.
**Verified:** 2026-12-12T02:10:00Z
**Status:** human_needed
**Re-verification:** Yes, after gap closure plans 20-10 to 20-13

The five ROADMAP success criteria still hold in the code, and the three prior review warnings (WR-01 to WR-03) are genuinely closed in source and by tests. WR-04 (register ban-status oracle) was accepted by the user, so D-06 stays. A fresh advisory review found one critical and one warning concurrency defect (CR-01, WR-01) on the denylist write paths. They do not falsify any must-have, so they are not blockers, but they weaken the exact guarantees the gap-closure plans were meant to make airtight. They are routed to a human decision rather than silently absorbed.

## Goal Achievement

### Observable Truths (ROADMAP success criteria, SANC-02 to SANC-06)

Prior-verified truths 1 to 4 got a regression check (files unchanged since the last verification apart from AuthService, which was re-read in full around login, refresh, register and confirm). Truth 5 got full re-verification.

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | SANC-02: sanctioned user cannot log in or refresh; 403 ACCOUNT_SUSPENDED/BANNED with reason and end date; refresh tokens revoked at sanction time; refusal never looks like token theft | VERIFIED | `AuthService.login` checks `accountAccessGate.restrictionOf` after the password match and before EMAIL_NOT_VERIFIED. `AuthService.refreshToken` checks before the `revoked` reuse branch. `SanctionService.suspend` and `ban` call `refreshTokenRepository.revokeAllForUser` in the same transaction. Covered by `SanctionAuthEnforcementIntegrationTest` (green). |
| 2 | SANC-03: issued access token and open STOMP session stop working promptly; SEND/SUBSCRIBE rejected | VERIFIED | `JwtAuthenticationFilter` and `WebSocketAuthInterceptor` consult the gate; `SanctionEnforcementListener` evicts AFTER_COMMIT and force-closes sessions. `SanctionAccessTokenIntegrationTest`, `StompForcedCloseIntegrationTest`, `StompSanctionEnforcementIntegrationTest` green. |
| 3 | SANC-04: sanctioned user absent from discovery, profile detail, swipes, chat, match lists and reconnect redelivery; pretend-not-exist 404 through one InteractionPolicy; no pushes | VERIFIED | `InteractionPolicy`/`AccountAccessGate` used by `DiscoveryService`, `ChatService`, `MatchService`, `PushNotificationService`; feed SQL excludes sanctioned users. `SanctionVisibilityMatrixIntegrationTest`, `SanctionRouteSweepIntegrationTest`, `FeedSanctionPredicateIntegrationTest`, `PushSanctionSuppressionIntegrationTest` green. |
| 4 | SANC-05: ban ends active matches; suspension keeps them dormant and they return | VERIFIED | `SanctionService.ban` ends every match via `matchService.endMatch(..., "BAN")`; `suspend` touches no match row. `SanctionMatchSemanticsIntegrationTest` green. |
| 5 | SANC-06: a banned email address cannot register a new account (now including the email-change route and per-sanction ownership) | VERIFIED (with CR-01 caveat) | `AuthService.register` (line 60) rejects a denied normalized email with 403 ACCOUNT_BANNED after the age gate and invite check and before the duplicate check, writing nothing. `EmailChangeService.requestChange` (line 70) rejects a denied target after the password check, before `existsByEmail`, the rate bucket and prior-request invalidation. `AuthService.confirmEmailChange` (line 227) rejects before the token claim, leaving the token unconsumed. `BannedEmailService.deny` is `ON CONFLICT (email_hash, source_sanction_id) DO NOTHING`; `releaseForSanction` deletes only that sanction's rows. V28 makes the key `(email_hash, source_sanction_id)` with no FK (denylist survives account deletion). Tests `SanctionEmailChangeDenylistIntegrationTest`, `SanctionDenylistOwnershipIntegrationTest`, `BannedEmailServiceTest`, `UserSanctionMigrationTest`, `BannedEmailV28UpgradeTest` green. The sequential behaviour is correct; the two concurrent interleavings in CR-01 are not covered. |

**Score:** 5/5 truths verified (0 behavior-unverified).

### Gap-closure plan truths (20-10 to 20-13), checked against code

| Plan truth | Status | Evidence |
|------------|--------|----------|
| 20-10: request and confirm refuse a denied mailbox with the same 403 body as register; denied request consumes no throttle token, invalidates no earlier request, sends no mail | VERIFIED | Guard order in `EmailChangeService.requestChange` and `AuthService.confirmEmailChange` confirmed in source. Dedicated tests listed above (throttle, prior-request, repeated-request, unused-token cases) are in the green results. |
| 20-11: open-BAN partial unique index; denylist rows owned per sanction; V27 to V28 upgrade works on a Flyway database | VERIFIED | `V28__harden_sanction_integrity.sql` creates `uq_user_sanctions_open_ban` and the composite key plus `idx_banned_emails_source_sanction`. `BannedEmail`/`BannedEmailRepository` match. V28 is the highest migration. `BannedEmailV28UpgradeTest` green. |
| 20-12: `ban()` serialized per user so concurrent bans yield one open BAN, same id to every caller | VERIFIED | `SanctionService.ban` calls `userRepository.lockById` (`SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE`) before the open-BAN lookup. `SanctionConcurrentBanIntegrationTest` (2, 3 callers, independent users, unknown user, ban-lift-ban) and `SanctionServiceBanLockTest` green. |
| 20-13: docs and OpenAPI document the email-change 403 ACCOUNT_BANNED, per-ban denylist ownership and one open ban; drift guarded by test | VERIFIED | `docs/openapi.yaml` lines ~503-600 document request and confirm 403 ACCOUNT_BANNED with `accountBanned` examples. `SanctionDocsConsistencyTest` green. |

### Plan-level carry-over checks

| Check | Status | Evidence |
|-------|--------|----------|
| No admin route, schema or doc changed in this phase | VERIFIED | `git diff --name-only 97b209d~1 HEAD -- src/main` filtered for `admin` is empty. |
| Highest migration is V28 and Flyway replays it | VERIFIED | `V28__harden_sanction_integrity.sql` last in `src/main/resources/db/migration`; migration tests green. |
| Device tokens untouched by sanctions (D-10) | VERIFIED | `SanctionService` has no device-token dependency; `PushSanctionSuppressionIntegrationTest` green. |

### Key Link Verification

| From | To | Via | Status |
|------|----|-----|--------|
| `SanctionService.ban` | `BannedEmailService.deny` | called with the new sanction id as owner | WIRED |
| `SanctionService.lift` | `BannedEmailService.releaseForSanction` | per lifted BAN row | WIRED |
| `SanctionService.ban` | `UserRepository.lockById` | users-row lock before open-BAN read | WIRED |
| `AuthService.register`, `EmailChangeService.requestChange`, `AuthService.confirmEmailChange` | `BannedEmailService.isDenied` | guard before write | WIRED |
| `AuthService.confirmEmailChange` | `BannedEmailService.deny` | via `AccountAccessGate.restrictionOf` (cached, no lock) | WIRED, but see CR-01 |
| `AuthService.login`/`refreshToken`, filter, interceptor, services | `AccountAccessGate` | `restrictionOf` / `isRestricted` | WIRED |
| `SanctionService` | `SanctionEnforcementListener` | `SanctionChangedEvent` AFTER_COMMIT | WIRED |

### Data-Flow Trace (Level 4)

| Artifact | Data | Source | Real data | Status |
|----------|------|--------|-----------|--------|
| `AccountAccessGate` | restriction per user | `UserSanctionRepository.findOpenByUserIds` (DB) | Yes | FLOWING |
| `BannedEmailService.isDenied` | denylist membership | `existsByEmailHash` on `banned_emails` | Yes | FLOWING |
| Feed filter | sanctioned exclusion | SQL `NOT EXISTS` on `user_sanctions` | Yes | FLOWING |

### Behavioral Spot-Checks

| Behavior | Evidence | Status |
|----------|----------|--------|
| Full suite after the last source change | `build/test-results/test/*.xml` totals: 1005 tests, 1 skipped, 0 failures, 0 errors; results written 2026-12-12 01:31 UTC, after the last `src` commit (00:51 UTC); no uncommitted change under `src/`. The suite was read from existing results, not re-run. | PASS |
| 23 sanction test classes present and green | Including `SanctionConcurrentBanIntegrationTest`, `SanctionDenylistOwnershipIntegrationTest`, `SanctionEmailChangeDenylistIntegrationTest`, `BannedEmailV28UpgradeTest`, `SanctionServiceBanLockTest`. | PASS |
| Race coverage for CR-01 / WR-01 | Test method inventory: no test races `confirmEmailChange` against `ban` or `lift`, and none races `lift` against `ban` of the same user. The only lift race test covers a different owner's ban. | GAP (not covered) |

### Probe Execution

SKIPPED: no probes declared by the phase.

### Requirements Coverage

| Requirement | Source plans | Status | Evidence |
|-------------|--------------|--------|----------|
| SANC-02 | 20-02, 20-03, 20-08, 20-09 | SATISFIED | Truth 1 |
| SANC-03 | 20-02, 20-03, 20-04, 20-08, 20-09 | SATISFIED | Truth 2 |
| SANC-04 | 20-05, 20-06, 20-07, 20-08, 20-09 | SATISFIED | Truth 3 |
| SANC-05 | 20-01, 20-02, 20-06, 20-08, 20-11, 20-12 | SATISFIED | Truth 4 |
| SANC-06 | 20-01, 20-02, 20-03, 20-08, 20-09, 20-10, 20-11, 20-12, 20-13 | SATISFIED (CR-01 caveat) | Truth 5 |

All five IDs appear in plan frontmatter and are marked Complete in REQUIREMENTS.md. No orphaned requirements: REQUIREMENTS.md maps only SANC-01 and SANC-07 to Phase 21, not Phase 20.

### Findings from the fresh review (20-REVIEW.md), re-checked in source and weighed

| ID | Real? | Breaks a must-have? | Judgment |
|----|-------|---------------------|----------|
| CR-01 (`confirmEmailChange` writes a ban-owned denylist row with no users-row lock, deciding from the TTL-cached gate) | Yes. Confirmed at `AuthService.kt:247-251`: no `lockById`, decision from `accountAccessGate.restrictionOf` (Caffeine, 60 s TTL). Both interleavings are plausible: (1) lift commits between the gate read and the deny insert, or a stale entry on a second instance, leaves an orphan row `(hash(newEmail), liftedBanId)` that no later `lift` can ever delete; (2) a concurrent `ban()` reads the OLD email under its lock while confirm swaps to the new one without denying it (Pitfall 10 reopened). | No. SANC-06 and "a banned email cannot re-register" hold for sequential execution and all tested paths, and the effects are narrow (one orphaned mailbox hash, or one banned account holding an undenied new address that it already owns). | WARNING, not a blocker. It is more than cosmetic because it sits on the guarantee plans 20-11 and 20-12 were written to make airtight, and the `ban()` Javadoc says every writer must go through the lock. It cannot occur in production today because no endpoint can call `ban()` or `lift()` until Phase 21 (the cross-instance stale-cache variant needs a sanction to exist first). Cheap fix, recommended before or inside Phase 21. |
| WR-01 (`lift` takes no users-row lock, so a racing `ban()` can be lost) | Yes. Confirmed at `SanctionService.kt:126-139`: no `lockById`. A concurrent `ban()` can return the not-yet-lifted BAN as its idempotent result while `lift` commits, leaving the user with no sanction. Two concurrent `lift` calls can both publish and both report the full count. | No. Requires two operators acting on one user in the same instant; no must-have is tested against it. | WARNING. It undermines the lockout guarantee only under that race, which is unreachable until Phase 21 adds the endpoints. Fix is two lines mirroring `ban()`. Same decision as CR-01. |
| IN-01 (`ban()` loads user twice) | Yes | No | Info, cosmetic. |
| IN-02 (V28 hard-codes `banned_emails_pkey`, aborts on duplicate legacy open BANs) | Yes, deliberate and documented in the V28 header and pinned by a test. | No | Info. Run the duplicate-open-BAN query on any hand-seeded environment before release. |
| IN-03 (V28 upgrade test leaks scratch databases) | Yes | No | Info, test hygiene. |
| WR-04 (register ban-status oracle) | n/a | No | Accepted by the user; D-06 stays. Documented in OpenAPI and API.md. Recorded here as a closed decision, not an open item. |

### Anti-Patterns Found

None blocking. No TBD, FIXME or XXX markers in `src/main/kotlin/com/catspell/api/moderation`, `src/main/kotlin/com/catspell/api/auth/service` or V28. No stubs or hollow wiring found in the files reviewed.

### Human Verification Required

#### 1. CR-01 and WR-01: close or accept the denylist/lift concurrency holes

**Test:** Decide whether to (a) accept both until Phase 21 and carry them as known limitations, or (b) add a small gap plan now, or fold the two fixes into Phase 21's first plan (before admin endpoints go live).
**Expected (if fixing):**
- `AuthService.confirmEmailChange`: take `userRepository.lockById(user.id!!)` before the swap, and read open sanctions from `UserSanctionRepository.findOpenByUserIds` (not `AccountAccessGate`) to decide whether to deny the new mailbox under the owning ban.
- `SanctionService.lift`: take `userRepository.lockById(userId)` before `findOpenByUserIds` and return 0 if the user does not exist.
- Add race tests next to `SanctionDenylistOwnershipIntegrationTest`: confirm vs ban, confirm vs lift, lift vs ban.
**Why human:** Risk-acceptance call; no verifiable pass/fail boundary in the stated requirements.

### Gaps Summary

No gaps block the phase goal. The user-side lockout is enforced at every layer, the three earlier review warnings are closed in source and tests, no admin endpoint was added, and the full suite (1005 tests) is green. Status is `human_needed` solely for the CR-01/WR-01 decision. Bookkeeping note for the orchestrator: ROADMAP.md still shows Phase 20 as unchecked with "4 gap-closure plans pending", and 20-UAT.md items 1 and 2 are still `[pending]` even though plans 20-10 to 20-13 closed them (item 3 was accepted by the user); update both when this phase is completed.

---

_Verified: 2026-12-12T02:10:00Z_
_Verifier: Claude (gsd-verifier)_
