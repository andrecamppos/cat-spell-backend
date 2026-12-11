---
phase: 20-sanction-enforcement
verified: 2026-12-11T23:45:00Z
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
  - "src/main/kotlin/com/catspell/api/auth/service/AuthService.kt"
  - "src/main/kotlin/com/catspell/api/chat/service/ChatService.kt"
  - "src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt"
  - "src/main/kotlin/com/catspell/api/common/security/WebSocketAuthInterceptor.kt"
  - "src/main/kotlin/com/catspell/api/discovery/service/DiscoveryService.kt"
  - "src/main/kotlin/com/catspell/api/match/service/MatchService.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/AccountAccessGate.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/InteractionPolicy.kt"
  - "src/main/kotlin/com/catspell/api/moderation/service/SanctionService.kt"
  - "src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt"
covered_digest: "v3:sha256:d17c9c58f2bc06554d0211d2d7e35cee38d14f8075a3ac35fb5ddc967c8f528b"
behavior_unverified: 0
human_verification:
  - test: "Decide on WR-01: email-change into a denylisted mailbox"
    expected: "Either accept as a known limitation (a banned person can already register with any other mailbox) or open a small gap plan so EmailChangeService.requestChange and AuthService.confirmEmailChange reject a denied target with the same 403 ACCOUNT_BANNED used at register"
    why_human: "SANC-06 as written covers register only. The code does not block the email-change path, so a fresh account can take over a banned mailbox. This is a product/risk call, not a verifiable pass/fail."
  - test: "Decide on WR-02 and WR-03: denylist and open-BAN data integrity edges"
    expected: "Either accept or schedule hardening: a partial unique index on open BAN rows (concurrent double ban writes two rows) and per-sanction ownership of banned_emails rows (lifting one ban can release a mailbox that a second normalized-equal account's ban still owns)"
    why_human: "Both are race or alias edge cases outside the tested must-haves. No must-have truth is broken, but the audit trail and SANC-06 guarantee are weaker in these cases."
  - test: "Decide on WR-04: unauthenticated ban-status oracle on register"
    expected: "Accept as a documented tradeoff or switch register to an indistinguishable response for denied mailboxes"
    why_human: "Disclosure tradeoff that the plan chose deliberately (403 ACCOUNT_BANNED on register); needs a product decision."
---

# Phase 20: Sanction Enforcement Verification Report

**Phase Goal:** A suspended or banned user is locked out everywhere on the user side (login, existing sessions, live chat, and every path by which another user could see or reach them) before any admin endpoint can create a sanction.
**Verified:** 2026-12-11T23:45:00Z
**Status:** human_needed
**Re-verification:** No, initial verification

All five success criteria are met in the code. The status is `human_needed` only because four code-review warnings (WR-01 to WR-04) are product/risk decisions that sit just outside the stated requirement text. None of them breaks a must-have.

## Goal Achievement

### Observable Truths (ROADMAP-level contract: SANC-02 to SANC-06)

