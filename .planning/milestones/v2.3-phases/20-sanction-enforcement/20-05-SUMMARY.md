---
phase: 20-sanction-enforcement
plan: 05
subsystem: discovery
tags: [kotlin, spring, native-sql, sanctions, discovery, feed, testing]

requires:
  - phase: 20-sanction-enforcement
    provides: "20-02: AccountAccessGate, InteractionPolicy, SanctionActions, Clock bean"
provides:
  - findDiscoveryFeed sanction predicate (user_sanctions NOT EXISTS) in both UNION branches with a Clock-fed :now
  - DiscoveryService guarded by InteractionPolicy at the four call sites (owner-profile, user-profile, swipe by cat, swipe by user)
  - FeedSanctionPredicateIntegrationTest (SQL-versus-gate parity, strict boundary, empty feed, pagination)
  - SanctionDiscoveryEnforcementIntegrationTest (pretend-not-exist 404s, 404-before-409 ordering, no match, restoration)
affects: [20-06, 20-07, 20-08]

tech-stack:
  added: []
  patterns:
    - "SQL twin of an in-memory gate: same open-row rule (lifted_at IS NULL AND (ends_at IS NULL OR ends_at > :now)) fed by the one Clock bean"
    - "Pretend-not-exist comparison: sanctioned-target 404 body equals the absent-resource body once the per-request instance field is dropped"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/FeedSanctionPredicateIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDiscoveryEnforcementIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/discovery/model/SwipeRepository.kt
    - src/main/kotlin/com/catspell/api/discovery/service/DiscoveryService.kt

key-decisions:
  - "The requester is not filtered in SQL, only candidates are; a restricted requester is refused upstream (Plan 03) and by InteractionPolicy.isHidden in Kotlin"
  - "The Instant :now binds as timestamptz with no OffsetDateTime fallback needed (parity and adjacency tests prove it)"
  - "DiscoveryService keeps the exact 404 message strings so a sanctioned target is byte-identical to an absent one"

patterns-established:
  - "Feed predicate parity test: eight targets across every sanction state, presence equals NOT gate.isRestricted per target"

requirements-completed: [SANC-04]

coverage:
  - id: D1
    description: "Sanctioned users (suspension, ban) never appear in the feed in either card type; lifted and expired ones do; presence equals the gate for all eight targets"
    requirement: "SANC-04"
    verification:
      - kind: integration
        ref: "FeedSanctionPredicateIntegrationTest#feed presence equals not restricted by the gate for every sanction state across both card types"
        status: pass
    human_judgment: false
  - id: D2
    description: "SQL boundary is strict ends_at > now (now equal shows the user, one millisecond earlier hides), an all-restricted candidate set is 200 with empty cards and no cursor, and cursor paging returns exactly the unrestricted set with no duplicates or gaps"
    requirement: "SANC-04"
    verification:
      - kind: integration
        ref: "FeedSanctionPredicateIntegrationTest#the suspension boundary is strict greater-than at the repository level"
        status: pass
      - kind: integration
        ref: "FeedSanctionPredicateIntegrationTest#an all-restricted candidate set answers 200 with an empty cards array and no cursor"
        status: pass
      - kind: integration
        ref: "FeedSanctionPredicateIntegrationTest#walking the feed with a small page size returns exactly the unrestricted candidates without duplicates or gaps"
        status: pass
    human_judgment: false
  - id: D3
    description: "Owner-profile, user-profile and both swipe routes answer a sanctioned target with the same 404 as an absent resource, with the original messages and no swipe or match row; the guard precedes the duplicate check; routes recover on expiry or lift; a restricted viewer is refused at service level; block behavior is unchanged"
    requirement: "SANC-04"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDiscoveryEnforcementIntegrationTest.kt"
        status: pass
    human_judgment: false

duration: 14 min
completed: 2026-12-11
status: complete
actuals:
  tokens: 20000
  tasks: 2
  commits: 2
