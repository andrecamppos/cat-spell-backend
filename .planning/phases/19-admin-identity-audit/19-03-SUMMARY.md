---
phase: 19-admin-identity-audit
plan: 03
subsystem: security
tags: [rate-limit, bucket4j, client-ip, x-forwarded-for, cors-preflight, kotlin]

requires:
  - phase: 19-admin-identity-audit
    provides: "Plans 19-01 and 19-02 (no code dependency)"
provides:
  - "ClientIpResolver: trusted-proxy-aware client IP resolution extracted from RateLimitFilter, exposed as bean clientIpResolver"
  - "RateLimitFilter families AUTH, WAITLIST_JOIN, ADMIN_AUTH (/api/admin/auth/*) and ADMIN_API (rest of /api/admin)"
  - "Config key rate-limit.admin-api-capacity (RATE_LIMIT_ADMIN_API_CAPACITY, default 120); admin-capacity now sizes only /api/admin/auth/*"
  - "CORS preflight (OPTIONS) to /api/admin never throttled and consumes no token"
affects: [19-04, 19-05, 19-07, 19-09]

requirements-completed: [ADM-08]

actuals:
  tokens: 9500
  tasks: 3
  commits: 4
plan_head_before: 1b919f03e47c9c64364bacde61c4232093210ee1
plan_head_after: cb6eb69cc60a350a4ba549f1e92ce5c0e411d89d

tech-stack:
  added: []
  patterns:
    - "One shared ClientIpResolver so the throttle and the audit metadata (plan 19-04) see the same address"
    - "Integration tests pin TEST-NET-3 / TEST-NET-1 peer addresses per test to avoid shared-bucket coupling across cached contexts"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/common/security/ClientIpResolver.kt
    - src/test/kotlin/com/catspell/api/admin/AdminRateLimitIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/common/ClientIpResolverTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/common/security/RateLimitFilter.kt
    - src/main/resources/application.yml
    - src/test/resources/application.yml
    - src/test/kotlin/com/catspell/api/waitlist/WaitlistRateLimitIntegrationTest.kt

key-decisions:
  - "Bare /api/admin and /api/admin/auth (no trailing segment) belong to the ADMIN_API family; only paths starting with /api/admin/auth/ spend the strict login budget"
  - "The misconfiguration WARN keeps the RateLimitFilter logger name by passing that logger into ClientIpResolver (both from the filter default and from the Spring bean)"
  - "Admin 429s do not mirror CORS headers (operator panel origin still open; flagged assumption from the plan)"

patterns-established:
  - "TDD per task: failing test commit, then feat commit"

duration: 10 min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 03: Admin rate-limit families and shared IP resolver Summary

**Admin throttling split into a strict per-IP login family (default 5/min, `/api/admin/auth/*`) and a generous API family (default 120/min), CORS preflights exempt, with client-IP logic extracted into a reusable `ClientIpResolver`.**

## Performance

- **Duration:** 10 min (2026-12-10T15:58:50Z to 16:09:00Z)
- **Tasks:** 3 (1 tracer, 2 auto), all TDD
- **Files:** 3 created, 4 modified

## Accomplishments

- `ClientIpResolver` holds the trusted-proxy logic moved unchanged out of `RateLimitFilter` (untrusted peer keyed on `remoteAddr`, rightmost non-trusted canonicalized hop for a trusted peer, once-only WARN that never logs the header value). It is a Spring bean built from the same parsed trusted-proxies set.
- `RateLimitFilter` now has four independent bucket families. `ADMIN_AUTH` covers every path under `/api/admin/auth/`, `ADMIN_API` covers all other `/api/admin` paths, and OPTIONS on the admin surface returns no family (no token consumed). New constructor parameters were appended after `corsConfiguration`, so existing callers (`RateLimitFilter()`) compile unchanged.
- Boundary proof (ADM-08): with `admin-capacity=2`, two logins are admitted and the third is 429 problem+json with a whole-second `Retry-After`; the API family (capacity 3) is independent in both directions.
- Forged `X-Forwarded-For` from an untrusted peer cannot mint buckets; a trusted proxy forwarding two client addresses gives each an independent budget (through the real servlet registration).

## Task Commits

1. **Task 1 RED:** `52faa86` test(19-03): add failing admin rate-limit family tests
2. **Task 1 GREEN:** `127f27b` feat(19-03): split admin throttle into auth and API families on shared IP resolver
3. **Task 2:** `a7ef593` test(19-03): cover preflight exemption, forged header and bare admin paths (also retargets the operator-route test in `WaitlistRateLimitIntegrationTest`)
4. **Task 3:** `cb6eb69` test(19-03): add ClientIpResolver unit coverage

## TDD Gate Compliance

- Task 1: RED commit `52faa86` precedes GREEN `127f27b`. RED run failed two of three tests on the planned assertion (API requests were throttled at the auth capacity because both families shared one bucket); the boundary test passed in RED because that behavior pre-existed. `gsd_run check tdd-red-evidence` was not run (plan is `type: execute`, not `type: tdd`).
- Tasks 2 and 3 are characterization tests over behavior implemented in Task 1 (and the moved resolver logic), so they were green on first run by design; no separate RED commit exists for them.

## Deviations from Plan

None - plan executed exactly as written. The Task 1 verify run with the `*RateLimitIntegrationTest` pattern also matched `WaitlistRateLimitIntegrationTest`, whose operator-route test failed until Task 2 retargeted it to `admin-api-capacity=2`, exactly as the plan anticipated.

## Verification

- `./gradlew test` over the eight rate-limit classes (ClientIpResolverTest, RateLimitFilterWarnTest, RateLimitIntegrationTest, RateLimitBypassIntegrationTest, RateLimitTrustedProxyIntegrationTest, RateLimitBucketsTest, AdminRateLimitIntegrationTest, WaitlistRateLimitIntegrationTest): BUILD SUCCESSFUL. ClientIpResolverTest 6/6, AdminRateLimitIntegrationTest 7/7, 0 failures, 0 skipped.
- Acceptance greps: `ADMIN_AUTH` 4, `ADMIN_API` 5, `ipResolver.resolve` 1, `admin-api-capacity` 1 in each yml, `admin-api-capacity=2` 1 in the Waitlist test, registration-patterns assertion still expects exactly 3 patterns.
- `RateLimitFilterWarnTest` and `RateLimitIntegrationTest` were not edited.

## Known Stubs

None.

## Threat Flags

None. No new network surface beyond what the plan's threat model covers (T-19-10 and T-19-11 mitigated and tested; T-19-12 accepted).

## Issues Encountered

None.

## Next Phase Readiness

Ready for 19-04: inject the `clientIpResolver` bean into `AdminRequestMetaResolver` so the audit IP equals the throttle IP.

## Self-Check: PASSED

- Created files exist: ClientIpResolver.kt, AdminRateLimitIntegrationTest.kt, ClientIpResolverTest.kt (verified on disk).
- Commits 52faa86, 127f27b, a7ef593, cb6eb69 are ancestors of HEAD; `git rev-list --count` from the plan base is 4.
