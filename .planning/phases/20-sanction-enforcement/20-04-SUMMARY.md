---
phase: 20-sanction-enforcement
plan: 04
subsystem: realtime
tags: [kotlin, spring, websocket, stomp, sanctions, interceptor, testing]

requires:
  - phase: 20-sanction-enforcement
    provides: "20-02 AccountAccessGate, SanctionService, SanctionChangedEvent, SanctionEnforcementListener, SanctionActions"
provides:
  - StompSessionRegistry (WebSocketHandlerDecoratorFactory mapping session id to live WebSocketSession)
  - StompSessionTerminator (best-effort close with POLICY_VIOLATION / ACCOUNT_RESTRICTED)
  - PresenceRegistry.sessionIdsOf
  - WebSocketConfig.configureWebSocketTransport decorator registration
  - WebSocketAuthInterceptor gate on CONNECT, SEND and SUBSCRIBE (drops by returning null)
  - SanctionEnforcementListener forced close after gate eviction
affects: [20-05, 20-06, 20-07, 20-08, 21-admin-actions]

tech-stack:
  added: []
  patterns:
    - "Drop a restricted STOMP frame by returning null from preSend, never by throwing (OrderedMessageChannelDecorator swallows exceptions)"
    - "Floor tests seed sanctions by JDBC plus gate.invalidate so no event fires and no close happens"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/chat/session/StompSessionRegistry.kt
    - src/main/kotlin/com/catspell/api/chat/session/StompSessionTerminator.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/StompTestSupport.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/StompForcedCloseIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/StompSanctionEnforcementIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/push/presence/PresenceRegistry.kt
    - src/main/kotlin/com/catspell/api/chat/config/WebSocketConfig.kt
    - src/main/kotlin/com/catspell/api/moderation/event/SanctionEnforcementListener.kt
    - src/main/kotlin/com/catspell/api/common/security/WebSocketAuthInterceptor.kt
    - src/test/kotlin/com/catspell/api/push/PresenceRegistryTest.kt

key-decisions:
  - "Assumption A8 confirmed: WebSocketSession.close from the committing thread ends the STOMP session on the embedded server; the failing-first run proved the sessions stayed open before the implementation"
  - "The interceptor closes the session through the terminator and returns null for a restricted frame; existing authentication failures still throw, unchanged"
  - "Restriction check sits before the participant lookup in SUBSCRIBE so no chat data is read for a restricted user"
  - "sessionIdsOf returns a fresh HashSet copy taken under the set monitor"

patterns-established:
  - "StompTestSupport: per-test STOMP client helper (connect, tryConnect, awaitClosed, staysConnected, send) that stops its clients on close"

requirements-completed: [SANC-03]

coverage:
  - id: D1
    description: "A committed suspension or ban closes every live STOMP session of the user within seconds and leaves another user connected; a lifted user reconnects cleanly"
    requirement: "SANC-03"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/StompForcedCloseIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D2
    description: "With the close bypassed, a restricted user's SEND is dropped and persists nothing (control send persists), SUBSCRIBE is never registered in presence, and CONNECT never yields a session, for suspension and ban"
    requirement: "SANC-03"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/StompSanctionEnforcementIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "Existing chat and push realtime behavior is unchanged for unrestricted users"
    requirement: "SANC-03"
    verification:
      - kind: integration
        ref: "ChatIntegrationTest (10) and PushTriggerIntegrationTest (4)"
        status: pass
    human_judgment: false

duration: 14 min
completed: 2026-12-11
status: complete
actuals:
  tokens: 21000
  tasks: 2
  commits: 2
commits: 2
plan_head_before: 6e2c04c8945497c30f7fe2e7ec992ae17fc6c0d3
plan_head_after: 355d94e34cfed2630b48776db9d962ccf397e9b9
---

# Phase 20 Plan 04: STOMP Session Enforcement Summary

**A committed suspension or ban closes the user's live STOMP sessions (POLICY_VIOLATION / ACCOUNT_RESTRICTED), and CONNECT, SEND and SUBSCRIBE from a restricted user are dropped by the interceptor even when the close misses**

