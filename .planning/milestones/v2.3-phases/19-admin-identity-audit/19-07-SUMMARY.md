---
phase: 19-admin-identity-audit
plan: 07
subsystem: auth
tags: [admin-jwt, spring-security, integration-tests, legacy-retirement, testcontainers]

requires:
  - phase: 19-admin-identity-audit
    provides: "Plan 19-06 moved the invite and waitlist controllers to the admin JWT chain; plan 19-04 AdminTestSupport; plan 19-12 AdminConflictException (kept untouched)"
provides:
  - "Invite and waitlist operator test classes running on admin JWT with a mandatory reason"
  - "Legacy-header-only 401 asserted on invite issuance, waitlist list and waitlist convert routes"
  - "Chain-level enumeration safety assertion (unknown vs existing operator route give an identical 401)"
  - "Shared-secret operator scheme removed: filter, guard, test token constant, guard startup test and app.invite.admin-token config key"
affects: [19-15, 19-16]

actuals:
  tokens: 13000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Operator integration tests import AdminTestConfig, call resetClock() in @BeforeEach and mint a bearer via authenticated()"
    - "Deny-by-default test classes kept by name but now assert the retired header opens nothing"

key-files:
  created: []
  modified:
    - src/test/kotlin/com/catspell/api/invite/InviteAdminEndpointIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/invite/InviteGateIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/waitlist/WaitlistAdminIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/waitlist/WaitlistConvertIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/waitlist/WaitlistEnumerationSafetyIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/waitlist/WaitlistRateLimitIntegrationTest.kt
    - src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt
    - src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt
    - src/main/resources/application.yml
    - src/test/resources/application.yml
  deleted:
    - src/main/kotlin/com/catspell/api/common/security/AdminTokenFilter.kt
    - src/main/kotlin/com/catspell/api/common/security/AdminTokenGuard.kt
    - src/test/kotlin/com/catspell/api/TestAdminToken.kt
    - src/test/kotlin/com/catspell/api/common/AdminTokenGuardStartupTest.kt

key-decisions:
  - "Kept the two deny-by-default test classes (invite and waitlist) under their old names, repurposed to prove a legacy-header-only or header-less request is 401, since no configuration switch is left to disable the route"
  - "The no-credentials 401 on the admin chain carries detail 'Authentication required' (shared entry point) while a garbage bearer carries 'Not authorized'; tests assert the real body of each and the enumeration test compares unknown vs existing route bodies directly"
  - "InviteGateIntegrationTest only needed the retired property removed: it already minted its codes through InviteService, not through the operator endpoint"

patterns-established:
  - "Operator route enumeration safety is asserted against the admin chain by comparing status, content type and body of an unmapped and a mapped route without credentials"

requirements-completed: [ADM-11]

coverage:
  - id: D1
    description: "Invite issuance, hashed storage and referrer validation behave identically on admin JWT; garbage bearer, no header and legacy header alone are 401 with no invite written"
    requirement: ADM-11
    verification:
      - kind: integration
        ref: "InviteAdminEndpointIntegrationTest (6 tests) and InviteAdminEndpointIntegrationTestDenyByDefault (2 tests)"
        status: pass
    human_judgment: false
  - id: D2
    description: "Waitlist list and convert behaviours (filtering, limit bounds, 201/409/404/502, rollback, concurrent duplicates) preserved on admin JWT; legacy header alone is 401 on list and convert"
    requirement: ADM-11
    verification:
      - kind: integration
        ref: "WaitlistAdminIntegrationTest (16), WaitlistAdminDenyByDefaultIntegrationTest (3), WaitlistConvertIntegrationTest (18), WaitlistConvertDenyByDefaultIntegrationTest (2)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Legacy filter, guard, test token constant, guard startup test and the app.invite.admin-token key are gone; no reference remains in src"
    requirement: ADM-11
    verification:
      - kind: other
        ref: "grep gates over src and both yml files print 0; full suite ./gradlew test: 763 tests, 0 failures, 1 pre-existing skip (FcmSmokeTest)"
        status: pass
    human_judgment: false

duration: 78min
completed: 2026-12-11
status: complete
plan_head_before: 698daee75f348b50b6af2616ca87870159f08851
plan_head_after: 366494b7f7231c7563e9d997a4fe04dbe07f16ad
commits: 3
---

# Phase 19 Plan 07: Retire the shared operator token Summary

**Invite and waitlist operator tests now run on admin JWT with a mandatory reason, the retired X-Admin-Token opens nothing on any operator route, and the legacy filter, guard, test token and configuration key are deleted.**

## Performance

- **Duration:** 78 min (most of it waiting on Testcontainers runs, including a 25 min full suite)
- **Started:** 2026-12-10T23:33:54Z
- **Completed:** 2026-12-11T00:51:54Z
- **Tasks:** 3
- **Files modified:** 14 (10 edited, 4 deleted)

