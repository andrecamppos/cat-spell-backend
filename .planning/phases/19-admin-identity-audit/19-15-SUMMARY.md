---
phase: 19-admin-identity-audit
plan: 15
subsystem: testing
tags: [integration-tests, route-sweep, audit-coverage, canary, spring-security, admin]
status: complete

requires:
  - phase: 19-admin-identity-audit
    provides: "19-07 rewritten operator tests on admin JWT; 19-08 legacy header removed; 19-13 audit list; 19-14 refresh and logout; 19-04 AdminTestSupport and MutableClock"
provides:
  - "AdminOnboardingFlowIntegrationTest: the full operator path (temporary password, forced change, TOTP enrollment, session, invite with reason, audit trail, refresh, logout) through the real chain"
  - "AdminTokenIsolationIntegrationTest: route sweep over every route discovered from the live handler mappings, both directions, nine credential kinds, legacy header dead with the old property set"
  - "AdminAuditIntegrationTest: audit coverage table keyed by route and method with forward protection, uniform mandatory-reason enforcement, canary secret scan, evidence completeness"
  - "AdminRouteDiscovery: shared test helper that reads routes from RequestMappingHandlerMapping"
affects: [19-16, future admin routes]

actuals:
  tokens: 13300
  tasks: 3
  commits: 3
plan_head_before: f64b1117cba5c9cb373c0be21f459bb7a621ee42
plan_head_after: f4e7147f75eab1b5b91a4348aadf0f6110139bfa

tech-stack:
  added: []
  patterns:
    - "Sweeps derive their route list from RequestMappingHandlerMapping, with a floor assertion so a broken discovery cannot pass vacuously"
    - "Forward protection: a mutating admin route absent from the audit coverage table fails the build and names the route"
    - "Canary scan: distinctive secrets pushed through real flows, then every audit column cast to text and searched"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/admin/AdminOnboardingFlowIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminTokenIsolationIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminRouteDiscovery.kt
  modified: []

key-decisions:
  - "Shared route discovery lives in one small test helper (AdminRouteDiscovery) instead of being duplicated in the isolation and audit classes"
  - "The signature-tamper credential alters the first character of the signature segment, not the last: with an HS-signed JWT the last base64url character carries unused bits, so changing it can leave the decoded signature identical"
  - "Coverage-table forward protection asserts equality with the discovered set (not only subset), so a stale table row for a removed route also fails"

patterns-established:
  - "Test-only plans prove non-vacuity by mutation: a temporary production change must turn the sweep red, then be restored"

requirements-completed: [ADM-08, ADM-09, ADM-10, ADM-11, ADM-12, ADM-13]

coverage:
  - id: D1
    description: "Phase success criterion 1 end to end: password then forced change then TOTP enrollment then session; invite with reason; five-row audit trail in order; refresh; logout; pre-logout refresh and access tokens refused"
    status: verified
    evidence: "AdminOnboardingFlowIntegrationTest test 1"
  - id: D2
    description: "No shortcut yields a session: password alone, password-change challenge on /totp, challenge as bearer, wrong code, replayed accepted code; no admin_sessions row until the accepted code"
    status: verified
    evidence: "AdminOnboardingFlowIntegrationTest test 2"
  - id: D3
    description: "Sweep integrity: at least the 16 shipped admin routes discovered, exactly four public auth routes, positive control reaches every protected route with a valid token"
    status: verified
    evidence: "AdminTokenIsolationIntegrationTest sweep-integrity and positive-control tests"
  - id: D4
    description: "Direction one: no credential, random bearer, app-user JWT, three challenge tokens, revoked-session token, disabled-admin token, altered signature, legacy header and expired access token each get 401 on every protected admin route; public routes never 2xx or change state"
    status: verified
    evidence: "AdminTokenIsolationIntegrationTest direction-one and public-route tests; mutation of anyRequest().hasRole to permitAll turned two tests red"
  - id: D5
    description: "Direction two: an admin access token is 401 wherever the anonymous request is 401 on every non-admin /api route and never 2xx where anonymous was refused"
    status: verified
    evidence: "AdminTokenIsolationIntegrationTest user-route test"
  - id: D6
    description: "ADM-11 cutover is code-level: with app.invite.admin-token set to a 40-character value the legacy header grants nothing on any admin route"
    status: verified
    evidence: "AdminTokenIsolationIntegrationTest legacy-property test (asserts the property is set in the Environment)"
  - id: D7
    description: "ADM-12 coverage table: each of eight mutating routes writes exactly one SUCCESS row with action, actor, reason and target; missing, null, empty, blank and 1001-character reasons are 400 with no row and no state change; 1000 characters accepted"
    status: verified
    evidence: "AdminAuditIntegrationTest tests 9 and 10"
  - id: D8
    description: "Forward protection: a discovered mutating admin route missing from the table fails with a message naming the route"
    status: verified
    evidence: "AdminAuditIntegrationTest test 11; removing the unlock entry turned it red, then was restored"
  - id: D9
    description: "Canary: temporary, reset and new passwords, TOTP secret and otpauth URI, invite codes, access, refresh and challenge tokens appear in no audit column nor in the served audit list; reasons round-trip verbatim"
    status: verified
    evidence: "AdminAuditIntegrationTest canary and verbatim-reason tests; adding the temporary password to ADMIN_CREATED details turned the canary test red, then was restored"
  - id: D10
    description: "Failure evidence is complete: three bad passwords, one bad code, one refresh reuse produce exactly ADMIN_LOGIN_FAILED x3, ADMIN_TOTP_FAILED, ADMIN_REFRESH_REUSE_DETECTED"
    status: verified
    evidence: "AdminAuditIntegrationTest test 13"
  - id: D11
    description: "Whole-phase gate: the entire Gradle test suite is green"
    status: verified
    evidence: "./gradlew test BUILD SUCCESSFUL; 112 classes, 799 tests, 0 failures, 0 errors, 1 skipped (FcmSmokeTest)"