## Accomplishments

- `StompSessionRegistry` decorates the WebSocket handler to keep session id to `WebSocketSession`; `StompSessionTerminator.closeAllFor(userId)` resolves ids through `PresenceRegistry.sessionIdsOf` and closes each inside a try/catch that logs and swallows.
- `SanctionEnforcementListener` evicts the gate first, then closes sessions only when `closeSessions` is true (lift passes false), still synchronous AFTER_COMMIT with `fallbackExecution = true`.
- `WebSocketAuthInterceptor.preSend` now returns `Message<*>?`; a restricted CONNECT (after authentication), SEND or SUBSCRIBE closes the session and returns null. The SUBSCRIBE check precedes the participant lookup.

## Task Commits

1. Task 1 (tracer): forced close, registry, terminator, listener, PresenceRegistry.sessionIdsOf - `d832a44`
2. Task 2: interceptor floor for CONNECT, SEND, SUBSCRIBE - `355d94e`

## Failing-first evidence (assumption A8)

`./gradlew test --tests "*StompForcedCloseIntegrationTest"` before any production change: 4 tests, 4 failed. The three close cases failed with "session must be closed ==> expected true but was false" (the session stayed connected), and the lift case failed on the same close assertion. After the implementation all 4 pass, which confirms a raw `WebSocketSession.close` from the committing thread terminates the STOMP session.

## Verification

- Task 1: `*StompForcedCloseIntegrationTest` (4), `*PresenceRegistryTest` (10 incl. 4 new `sessionIdsOf` cases), `*SanctionServiceIntegrationTest` (14): BUILD SUCCESSFUL. Tracer feedback gate: automated-only verify passed, expansion proceeded.
- Task 2: `*StompSanctionEnforcementIntegrationTest` (7), `*StompForcedCloseIntegrationTest` (4), `*ChatIntegrationTest` (10), `*PushTriggerIntegrationTest` (4): BUILD SUCCESSFUL, 0 failures, 0 skipped.
- Acceptance greps: `addDecoratorFactory` count 1, `ACCOUNT_RESTRICTED` in the terminator, `invalidate` (line 23) before `closeAllFor` (line 26) in the listener, `Message<*>?` present, `isRestricted` (line 60) before `existsByConversationIdAndUserId` (line 99).
- The wide wave-sampling command (`com.catspell.api.moderation.*`, `chat.*`, `push.*`) was not run in this plan; the targeted suites above cover every touched class and the Spring context boots in each.

## Deviations from Plan

None - plan executed exactly as written.

### Process notes

- Task 2's control send in test (a) uses a second matched pair (C and D) rather than B in the same match, so the non-vacuous control does not depend on a future Plan 06 rule about messaging a sanctioned peer.
- `StompTestSupport.awaitClosed` uses Awaitility, which is already on the test classpath transitively through `spring-boot-starter-test`.
- Test sanctions are seeded with `SanctionActions.adminId` (a random id), matching how the existing sanction tests run against the test schema.

## Known Stubs

None.

## Threat Flags

None. T-20-21 to T-20-25 mitigations are implemented and asserted (forced close, per-frame gate, CONNECT gate, drop by returning null, close wrapped in try/catch, fixed close reason); T-20-26 (other instances) is accepted per A11.

## Issues Encountered

One unit test of mine failed on first run: `sessionIdsOf` built the copy with `toSet()`, which returns an immutable singleton for one element and made a mutation of the result throw. Fixed by copying into a `HashSet` (commit `d832a44` contains the fix).

## Next Phase Readiness

Ready for 20-05 onward: every realtime and REST entry point is now gated. Later plans only need the feed, match and chat visibility rules (`InteractionPolicy`).

## Self-Check: PASSED

- Created files exist on disk: StompSessionRegistry.kt, StompSessionTerminator.kt, StompTestSupport.kt, StompForcedCloseIntegrationTest.kt, StompSanctionEnforcementIntegrationTest.kt.
- Commits `d832a44` and `355d94e` are ancestors of HEAD.