## Accomplishments
- Six legacy-token test classes ported to admin JWT with every assertion kept; this also cleared the 26 previously failing tests (InviteAdminEndpointIntegrationTest 3, WaitlistAdminIntegrationTest 16 plus its deny-by-default sibling, WaitlistConvertIntegrationTest 6).
- Legacy-header-only 401 asserted on the invite route, the list route (and any admin path) and the convert route, with no invite, conversion or email side effects.
- Enumeration safety moved from the deleted filter to the admin chain: an unmapped and a mapped operator route return a byte-identical 401 without credentials; with a valid admin token the unknown route is 404.
- Production tree no longer authorizes any request from a static secret: `AdminTokenFilter`, `AdminTokenGuard`, `TestAdminToken.kt`, `AdminTokenGuardStartupTest` and `app.invite.admin-token` (env `INVITE_ADMIN_TOKEN`) are removed from `src`.

## Task Commits

1. **Task 1: Invite operator tests on admin JWT, legacy header proven dead** - `bede0e5` (test)
2. **Task 2: Waitlist operator tests (list, convert, enumeration, rate limit) on admin JWT** - `8646ffd` (test)
3. **Task 3: Delete the legacy scheme and its configuration** - `366494b` (feat)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/test/kotlin/com/catspell/api/invite/InviteAdminEndpointIntegrationTest.kt` - issuance on bearer + reason, garbage/none/legacy-only 401, repurposed deny-by-default class
- `src/test/kotlin/com/catspell/api/invite/InviteGateIntegrationTest.kt` - retired property and constant removed
- `src/test/kotlin/com/catspell/api/waitlist/WaitlistAdminIntegrationTest.kt` - list tests on bearer, chain-level enumeration test, legacy-header cases
- `src/test/kotlin/com/catspell/api/waitlist/WaitlistConvertIntegrationTest.kt` - convert tests on bearer with JSON reason body, legacy-header-only case
- `src/test/kotlin/com/catspell/api/waitlist/WaitlistEnumerationSafetyIntegrationTest.kt` - comments updated to the admin chain
- `src/test/kotlin/com/catspell/api/waitlist/WaitlistRateLimitIntegrationTest.kt` - operator throttling helper sends no credentials, still 401, 401, 429
- `src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt`, `GlobalExceptionHandler.kt` - comments only; class, handler and 19-12 additions untouched
- `src/main/resources/application.yml`, `src/test/resources/application.yml` - legacy key removed (`app.invite.enabled` kept)

## Decisions Made
See key-decisions. The removed tests (not ported because the subject no longer exists): `the admin token filter is registered on every admin path after the rate limiter and before Spring Security` (asserted the deleted filter registration bean), and `correct token with a stale Bearer header still lists entries` (a stale bearer now correctly yields 401; replaced by the garbage-bearer and legacy-header cases). Test counts per file (both classes in the file): WaitlistAdminIntegrationTest 19 to 19 (two removed, two added: enumeration comparison and legacy-header-only list), WaitlistConvertIntegrationTest 19 to 20 (+ legacy-header-only convert), InviteAdminEndpointIntegrationTest 7 to 8 (+ legacy-header-only issuance).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug in plan assumption] No-credentials 401 detail differs from garbage-bearer 401 detail**
- **Found during:** Task 2
- **Issue:** Ported assertions expected detail `Not authorized` on credential-less requests; the admin chain's shared entry point answers `Authentication required` there (title is `Unauthorized` in both cases).
- **Fix:** Assertions on credential-less requests now expect `Authentication required`; the garbage-bearer case keeps the title check. No production change; plan 19-05 behaviour is unchanged.
- **Files modified:** `WaitlistAdminIntegrationTest.kt`
- **Committed in:** `8646ffd`

---

**Total deviations:** 1 auto-fixed (test expectation corrected to existing behaviour)
**Impact on plan:** None on scope. `AdminAuthException` handler body is unchanged as required.

## Issues Encountered
- A four-package test run launched through a tool-timeout-bound background shell was killed mid-shutdown (9m37s); the Testcontainers containers disappear at JVM shutdown while Spring contexts are still closing, so the JVM lingers on Hikari connect timeouts (pre-existing, cosmetic). Re-ran detached: four-package pack BUILD SUCCESSFUL, then full suite BUILD SUCCESSFUL (763 tests, 0 failures, 1 skipped `FcmSmokeTest`, pre-existing).
- Out of scope, left for plan 19-16: `docs/CONFIGURATION.md` and `docs/openapi.yaml` still mention the retired token (plan 19-16 owns the cutover documentation, RESEARCH A3).

## Known Stubs
None.

## Threat Flags
None - no new network endpoints, auth paths or schema changes; the plan only removed surface (T-19-23 mitigated).

## User Setup Required
None for this plan. Operator scripts that still send `X-Admin-Token` now receive 401 (flagged assumption A3; documented in plan 19-16).

## Next Phase Readiness
- ADM-11 is covered here and in 19-06; ready for 19-15 and 19-16 (documentation of the cutover and the `INVITE_ADMIN_TOKEN` removal).

## Self-Check: PASSED
- Deleted files confirmed absent; grep gates: `admin-token` in resources 0, `AdminTokenGuard|AdminTokenFilter|TEST_ADMIN_TOKEN` in src 0, `X-Admin-Token` in src/main 0.
- Commits `bede0e5`, `8646ffd`, `366494b` are ancestors of HEAD.
- Four-package pack and the full suite pass.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-11*