| # | Truth | Status | Evidence |
|---|-------|--------|----------|
| 1 | SANC-02: sanctioned user cannot log in or refresh; gets 403 ACCOUNT_SUSPENDED/BANNED with reason code and end date; refresh tokens revoked at sanction time | VERIFIED | `AuthService.login` (line 95) checks `accountAccessGate.restrictionOf` after the password match and before EMAIL_NOT_VERIFIED and token minting. `AuthService.refreshToken` (line 121) checks before the `revoked` branch, so no 401 reuse. `SanctionService.suspend` and `ban` both call `refreshTokenRepository.revokeAllForUser` in the same transaction. Shared body built in `AccountRestrictionProblem`. Covered by `SanctionAuthEnforcementIntegrationTest`, which passed. |
| 2 | SANC-03: existing access token and live STOMP session stop working promptly | VERIFIED | `JwtAuthenticationFilter` looks up the restriction after token validation and outside the 401 try block. It answers 403 and leaves the SecurityContext untouched. The exemption list is empty. `SanctionEnforcementListener` evicts the gate AFTER_COMMIT, synchronously, then calls `StompSessionTerminator.closeAllFor`. `WebSocketAuthInterceptor.preSend` drops CONNECT/SEND/SUBSCRIBE frames for restricted users by returning null. Covered by `SanctionAccessTokenIntegrationTest`, `StompForcedCloseIntegrationTest` (4 tests) and `StompSanctionEnforcementIntegrationTest`, all green. |
| 3 | SANC-04: sanctioned user disappears from discovery, profile detail, swipes, chat, match lists and reconnect redelivery with pretend-not-exist 404s through one InteractionPolicy; match and message pushes skipped | VERIFIED | `InteractionPolicy.isHidden` is used at all four `DiscoveryService` call sites, `ChatService` send and history, `MatchService.unmatch`, and set-based `restrictedAmong` in conversation and match lists. The feed SQL excludes sanctioned users in both UNION branches (`SwipeRepository` lines 62 and 97) with strict `ends_at > :now`. `ChatService.deliverUnreadMessages` returns 0 for a restricted recipient and skips restricted senders. `PushNotificationService` checks `AccountAccessGate` before any presence or device lookup. `GET /api/cats/{catId}` is owner-scoped, so it leaks nothing. Covered by `SanctionVisibilityMatrixIntegrationTest`, `SanctionDiscoveryEnforcementIntegrationTest`, `SanctionChatMatchEnforcementIntegrationTest`, `FeedSanctionPredicateIntegrationTest`, `PushSanctionSuppressionIntegrationTest`, all green. |
| 4 | SANC-05: ban ends active matches; suspension keeps matches dormant and restores them when it ends | VERIFIED | `SanctionService.ban` ends every match through `matchService.endMatch(..., "BAN")`. `suspend` touches no match, swipe, conversation or message row. Dormancy is gate-only, so expiry restores the same match ids. Covered by `SanctionMatchSemanticsIntegrationTest` (8 tests) and the visibility matrix, green. |
| 5 | SANC-06: a banned email cannot re-register | VERIFIED (with WR-01 caveat) | `AuthService.register` (line 60) rejects a denied normalized email with 403 ACCOUNT_BANNED before the duplicate check and writes nothing. `BannedEmailService.deny` is idempotent (ON CONFLICT DO NOTHING). Rows survive user deletion (no FK) and are released on lift. Plan 03's own email-change truth (a banned account swapping its address also denylists the new one) is implemented at `AuthService.kt:243-245`. Covered by `BannedEmailServiceTest` and the SANC-06 end-to-end test, green. The reverse direction (a fresh account changing its email to a denied mailbox) is not blocked; see WR-01. |

**Score:** 5/5 truths verified (0 behavior-unverified).

### Plan-level must-haves (spot-checked against code)

| Plan truth | Status | Evidence |
|------------|--------|----------|
| V27 is the highest migration; `user_sanctions` and `banned_emails` created | VERIFIED | `V27__create_user_sanctions.sql` is the last file in the migration directory. `UserSanctionMigrationTest` passed. |
| Gate is cached, evicted AFTER_COMMIT, strict `ends_at > now`, strongest-wins | VERIFIED | `AccountAccessGate` (Caffeine, TTL and max-size via `@Value` defaults) and `SanctionEnforcementListener`. Unit test `AccountAccessGateTest` passed. |
| WebSocket frames are dropped by returning null, not by throwing | VERIFIED | `WebSocketAuthInterceptor.preSend` returns `Message<*>?` and returns null on restriction. |
| No admin route, schema or doc changed in this phase | VERIFIED | `git diff --name-only 97b209d~1 HEAD -- src/main` filtered for `admin` returns nothing. |
| Device tokens untouched by sanctions (D-10) | VERIFIED | `SanctionService` has no device-token dependency. `PushSanctionSuppressionIntegrationTest` asserts retention. |
| Docs and OpenAPI document the contract; drift guarded by test | VERIFIED | `SanctionDocsConsistencyTest` passed. |

### Required Artifacts

| Artifact | Status | Details |
|----------|--------|---------|
| `AccountAccessGate.kt`, `InteractionPolicy.kt`, `SanctionService.kt`, `ActiveRestriction.kt` | VERIFIED | Substantive and wired (injected in filter, auth, discovery, chat, match, push, interceptor). |
| `StompSessionRegistry.kt`, `StompSessionTerminator.kt` | VERIFIED | Registered through the transport decorator; used by the listener and interceptor. |
| `AccountRestrictionProblem.kt` | VERIFIED | Used by both `GlobalExceptionHandler` and `JwtAuthenticationFilter`. |
| `BannedEmail*.kt`, `UserSanction*.kt`, `V27` migration | VERIFIED | Present, with migration and schema parity test. |

### Key Link Verification

| From | To | Via | Status |
|------|----|-----|--------|
| `SanctionService` | `SanctionEnforcementListener` | `SanctionChangedEvent`, AFTER_COMMIT, fallbackExecution | WIRED |
| `SanctionEnforcementListener` | `StompSessionTerminator` | `closeAllFor` when `closeSessions` is true | WIRED |
| `JwtAuthenticationFilter` / `AuthService` | `AccountAccessGate` | `restrictionOf` | WIRED |
| Discovery, Chat, Match services | `InteractionPolicy` | `isHidden` and `restrictedAmong` | WIRED |
| `PushNotificationService` | `AccountAccessGate` | `isRestricted` before presence lookup | WIRED |
| `AuthService.register` | `BannedEmailService` | `isDenied` | WIRED |

