---
phase: 20-sanction-enforcement
plan: 06
subsystem: chat-match
tags: [kotlin, spring, sanctions, chat, matches, redelivery, testing]
status: complete

requires:
  - phase: 20-sanction-enforcement
    provides: "20-02: InteractionPolicy (isHidden, isRestricted, restrictedAmong), SanctionActions, ban ends match with reason BAN"
provides:
  - ChatService guarded by InteractionPolicy in sendMessage and getMessages (existing 404 text kept)
  - Conversation list that omits restricted peers with one set-based call, lastMessageAt order kept
  - Reconnect redelivery that returns 0 for a restricted recipient and suppresses restricted senders (A1)
  - MatchService with interactionPolicy as last constructor parameter; getMatches omits restricted peers; unmatch 404s for a hidden pair
  - SanctionChatMatchEnforcementIntegrationTest (11 cases) plus new unit cases in ChatServiceDeliverUnreadTest and MatchServiceTest
affects: [20-07, 20-08, 20-09]

tech-stack:
  added: []
  patterns:
    - "List endpoints filter restricted peers with a single restrictedAmong call after loading, so the original DB order is untouched and no per-row policy query runs"
    - "Sender-based redelivery suppression marks messages delivered (never pushed) while the recipient-restricted path returns 0 and writes nothing"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionChatMatchEnforcementIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/chat/service/ChatService.kt
    - src/main/kotlin/com/catspell/api/match/service/MatchService.kt
    - src/test/kotlin/com/catspell/api/chat/ChatServiceDeliverUnreadTest.kt
    - src/test/kotlin/com/catspell/api/match/MatchServiceTest.kt

key-decisions:
  - "ChatService swaps BlockService for InteractionPolicy at the same constructor position; the 'Conversation not found' and 'Match not found' texts are unchanged so a restricted peer is indistinguishable from a blocked or absent one"
  - "deliverUnreadMessages keeps hidden-set resolution before the undelivered read; the restricted-recipient guard sits before both and the sender partition runs after"
  - "markRead stays unguarded for the other party's sanction (accepted, discloses nothing)"

patterns-established:
  - "Dormant suspension: no row of match, conversation, message or swipe is touched; visibility is purely a read-time filter"

requirements-completed: [SANC-04, SANC-05]

duration: 16 min
completed: 2026-12-11
commits: 2
plan_head_before: d23da57aeb8a7eacbcd2388761427cf355ab5bf0
plan_head_after: 8d2db3bdd8c0bf5180714f78b936194c42afa582
actuals:
  tokens: 30000
  tasks: 2
  commits: 2
---

# Phase 20 Plan 06: Chat and Match Enforcement Summary

**Restricted peers vanish from chat send, history, conversation and match lists, unmatch and reconnect previews via InteractionPolicy with unchanged 404 shapes; suspension is dormant and reversible, ban stays ended after lift.**

## Performance

- **Duration:** 16 min
- **Tasks:** 2 (1 tracer, 1 auto)
- **Files:** 5 (1 created, 4 modified)

## Accomplishments

- `ChatService` now takes `InteractionPolicy` (position 11) instead of `BlockService`; `sendMessage` (both entry paths) and `getMessages` call `isHidden`, so a message to or from a suspended user writes no row, publishes no frame and no `MessageSentEvent`.
- `getConversations` and `MatchService.getMatches` drop restricted peers with one `restrictedAmong` call and keep their original order; the same match id and `matchedAt` reappear after expiry.
- `MatchService.unmatch` answers 404 "Match not found" for a hidden pair and leaves the row active; works and ends with reason UNMATCH after expiry.
- `deliverUnreadMessages` returns 0 for a restricted recipient (rows stay undelivered) and marks undelivered messages from restricted senders delivered without pushing them (A1); hidden-set-before-undelivered ordering preserved and the KDoc extended.
- Ban path observed end to end: match ends with BAN, conversation and history hidden, lift restores nothing, only a fresh mutual like reactivates the same row; ban over an open suspension ends the match with BAN.

## Task Commits

1. **Task 1 (tracer): Chat send, history, list and reconnect previews skip restricted peers** - `eddf4ff` (feat)
2. **Task 2: Match list and unmatch, dormant matches vanish and return intact** - `8d2db3b` (feat)

## Verification

- Task 1 command (new integration test, ChatServiceDeliverUnreadTest, ChatIntegrationTest, ConversationListIntegrationTest, BlockEnforcementIntegrationTest): green. Tracer gate re-ran the same verify, passed, expansion continued.
- Task 2 command (SanctionChatMatchEnforcementIntegrationTest 11, MatchServiceTest 7, SwipeMatchIntegrationTest 9, BlockEnforcementIntegrationTest 14, MatchIntegrationTest 8): green.
- Plan-level wave sampling (`com.catspell.api.moderation.*`, `chat.*`, `match.*`): BUILD SUCCESSFUL.
- Acceptance greps: `interactionPolicy` appears 6 times in ChatService and 3 in MatchService; "Conversation not found" 6 times; `findHiddenConversationIdsForUser` precedes the undelivered read.

## Deviations from Plan

None - plan executed exactly as written.

## Issues Encountered

None.

## Known Stubs

None.

## Threat Flags

None. No new endpoint, auth path or schema; all threats T-20-32 to T-20-37 are mitigated by the guards above and asserted in tests.

## Next Phase Readiness

Ready for 20-07.

## Self-Check: PASSED

- FOUND: ChatService.kt, MatchService.kt, SanctionChatMatchEnforcementIntegrationTest.kt
- FOUND commits: eddf4ff, 8d2db3b
