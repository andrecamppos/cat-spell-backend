---
phase: 20-sanction-enforcement
plan: 07
subsystem: push
tags: [kotlin, spring, sanctions, push, device-tokens, testing]
status: complete

requires:
  - phase: 20-sanction-enforcement
    provides: "20-02: AccountAccessGate.isRestricted, SanctionActions test helper"
provides:
  - PushNotificationService(presenceRegistry, deviceTokenRepository, pushSendService, accountAccessGate) with gate-based suppression in notifyMessage and notifyMatch
  - PushSanctionSuppressionIntegrationTest (7 cases) proving suppression, async pipeline silence with a live positive control, token retention and resume
  - Four new PushNotificationServiceTest cases pinning the four-argument constructor
affects: [20-08, 20-09]

tech-stack:
  added: []
  patterns:
    - "Gate check is the first statement of each push entry point, before any presence or device-token lookup; a gate failure surfaces to PushNotificationListener's try/catch so the push is skipped (fail closed)"
    - "Async AFTER_COMMIT silence is asserted with an Awaitility during/atMost observation window paired with a positive control through the same pipeline"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/PushSanctionSuppressionIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt
    - src/test/kotlin/com/catspell/api/push/PushNotificationServiceTest.kt

key-decisions:
  - "D-10: notifyMessage skips when the recipient OR the sender is restricted; notifyMatch skips when ANY participant is restricted; PushNotificationService depends on AccountAccessGate, not InteractionPolicy"
  - "Device tokens are never read-modified by a sanction path: the service code has no delete/deactivate, and a (token, active) snapshot is identical across suspend, ban and lift"

patterns-established:
  - "Fail-closed push: a gate error in the async path is swallowed by the listener and the push is dropped; no domain write is affected"

requirements-completed: [SANC-04]

duration: 5 min
completed: 2026-12-11
commits: 2
plan_head_before: afcbb45464c3e8b9f69efe9e080d93eccc1766a8
plan_head_after: 77386b3fef24cb1f01efb9323e7acafb1e5858fb
actuals:
  tokens: 14000
  tasks: 2
  commits: 2
---

# Phase 20 Plan 07: Push Sanction Suppression Summary

Match and message pushes to or about a suspended or banned user are skipped by an AccountAccessGate check placed before any presence or device lookup, while device tokens stay untouched so pushes resume after a lift or expiry with no re-registration.

## Accomplishments

- `PushNotificationService` gains `accountAccessGate` as its fourth constructor parameter. `notifyMessage` returns early when the recipient or the sender is restricted; `notifyMatch` returns early when any participant is restricted (T-20-38, T-20-39).
- No token mutation anywhere in the service (T-20-40): the grep for delete/deactivate patterns in the service prints 0.
- `PushNotificationServiceTest` fixture uses a gate mock defaulting to not restricted (existing strict cases untouched) plus four new cases: restricted recipient (no presence/device lookup), restricted sender, restricted match participant, healthy match control.
- `PushSanctionSuppressionIntegrationTest` (7 cases): tracer (suspended recipient skipped, token row kept `active = true`, healthy control sends once); notifyMatch under suspension, ban and lift; real `MatchCreatedEvent` AFTER_COMMIT pipeline silent for a restricted pair (1.5 s observation window) with a positive control pair that does push; service-boundary message suppression for a banned recipient; `(token, active)` snapshot equality across suspend, ban and lift; resume after lift and after expiry with exactly one send per post-sanction call and no replay; suspended sender suppressed then sent once after expiry.

## Task Commits

| Task | Name | Commit |
| ---- | ---- | ------ |
| 1 | Push tracer: gate checks, unit cases, tracer integration case | 67727fe |
| 2 | Match pushes, async pipeline, ban and lift, device-token retention | 77386b3 |

## Verification

- `./gradlew test --tests "*PushNotificationServiceTest" --tests "*PushSanctionSuppressionIntegrationTest"`: green (13 + 1 tests at tracer time).
- `./gradlew test --tests "*PushSanctionSuppressionIntegrationTest" --tests "*PushTriggerIntegrationTest" --tests "*DeviceTokenIntegrationTest" --tests "*TokenPruningTest"`: green (7 + 4 + 6 + 3, 0 failures, 0 skipped).
- `grep -c "accountAccessGate.isRestricted"` in the service: 2. Delete/deactivate grep: 0.

## Deviations from Plan

None - plan executed exactly as written.

## Authentication Gates

None.

## Known Stubs

None.

## Threat Flags

None. No new network surface; the change only removes outbound push dispatches.

## Accepted

- Pushes already handed to the provider before a sanction commits are not recalled.
- The listener-isolated, fail-closed behaviour on gate failure is relied on from `PushNotificationListener`'s existing try/catch and is not separately fault-injected.

## Next

Ready for 20-08.

## Self-Check: PASSED

- FOUND: PushNotificationService.kt, PushNotificationServiceTest.kt, PushSanctionSuppressionIntegrationTest.kt
- FOUND commits: 67727fe, 77386b3