### Data-Flow Trace (Level 4)

| Artifact | Data | Source | Real data | Status |
|----------|------|--------|-----------|--------|
| `AccountAccessGate` | restriction per user | `UserSanctionRepository.findOpenByUserIds` (DB query) | Yes | FLOWING |
| Feed filter | sanctioned exclusion | SQL `NOT EXISTS` on `user_sanctions` | Yes | FLOWING |

### Behavioral Spot-Checks

| Behavior | Evidence | Status |
|----------|----------|--------|
| Full suite after the last src change | `build/test-results/test/*.xml` totals: 960 tests, 1 skipped, 0 failures, 0 errors. No uncommitted change under `src/`. | PASS |
| Sanction test classes (18) | All present in the results and green, including the STOMP forced close, route sweep, visibility matrix and match semantics classes. | PASS |

Tests were read from the existing results (the caller ran the full suite after the last code change); the suite was not re-run.

### Probe Execution

SKIPPED: no probes declared by the phase.

### Requirements Coverage

| Requirement | Source plans | Status | Evidence |
|-------------|--------------|--------|----------|
| SANC-02 | 20-02, 20-03, 20-08, 20-09 | SATISFIED | Truth 1 |
| SANC-03 | 20-02, 20-03, 20-04, 20-08, 20-09 | SATISFIED | Truth 2 |
| SANC-04 | 20-05, 20-06, 20-07, 20-08, 20-09 | SATISFIED | Truth 3 |
| SANC-05 | 20-01, 20-02, 20-06, 20-08 | SATISFIED | Truth 4 |
| SANC-06 | 20-01, 20-02, 20-03, 20-08, 20-09 | SATISFIED (see WR-01) | Truth 5 |

All five IDs appear in plan frontmatter and are marked Complete in REQUIREMENTS.md. No orphaned requirements: REQUIREMENTS.md maps no other ID to Phase 20.

### Code Review Warnings (20-REVIEW.md) judged against must-haves

| ID | Breaks a must-have? | Judgment |
|----|---------------------|----------|
| WR-01 (email change into a denied mailbox) | No. SANC-06 says "cannot re-register"; register is blocked. Confirmed in code: `EmailChangeService.requestChange` checks only `existsByEmail`, and `confirmEmailChange` never consults `isDenied`. | Real hole in the denylist's intent, but marginal: a banned person can already register under any other mailbox. Human decision. |
| WR-02 (concurrent double ban writes two open BAN rows) | No. Sequential idempotency is implemented and tested. The gate picks BAN deterministically and `lift` lifts every open row. | Data-integrity edge. Recommend a partial unique index. |
| WR-03 (denylist rows not reference counted) | No. Needs two accounts whose emails normalize to the same address (the `+tag` alias). | Edge case that can weaken SANC-06 after a lift. Recommend per-sanction rows. |
| WR-04 (unauthenticated ban oracle on register) | No. The plan chose 403 ACCOUNT_BANNED on register deliberately. | Disclosure tradeoff. Document or change. |
| IN-01 to IN-06 | No | Hardening or hygiene (unsalted hash, suspend() user existence, Instant.now in endMatch, stale refresh token after suspension, STOMP sessions not yet in PresenceRegistry, Thread.sleep in tests). IN-05 is bounded by the per-frame gate floor. |

### Anti-Patterns Found

None. No TBD, FIXME, XXX, TODO or HACK markers in any file changed by this phase (src and docs). No stubs or hollow wiring found.

### Human Verification Required

1. **WR-01 decision.** Accept the email-change gap or open a gap plan. Fix is two guard lines (`requestChange` and `confirmEmailChange`) throwing `AccountRestrictedException(SanctionType.BAN)` when `bannedEmailService.isDenied(newEmail)`.
2. **WR-02 and WR-03 decision.** Accept or schedule: partial unique index `uq_user_sanctions_open_ban` plus idempotent conflict handling, and per-sanction banned_emails ownership.
3. **WR-04 decision.** Accept the register oracle as a documented tradeoff or make the response indistinguishable.

### Gaps Summary

No gaps block the phase goal. The user-side lockout is enforced at every layer (login, refresh, access token, STOMP CONNECT/SEND/SUBSCRIBE plus forced close, discovery, profiles, swipes, matches, chat, reconnect redelivery, push), and no admin endpoint was added. The four review warnings are routed to a human for accept-or-fix decisions and are not counted as failures.

---

_Verified: 2026-12-11T23:45:00Z_
_Verifier: Claude (gsd-verifier)_