commits: 2
plan_head_before: 3a640dfe8ee8d407347101c1671834b1b5858921
plan_head_after: de29ff5
---

# Phase 20 Plan 05: Discovery Enforcement Summary

**Sanctioned users vanish from both feed UNION branches via a Clock-fed user_sanctions NOT EXISTS clause, and DiscoveryService answers them with the same 404 as an absent user through InteractionPolicy**

## Performance

- **Duration:** 14 min (about 17:41Z to 17:55Z)
- **Tasks:** 2 of 2
- **Files:** 2 created, 2 modified

## Accomplishments

- `SwipeRepository.findDiscoveryFeed` gained a `now: Instant` parameter and one `NOT EXISTS (... user_sanctions ...)` line in each UNION branch (`rc.user_id` for CAT, `up.user_id` for HUMAN) with the strict `ends_at > :now` boundary; filtering runs before `LIMIT`/`OFFSET`.
- `DiscoveryService` swapped `BlockService` for `InteractionPolicy` at the four guards in place (same argument order, same exception messages) and takes `Clock` last so the SQL twin and the gate share one time source.
- Parity proven over eight targets (open suspension, ban, lifted, expired, restricted human, healthy human, healthy cat) in both directions, plus strict-boundary, empty-feed and cursor-walk edges.
- Profile and swipe routes: 404 bodies equal the absent-resource body (instance field excluded), swipe guard runs before the duplicate check (404 then 409 after lift), no swipe or match row is created, and routes recover on expiry and lift.

## Task Commits

1. Task 1 (tracer): feed predicate, DiscoveryService rewiring, parity/adjacency/empty/pagination tests - `2f7e397`
2. Task 2: profile and swipe pretend-not-exist enforcement tests - `de29ff5`

## Verification

- `./gradlew test --tests "*FeedSanctionPredicateIntegrationTest" --tests "*DiscoveryIntegrationTest" --tests "*BlockEnforcementIntegrationTest"`: BUILD SUCCESSFUL (4 new tests, 0 failures).
- `./gradlew test --tests "*SanctionDiscoveryEnforcementIntegrationTest" --tests "*OwnerProfileIntegrationTest" --tests "*SwipeMatchIntegrationTest" --tests "*BlockEnforcementIntegrationTest" --tests "*BlockEndpointIntegrationTest"`: BUILD SUCCESSFUL (9 + 7 + 9 + 14 + 6 tests, 0 failures).
- Acceptance greps: `user_sanctions` 2, `ends_at > :now` 2, `interactionPolicy.isHidden` 4, `clock.instant` 1; message counts `"Cat not found"` 4, `"User not found"` 2, `"User profile not found"` 3.
- Tracer feedback gate: tracer `<verify>` is automated-only and passed; expansion proceeded.

## Deviations from Plan

None - plan executed exactly as written.

### Process notes

- The plan's acceptance criterion expects `"User profile not found"` to appear 2 times; the file has 3 occurrences both before and after this plan (profile lookup, guard, user lookup). The count is unchanged, so the intent (messages preserved) is met.
- Case (d) of Task 2 is split into a cat-swipe test and a user-swipe test; the plan's eight cases (a) to (h) are all covered (nine test methods).

## Known Stubs

None.

## Threat Flags

None. T-20-27 to T-20-31 mitigations are implemented and asserted (identical 404 bodies, predicate in both branches with parity, guard before match creation, 404 before 409, one Clock for gate and SQL).

## Issues Encountered

None.

## Next Phase Readiness

Ready for 20-06. `InteractionPolicy` is now the sole visibility predicate at the discovery call sites; the Compile warnings about unnecessary `!!` in `DiscoveryService` are pre-existing and out of scope.

## Self-Check: PASSED

- Created test files and the SUMMARY exist on disk; commits `2f7e397` and `de29ff5` are ancestors of HEAD.
