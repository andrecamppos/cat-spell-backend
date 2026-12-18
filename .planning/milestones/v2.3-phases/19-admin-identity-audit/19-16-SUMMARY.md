---
phase: 19-admin-identity-audit
plan: 16
subsystem: docs
tags: [documentation, openapi, configuration, runbook, cutover, audit, consistency-test]
status: complete

requires:
  - phase: 19-admin-identity-audit
    provides: "19-04 admin properties, 19-07 and 19-08 retired operator token and bootstrap/recovery, 19-13 audit list, 19-14 refresh and logout, 19-15 route sweep"
provides:
  - "docs/CONFIGURATION.md: eight new admin variables, four rate-limit families, Admin Identity and Sessions guide, bootstrap and TOTP recovery runbooks, cutover note, audit guide, known residuals"
  - "docs/openapi.yaml: adminBearer scheme replacing adminToken, all 16 admin operations with schemas, revised 401 and 429 text"
  - "AdminDocsConsistencyTest: ten plain JUnit checks that keep the variable table, audit action list, headings, rate-limit families and OpenAPI route and scheme list in step with the code"
affects: [phase 20 to 23 admin routes (the OpenAPI route-set check fails when a new /api/admin route is added without documenting it)]

actuals:
  tokens: 18500
  tasks: 3
  commits: 3
plan_head_before: 2331ed7c80c0b76cccb3d67f26dea91fefa64543
plan_head_after: 044eead81b4ee833d0ac5992751de22535759609

tech-stack:
  added: []
  patterns:
    - "Docs verified by a no-Spring-context JUnit class reading application.yml, the enum and the YAML files from the project directory"
    - "OpenAPI parsed with YamlPropertiesFactoryBean (already on the classpath); the admin route set is compared for equality so an undocumented or stale route fails the build"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt
  modified:
    - docs/CONFIGURATION.md
    - docs/openapi.yaml

key-decisions:
  - "The consistency test asserts equality of the documented and the expected admin route set (not only presence), so a stale or extra OpenAPI route also fails"
  - "OpenAPI is 3.1, so optional-null fields use type arrays instead of nullable"
  - "change-password documents an optional bearer as an empty security requirement alongside adminBearer"

patterns-established:
  - "A documentation placeholder check: any ADMIN_ or RATE_LIMIT_ADMIN_ placeholder added to application.yml needs a table row, or the suite fails and names it"

requirements-completed: [ADM-01, ADM-08, ADM-09, ADM-10, ADM-11, ADM-12, ADM-13]

coverage:
  - id: D1
    description: "Every ADMIN_ and RATE_LIMIT_ADMIN_ placeholder has a variable table row; the retired operator token has none; discovery is not vacuous"
    status: verified
    evidence: "AdminDocsConsistencyTest tests 1 to 3 (red first: undocumented names listed, then green)"
  - id: D2
    description: "Bootstrap (D-16) and env TOTP recovery (D-02) runbooks, including the sole-admin-forgot-password statement"
    status: verified
    evidence: "Written from AdminBootstrapRunner behavior (paired variables, request id pattern, once per id); ADMIN_RECOVERY_REQUEST_ID appears in the table and the runbook"
  - id: D3
    description: "Operator guide: two-step login, three statuses, 5 minute challenge, 15 minute access token, rotating body refresh token, 8 hour cap, reuse and parallel refresh, lockout 5 in 15 for 30 minutes, 12 character and 72 byte policy"
    status: verified
    evidence: "Cross-read against AdminLockoutPolicy, AdminJwtService, AdminSessionService, TotpService, AdminPasswordService constants"
  - id: D4
    description: "Cutover note, CORS (exact origins, deny by default, unreadable 429), audit guide with all 18 actions, residuals"
    status: verified
    evidence: "AdminDocsConsistencyTest tests 4 to 6 (every AdminAuditAction is a backticked token; heading present; four family rows)"
  - id: D5
    description: "OpenAPI: adminBearer scheme, no adminToken, 16 operations, 13 listed schemas, valid YAML"
    status: verified
    evidence: "AdminDocsConsistencyTest tests 7 to 10; OpenApiIntegrationTest still green"
  - id: D6
    description: "Documentation examples contain no real-looking secret"
    status: verified
    evidence: "All values are placeholders (<operator email>, <new unique id>); generation commands only; a 40-character base64 scan of docs/CONFIGURATION.md found nothing; the OpenAPI additions contain no example values"
    note: "Prohibition ADM-10 (privacy) satisfied"

duration: 80 min
completed: 2026-12-11
---

# Phase 19 Plan 16: Cutover Documentation Summary

**Operator documentation for the admin identity system (variables, sign-in and session guide, bootstrap and TOTP recovery runbooks, cutover note, audit guide, residuals) plus the adminBearer OpenAPI reference for all 16 admin routes, guarded by a ten-test consistency class.**

## Performance

- **Duration:** about 80 minutes of work, plus a detached full-suite run
- **Tasks:** 3 (one tracer, two TDD), no production code changed
- **Files:** 2 documents edited, 1 test class created

## Accomplishments

