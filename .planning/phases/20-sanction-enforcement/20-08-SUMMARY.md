---
phase: 20-sanction-enforcement
plan: 08
subsystem: moderation-sanctions
tags: [kotlin, spring, sanctions, integration-tests, route-sweep, privacy, denylist]
status: complete

requires:
  - phase: 20-sanction-enforcement
    provides: "20-03 access-token gate, 20-04 STOMP, 20-05 feed/profile/swipe, 20-06 chat/match, 20-07 push, SanctionTestSupport and SanctionActions"
provides:
  - SanctionVisibilityMatrixIntegrationTest: surface-by-surface hidden and restored matrix (suspension+expiry, suspension+lift, ban+lift) with the FORBIDDEN_TOKENS hint scan
  - SanctionRouteSweepIntegrationTest: discovery-driven sweep, 38 non-admin non-public routes, 403 ACCOUNT_* for a pre-sanction token
  - SanctionMatchSemanticsIntegrationTest: SANC-05 lifecycle and SANC-06 denylist end to end (8 cases)
affects: [20-09]

tech-stack:
  added: []
  patterns:
    - "One matrix body parameterized over (sanction type, ending) and invoked by three tests, each with its own clean database"
    - "Route sweep reuses AdminRouteDiscovery/DiscoveredRoute by import; the PUBLIC set is an explicit constant with a drift guard"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionVisibilityMatrixIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionRouteSweepIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionMatchSemanticsIntegrationTest.kt
  modified: []

key-decisions:
  - "Hidden history is compared to the 404 a blocked or ended conversation gives, not to a random conversation id: a non-participant id answers 400 'Not a participant' in existing code, which is a different case from a participant of a sanctioned pair"
  - "Denylist survival is proven with TRUNCATE users CASCADE because user_sanctions.user_id deliberately has no cascade; the lift-then-register case lifts BEFORE the truncate, since truncating also removes the sanction rows"

patterns-established:
  - "Hint scan: every viewer-facing body (and service-level refusal message) is recorded and lower-cased against FORBIDDEN_TOKENS; a non-vacuity assert proves the scanner trips on the sanctioned user's own 403 body"

requirements-completed: [SANC-02, SANC-03, SANC-04, SANC-05, SANC-06]

duration: 40 min
completed: 2026-12-11
commits: 2
plan_head_before: a6c1080e15a036032cc665123e61b84394c6b822
plan_head_after: 82185087c3e90b32ac8296a68dc97153a54f50e0
actuals:
  tokens: 12000
  tasks: 2
  commits: 2
---

# Phase 20 Plan 08: Sanction Acceptance Tests Summary

**Acceptance proof for the whole phase: a 3-scenario visibility matrix over every viewer surface, a discovery-driven sweep showing no non-public user route admits a sanctioned token, and the SANC-05 lifecycle and SANC-06 denylist semantics end to end. No production code changed.**

## Performance

- **Duration:** about 40 min
- **Tasks:** 2 (1 tracer, 1 auto)
- **Files:** 3 created, 0 modified

## Accomplishments

- Visibility matrix (suspension+expiry, suspension+lift, ban+lift): feed, owner and user profile, swipe by cat and by user, matches list, conversation list, history, send, unmatch and reconnect preview answer exactly as for an absent target (status, title, detail, key set; `instance` excluded), write no rows and publish no broker frame. Controls X and Y stay visible while the sanction is active, so a predicate that hid everyone would fail. The sanctioned user's own token, login and refresh answer 403 with the matching `ACCOUNT_*` code.
- Hint scan: every viewer-facing body (about 20+ per scenario) is checked against `FORBIDDEN_TOKENS` (suspen, banned, sanction, restrict, account_); a non-vacuity assert shows the scanner trips on the sanctioned user's own body.
- Restoration: a suspension returns the same matchId and matchedAt, same conversation id, intact history, working send, swipes, reconnect preview and unmatch. A ban lift restores login, feed candidacy (including S1) and profiles but the match stays ended with reason BAN, the conversation stays hidden and sending still throws (D-04).
- Route sweep: 38 routes discovered from the live `RequestMappingHandlerMapping` (all non-admin routes minus the 10 explicit public ones); every one answers 403 `ACCOUNT_SUSPENDED` / `ACCOUNT_BANNED` for a pre-sanction token; a healthy control token and the post-lift or post-expiry tokens never see an `ACCOUNT_*` code; `SANCTION_EXEMPT_PATH_PREFIXES` is asserted empty; a drift guard fails if a PUBLIC entry stops existing.
- Lifecycle: ban over an open suspension makes BAN effective and one lift clears both rows; expiry changes no row but the helper's own `ends_at` and needs no job; re-ban after lift appends a second BAN row and re-denies the email; a suspension changes no match, swipe, conversation, message or device-token count; a ban soft-ends only the banned user's matches and clears only that pair's swipes while sanction, message and device-token rows survive; repeated ban leaves one open BAN row and one `banned_emails` row.
- SANC-06 end to end: original, upper-case and `+tag` spellings answer identical 403 `ACCOUNT_BANNED` before and after the users graph is truncated; after a lift the address gets 409 while the old row exists and 201 once it is gone.

## Task Commits

1. **Task 1 (tracer): Visibility matrix** - `a4f8468` (test)
2. **Task 2: Route sweep and lifecycle semantics** - `8218508` (test)

## Verification

- Task 1: `./gradlew test --tests "*SanctionVisibilityMatrixIntegrationTest"` green (3 tests). Tracer gate: the same verify was re-run after the one fix below and passed before expansion.
- Task 2 and plan-level: `*SanctionRouteSweepIntegrationTest` (6), `*SanctionMatchSemanticsIntegrationTest` (8), `*SanctionVisibilityMatrixIntegrationTest` (3) green together.
- Wave sampling `./gradlew test --tests "com.catspell.api.moderation.*"`: BUILD SUCCESSFUL.
- Acceptance greps: `FORBIDDEN_TOKENS` 4 occurrences; `AdminRouteDiscovery.discover` 1; `class DiscoveredRoute` 0 in the sweep file (imported).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Test assumption] History comparison baseline**
- **Found during:** Task 1 first run
- **Issue:** the plan's matrix compared history of the sanctioned conversation to a random conversation id; existing `ChatService.getMessages` answers 400 "Not a participant of this conversation" for an id the viewer is not part of, so the absent comparison could never hold.
- **Fix:** history is asserted as 404 with detail "Conversation not found" (the same answer a blocked or ended conversation gives and what the plan text itself specifies in item 5); no production change.
- **Files modified:** SanctionVisibilityMatrixIntegrationTest.kt
- **Commit:** a4f8468

**Total deviations:** 1 (test-only). **Impact:** none on production; the 400 for a non-participant is pre-existing and reveals nothing about a sanction.

## Issues Encountered

None.

## Known Stubs

None.

## Threat Flags

None. No new endpoint, auth path or schema; T-20-42 to T-20-46 are covered by the sweep, matrix, ban-lift and append-only assertions above.

## Next Phase Readiness

Ready for 20-09.

## Self-Check: PASSED

- FOUND: SanctionVisibilityMatrixIntegrationTest.kt, SanctionRouteSweepIntegrationTest.kt, SanctionMatchSemanticsIntegrationTest.kt
- FOUND commits: a4f8468, 8218508
