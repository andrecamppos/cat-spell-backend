---
phase: 20-sanction-enforcement
plan: 09
subsystem: moderation-sanctions
tags: [docs, openapi, configuration, sanctions, drift-guard, phase-gate]
status: complete

requires:
  - phase: 20-sanction-enforcement
    provides: "20-02 AccountAccessGate and app.sanction keys, 20-03 403 contract, 20-04 STOMP close, 20-05..20-07 surface behavior, 20-08 acceptance tests"
provides:
  - "docs/CONFIGURATION.md: SANCTION_GATE_TTL_SECONDS and SANCTION_GATE_MAX_SIZE table rows plus the Account Sanctions section"
  - "docs/API.md: Account restrictions (403) contract and per-surface notes for discovery, matches, conversations and WebSocket"
  - "docs/openapi.yaml: CodedProblemDetail reasonCode and suspendedUntil, components.responses.AccountRestricted, 403 on login, refresh, register and getMe"
  - "SanctionDocsConsistencyTest: plain JUnit drift guard over placeholders, codes and reason codes"
affects: [21-admin-actions]

tech-stack:
  added: []
  patterns:
    - "Docs drift test reads repository files with Path.of and flattens openapi.yaml through YamlPropertiesFactoryBean, same technique as AdminDocsConsistencyTest"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDocsConsistencyTest.kt
  modified:
    - docs/CONFIGURATION.md
    - docs/API.md
    - docs/openapi.yaml

key-decisions:
  - "Docs state the plan defaults as current behavior: empty logout exemption list (A4), login check before the unverified-email check, refresh answers 403 not 401, lift releases the denylist row, single-instance gate (A11)"
  - "No apply or lift endpoint is documented; sanctions are described as operator-applied through the admin panel in a later phase"
  - "Only code, reasonCode and suspendedUntil are documented in bodies; no reason text field exists in the docs (T-20-47)"

patterns-established:
  - "Shared AccountRestricted OpenAPI response referenced from operations instead of repeating the 403 body"

requirements-completed: [SANC-02, SANC-03, SANC-04, SANC-06]

duration: 36 min
completed: 2026-12-11
commits: 2
plan_head_before: 8cf64896f64ed80bd7ab7500942399913e191eb3
plan_head_after: ca52c913516c28910739e9c8c2941c8194c16141
actuals:
  tokens: 9000
  tasks: 2
  commits: 2
---

# Phase 20 Plan 09: Sanction Documentation and Phase Gate Summary

**Operators and client developers can configure and consume sanction enforcement from the docs alone: gate env vars and the single-instance caveat, the exact 403 body and per-surface behavior, an OpenAPI model of it, and a plain-JUnit guard that fails on drift. The full suite is green (960 tests, 0 failures).**

## Performance

- **Duration:** about 36 min (31 of them the full-suite phase gate)
- **Tasks:** 2 (1 tracer, 1 auto)
- **Files:** 1 created, 3 modified

## Accomplishments

- CONFIGURATION.md: two variable-table rows (default 60 and 100000, linked to the section) and an `Account Sanctions` section covering what the gate caches, synchronous eviction on the committing instance, the TTL as the single-instance backstop (A11), read-time suspension expiry with no job, the hashed ban denylist that survives account deletion and is released on lift, device tokens kept, enforcement-only scope, and the empty `SANCTION_EXEMPT_PATH_PREFIXES` as the single place to change (D-01, A4).
- API.md: register, login and refresh error lines extended; an `Account restrictions (403)` subsection with a suspension and a ban example, the six `reasonCode` values, no read-only exception, access tokens not revoked while pre-sanction refresh tokens were; notes for discovery (404 as for an absent user), matches (dormant suspension, permanent ban), conversations and WebSocket (close 1008 reason `ACCOUNT_RESTRICTED`, CONNECT/SEND/SUBSCRIBE refused, previews and match pushes suppressed, tokens kept).
- openapi.yaml: top-level Account restrictions section; `CodedProblemDetail` gains `reasonCode` (six-value enum) and `suspendedUntil` (date-time) and lists the two codes; `components.responses.AccountRestricted` with suspension and ban examples; 403 on refresh and getMe referencing it; login 403 extended with both examples beside `EMAIL_NOT_VERIFIED`; register 403 gains an `ACCOUNT_BANNED` example and the check order. Admin paths, schemas and descriptions untouched.
- SanctionDocsConsistencyTest (no Spring context, 9 cases): placeholder-to-table-row, non-vacuous discovery, the Account Sanctions heading, "single instance" and "denylist" in the section, openapi parses, CodedProblemDetail lists codes, reason codes and `suspendedUntil`, AccountRestricted exists, login/refresh/register 403 entries, API.md tokens including every `SanctionReasonCode`.

## Task Commits

1. **Task 1 (tracer): Configuration docs and docs drift test** - `b5a0160` (docs)
2. **Task 2: API reference and OpenAPI** - `ca52c91` (docs)

## Verification

- Tracer gate: `./gradlew test --tests "*SanctionDocsConsistencyTest"` green after Task 1 before expansion.
- Task 2: `./gradlew test --tests "*SanctionDocsConsistencyTest" --tests "*AdminDocsConsistencyTest"` green (admin docs guard still passes).
- Acceptance greps: `ACCOUNT_BANNED` 6 in API.md and 11 in openapi.yaml; `AccountRestricted` 4 in openapi.yaml; `SANCTION_GATE_TTL_SECONDS` 4 in CONFIGURATION.md; one `### Account Sanctions` heading; no `SpringBootTest` in the new test; 0 matches for an apply or lift endpoint in API.md.
- Phase gate: full `./gradlew test` BUILD SUCCESSFUL in 31m 42s, 960 tests, 0 failures, 0 errors, 1 skipped (pre-existing). V27__create_user_sanctions.sql is the highest migration. No file under `src/main` changed in this plan, so no admin route, schema or documentation was touched.

## Deviations from Plan

None - plan executed exactly as written.

A small tooling slip (a Python escape produced a literal newline inside a Kotlin string, failing compilation once) was fixed before the Task 2 commit and is not a plan deviation.

## Issues Encountered

None. The one skipped test in the full run is pre-existing.

## Known Stubs

None.

## Threat Flags

None. Documentation and a test only; T-20-47 (no reason text, report id or reporter identity documented), T-20-48 (register 403 stated plainly) and T-20-49 (drift guard) are addressed.

## Next Phase Readiness

Phase 20 has all nine plans complete; ready for phase verification. Phase 21 can add the apply and lift endpoints against the documented 403 contract.

## Self-Check: PASSED

- FOUND: SanctionDocsConsistencyTest.kt, docs/CONFIGURATION.md, docs/API.md, docs/openapi.yaml
- FOUND commits: b5a0160, ca52c91