- `docs/CONFIGURATION.md` now has rows for `ADMIN_JWT_SECRET`, `ADMIN_TOTP_ENCRYPTION_KEY`, `ADMIN_ALLOWED_ORIGINS`, `ADMIN_BOOTSTRAP_EMAIL`, `ADMIN_BOOTSTRAP_PASSWORD`, `ADMIN_RECOVERY_TOTP_EMAIL`, `ADMIN_RECOVERY_REQUEST_ID` and `RATE_LIMIT_ADMIN_API_CAPACITY`; the `INVITE_ADMIN_TOKEN` row is gone and the `RATE_LIMIT_ADMIN_CAPACITY` row is narrowed to `/api/admin/auth/*`.
- "Operator Endpoints" is replaced by "Admin Identity and Sessions": sign-in, sessions, lockout and password policy, first-admin bootstrap, TOTP recovery (including that a sole admin who forgot the password has no environment path), management routes, CORS, the audit log (columns, all 18 actions, append-only trigger and its database-owner residual, list parameters and cursor semantics), the cutover note and the residuals list. The rate-limit section now has four families and the Business Limits table gained the admin rows.
- `docs/openapi.yaml` replaces `adminToken` with an `adminBearer` HTTP bearer scheme, documents all 16 operations with request and response schemas and the 401, 409 and 429 responses, adds the 13 listed schemas plus `AdminLoginStatus`, adds a required `reason` to `IssueInviteRequest`, and rewrites `AdminUnauthorized`, `RateLimited`, the Admin tag and the top description.
- `AdminDocsConsistencyTest` (10 tests, plain JUnit): discovers placeholders by regex over `application.yml`, checks every `AdminAuditAction`, the heading, the four family rows, the YAML parse, the exact admin route set, the scheme rules and the schema names.

## Task Commits

1. **Task 1: configuration table and consistency test (tracer)** - `70978bb` (docs). RED first: two of three tests failed naming the undocumented variables, then green.
2. **Task 2: admin guide, runbooks, cutover note, audit guide** - `9e3cc4b` (docs). RED first: three new tests failed, then green.
3. **Task 3: OpenAPI bearer scheme and admin routes** - `044eead` (docs). RED first: three new tests failed, then green with `OpenApiIntegrationTest`.

Tracer gate: `<verify>` is automated-only and was re-run end to end after Task 1 (passed) before expanding.

## Verification

- Targeted: `./gradlew test --tests "*AdminDocsConsistencyTest" --tests "*OpenApiIntegrationTest"` green (10 consistency tests, 0 failures).
- Full suite (detached): **809 tests, 0 failures, 0 errors, 1 skipped (FcmSmokeTest)** across 113 test classes; `BUILD SUCCESSFUL`. This is the previous 799 plus the 10 new tests.
- Acceptance greps: `ADMIN_JWT_SECRET` and `RATE_LIMIT_ADMIN_API_CAPACITY` present, `ADMIN_RECOVERY_REQUEST_ID` 4 occurrences, "Cutover from the shared operator token" 1, "Known residuals" 1, `adminBearer` 16 in `docs/openapi.yaml`.

## Decisions Made

- The retired `INVITE_ADMIN_TOKEN` / `X-Admin-Token` appear only in the cutover note and in the `AdminUnauthorized` description, as removed.
- The table-row test matches only first-cell backticked names, so mentioning the retired variable in prose is allowed while a table row is not.
- The doc states the two admin secrets are required in every environment (they have no default), not only outside development, because that is what the code does.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Accuracy] "Required outside development" corrected to required everywhere**
- **Found during:** Task 1
- **Issue:** The plan text said the two admin secrets are required outside development; `application.yml` gives them no default, so startup fails in every profile.
- **Fix:** The table and the sentence under it say they have no default and startup fails without them.
- **Files modified:** `docs/CONFIGURATION.md`
- **Commit:** 70978bb

**2. [Rule 1 - Accuracy] Added code-derived facts the plan interfaces block did not list**
- **Found during:** Task 2
- **Issue:** The runbook needed details the interfaces block omits: half-set bootstrap or recovery variable pairs fail startup, the request id must match `A-Za-z0-9._:-` up to 128 characters, password change revokes every session including the current one, an enrollment secret stays pending until the first code confirms it.
- **Fix:** Documented from `AdminBootstrapRunner`, `AdminPasswordFlowService` and `AdminChallengeIssuer`.
- **Commit:** 9e3cc4b

**3. [Rule 1 - Format] OpenAPI 3.1 nullable**
- **Found during:** Task 3
- **Issue:** The spec is 3.1.0, where `nullable: true` is invalid.
- **Fix:** Nullable audit and admin fields use `type: [string, 'null']`.
- **Commit:** 044eead

**4. [Documentation hygiene] Acceptance greps**
- "Cutover from the shared operator token" and "Known residuals" had to appear exactly once, so in-text links use different link text ("cutover note", "residuals list").

No Rule 2 to 4 deviations. No auth gates. No stubs introduced.

### Requirements note

`requirements.ready-ids` returned all seven requirement ids, including ADM-01, as ready, so ADM-01 was marked complete along with the rest. 19-15 had left it pending on purpose (separate-trust-domain interpretation); the tooling now reports it ready, and the interpretation caveat is unchanged (admin tokens are rejected on user routes and the reverse, proven by the 19-15 sweep).

## Known Stubs

None.

## Threat Flags

None. No new endpoints, auth paths or schema changes; documentation and one test only.

## Issues Encountered

- The full-suite wall clock was about 89 minutes against the expected 25 to 35, with the Gradle test JVM idling in shutdown for several minutes at the end. Result was green.
- Git warns that LF will become CRLF on the three files; the repository normalizes line endings and the diffs show only intended lines.

## Next Phase Readiness

Phase 19 plans are all executed. Phase 20 can rely on the documented login contract. The OpenAPI route-set check will fail when a later phase adds an `/api/admin` route without documenting it, which is intended.

## Self-Check: PASSED

- Files present: `docs/CONFIGURATION.md`, `docs/openapi.yaml`, `src/test/kotlin/com/catspell/api/admin/AdminDocsConsistencyTest.kt`.
- Commits present on the branch: 70978bb, 9e3cc4b, 044eead.
- Measured commit count since the plan base: 3.
- Full suite: 809 tests, 0 failures, 1 skipped.
