---
phase: 20-sanction-enforcement
plan: 13
subsystem: docs
tags: [openapi, documentation, drift-test, sanctions, email-change]

requires:
  - phase: 20-sanction-enforcement
    provides: "plans 10-12: email-change ban check, per-ban denylist ownership (V28), serialized idempotent ban()"
provides:
  - "OpenAPI: change-email check order and 403 INVALID_CURRENT_PASSWORD / ACCOUNT_BANNED examples; confirm-email-change 403 ACCOUNT_BANNED (token not consumed)"
  - "API.md Account restrictions bullet naming both email-change routes"
  - "CONFIGURATION.md per-ban denylist ownership, email-change coverage, one-open-ban guarantee"
  - "SanctionDocsConsistencyTest drift cases for all of the above"
affects: [21-admin-moderation-endpoints]

actuals:
  tokens: 3500
  tasks: 2
  commits: 2
plan_head_before: 27bef8bf5f9ee4dab3abb6faab8abc545791451c
plan_head_after: fdb2dc6cf7fb708423d8f707ff43f31630322aba

tech-stack:
  added: []
  patterns: ["docs drift guard: flattened OpenAPI YAML and section-phrase assertions"]

key-files:
  created: []
  modified:
    - docs/openapi.yaml
    - docs/API.md
    - docs/CONFIGURATION.md
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDocsConsistencyTest.kt

key-decisions:
  - "Register documentation and 403 left untouched (D-06, WR-04 accepted tradeoff)"
  - "API.md gets one bullet rather than new route sections, since it never documented the email-change routes"

requirements-completed: [SANC-06]

coverage:
  - id: D1
    description: "OpenAPI documents change-email check order, its two 403 outcomes and confirm-email-change 403 ACCOUNT_BANNED"
    requirement: SANC-06
    verification:
      - kind: unit
        ref: "SanctionDocsConsistencyTest#change-email 403 names both the wrong password and the banned address"
        status: pass
      - kind: unit
        ref: "SanctionDocsConsistencyTest#confirm-email-change declares a 403 that names the ban"
        status: pass
    human_judgment: false
  - id: D2
    description: "API.md and CONFIGURATION.md describe email-change refusal, per-ban denylist ownership and one open ban"
    requirement: SANC-06
    verification:
      - kind: unit
        ref: "SanctionDocsConsistencyTest#the API reference names both email change routes"
        status: pass
      - kind: unit
        ref: "SanctionDocsConsistencyTest#the Account Sanctions section documents per-ban denylist ownership and the one open ban rule"
        status: pass
    human_judgment: false

duration: 5min
completed: 2026-12-12
status: complete
---

# Phase 20 Plan 13: Sanction docs for email change, per-ban denylist and one open ban Summary

**OpenAPI, API reference and operator guide now document the email-change 403 ACCOUNT_BANNED, per-ban denylist ownership and the one-open-ban guarantee, guarded by four new drift cases.**

## Performance

- **Duration:** 5 min
- **Started:** 2026-12-12T00:48:44Z
- **Completed:** 2026-12-12T00:51:33Z
- **Tasks:** 2
- **Files modified:** 4

## Accomplishments
- change-email describes the check order (password 403, banned 403, taken 409, throttle 429) with an accountBanned example; confirm-email-change gains a 403 stating the token is not consumed
- CONFIGURATION.md replaces "lifting the ban releases the denylist row" with per-ban ownership ("last of their bans") and email-change coverage; new one-open-ban bullet
- Drift cases (j)-(m) fail if the 403s, route names or phrases disappear; red state was observed before the docs edits

## Task Commits

1. **Task 1: OpenAPI tracer** - `9f03a89` (docs)
2. **Task 2: API reference and configuration guide** - `fdb2dc6` (docs)

## Files Created/Modified
- `docs/openapi.yaml` - change-email and confirm-email-change 403 contracts
- `docs/API.md` - email-change bullet in Account restrictions
- `docs/CONFIGURATION.md` - denylist ownership and one-open-ban bullets
- `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDocsConsistencyTest.kt` - four new cases

## Decisions Made
None - followed plan as specified.

## Deviations from Plan

None - plan executed exactly as written. The tracer's red run was done with all four new cases present; cases (l) and (m) were then held back to Task 2 so each commit is green on its own.

## Issues Encountered
None. The plan-level full `./gradlew test` gate was not run here per the orchestrator instruction (the orchestrator runs the post-wave gate); the targeted `SanctionDocsConsistencyTest` and `AdminDocsConsistencyTest` pass, V28 is the highest migration, and build.gradle.kts is unchanged.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
Gap closure documentation complete; awaiting the orchestrator's full-suite phase gate.

## Self-Check: PASSED

---
*Phase: 20-sanction-enforcement*
*Completed: 2026-12-12*