duration: 100min
completed: 2026-12-11
---

# Phase 19 Plan 15: End-to-end onboarding, route sweep, audit coverage and canary Summary

**Three integration classes that prove Phase 19 as a whole: one operator onboarded end to end, every route swept for credential isolation in both directions with the legacy header dead, and every admin mutation covered by a forward-protected audit table with no secret reaching it.**

## Accomplishments

- `AdminOnboardingFlowIntegrationTest` (tracer): admin A creates admin B, B goes password then forced change then TOTP enrollment (Base32 secret decoded, code computed) then a session with an 8-hour expiry, issues an invite with a reason, and reads back exactly `INVITE_ISSUED, ADMIN_LOGIN_SUCCESS, ADMIN_TOTP_ENROLLED, ADMIN_PASSWORD_CHANGED, ADMIN_CREATED` in id order with the right actors, targets and reasons. After a refresh and a logout, both refresh tokens and both access tokens are 401 and A sees `ADMIN_LOGOUT` newest. The no-shortcut test shows no session row before the accepted code, and a replayed code is refused.
- `AdminTokenIsolationIntegrationTest`: routes come from `requestMappingHandlerMapping`. Guard test requires the 16 shipped admin routes and exactly the four public auth POSTs. Positive control reaches every protected route with a fresh session. Direction one sweeps nine credential kinds over every protected route (and well-formed wrong bodies over the public routes, with state snapshots proving nothing changed). Direction two shows an admin token changes nothing on any user route. The class runs with `app.invite.admin-token` set to a 40-character value and the legacy header still yields 401 everywhere.
- `AdminAuditIntegrationTest`: a table of the eight mutating non-session routes, each proven to write exactly one SUCCESS row; five invalid-reason variants proven 400 with zero rows and unchanged state; a forward-protection test that fails naming any discovered mutating route missing from the table; a canary scan over every audit column and the served audit list; verbatim reason round-trip; exact failure-evidence rows.
- Non-vacuity was shown by mutation, not assumed: changing the admin chain to `permitAll()` turned the sweep red; adding the temporary password to the create-admin audit details turned the canary red; removing the unlock table entry turned forward protection red. All three were restored before committing.
- Phase gate: full suite BUILD SUCCESSFUL, 112 classes, 799 tests (785 before plus 14 new), 0 failures, 0 errors, 1 skipped (`FcmSmokeTest`), read from the Gradle XML reports.

## Task Commits

1. Task 1 (tracer): onboard an operator end to end and read the audit trail back - `3f2aef7`
2. Task 2: credential isolation sweep, both directions, dead legacy header - `7fa5c21`
3. Task 3: audit coverage table, canary scan, failure evidence - `f4e7147`

## Deviations from Plan

### Auto-fixed / adjusted

**1. [Rule 3 - Blocking] Podman API forwarding was down**
- **Found during:** Task 1 (first run)
- **Issue:** `win-sshproxy` failed to start, so no `docker_engine` pipe existed and Testcontainers could not find a Docker environment.
- **Fix:** Stopped the machine, removed the stale `%LOCALAPPDATA%\Temp\podman\podman-machine-default-api.sock` left from 10 Dec, restarted it; forwarding came back on `npipe:////./pipe/docker_engine`. No repo file changed. (An attempt to expose the Podman API over TCP was refused by the permission system and was not pursued.)

**2. [Rule 3 - Scope] Extra shared test helper**
- `AdminRouteDiscovery.kt` was added beside the three planned classes so the isolation and audit classes share one discovery implementation. Test code only, no production change.

**3. Signature-tamper credential**
- The plan names "last signature character altered". The class alters the first character of the signature segment instead, because a change confined to the unused trailing bits of the last base64url character may not alter the decoded signature, which would make the check unreliable.

**4. Equality instead of subset in forward protection**
- The plan allowed the table to be a superset of the discovered mutating routes. The test asserts equality, so a stale table row for a removed route also fails.

No production code was created or modified.

### Process notes

- The plan-commit ledger was created before the first commit (base `f64b111`); `commits: 3` is measured from it.
- The first full run finished its tests but the worker JVM lingered about 10 minutes closing about 30 cached contexts against already-removed containers; that run was interrupted by stopping the Gradle daemon before the XML reports were written, so it was discarded and the suite was rerun to completion (35m54s, BUILD SUCCESSFUL).
- Requirements: `requirements.ready-ids` reported ADM-08 to ADM-13 ready, so they were marked complete. ADM-01 (the flagged separate-trust-domain interpretation) was deliberately left pending for the orchestrator and plan 19-16 to confirm.

## Threat Flags

None. The plan adds only test code and no new network surface. T-19-53, T-19-54 and T-19-55 are mitigated by the sweeps, forward protection and canary scan above.

## Known Stubs

None.

## Self-Check: PASSED

- Files exist: `AdminOnboardingFlowIntegrationTest.kt`, `AdminTokenIsolationIntegrationTest.kt`, `AdminAuditIntegrationTest.kt`, `AdminRouteDiscovery.kt`.
- Commits `3f2aef7`, `7fa5c21`, `f4e7147` are ancestors of HEAD; `git rev-list --count f64b111..HEAD` was 3 before the docs commit.
- Full suite (detached `./gradlew test`, after the final code commit `f4e7147`): BUILD SUCCESSFUL in 35m54s; 112 classes, 799 tests, 0 failures, 0 errors, 1 skipped (`FcmSmokeTest`).
