---
phase: 19-admin-identity-audit
plan: 13
subsystem: api
tags: [spring-boot, jpa-criteria, keyset-pagination, audit, admin]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 append-only admin_audit_log entity and AdminAuditService; 19-05 admin filter chain; 19-04 AdminTestSupport"
provides:
  - "GET /api/admin/audit: newest-first keyset listing with actor/action/targetType/targetId/outcome/from/to filters"
  - "AuditCursor codec (opaque base64url of v1:<id>, canonical-only decode)"
  - "AuditQueryService.list(filter, limit, cursor) through the Criteria API"
affects: [19-14, 19-15, operator-panel]

actuals:
  tokens: 8500
  tasks: 3
  commits: 3
plan_head_before: 82d929b11ad7df9de13a18fb358f28e653483f7b
plan_head_after: 8f986c9684ebfa4a44cfb698cdb37c055ba2fd6c

tech-stack:
  added: []
  patterns:
    - "Keyset pagination on the identity id with size-plus-one fetch (no count query, no empty trailing page)"
    - "Cursor with a single canonical encoding per id (re-encode comparison), fixed error message"
    - "Criteria API only on the audit entity: request values are bound parameters, repository stays query-free"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/audit/AuditDtos.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AuditQueryService.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AuditController.kt
    - src/test/kotlin/com/catspell/api/admin/AdminAuditListIntegrationTest.kt
  modified: []

key-decisions:
  - "from and to are parsed in the controller with Instant.parse from raw strings, because Spring's DateTimeFormat conversion turns an empty value into null and the plan requires an empty string to be a 400"
  - "Date bounds are rounded UP to the next microsecond before binding: exact for both >= from and < to over microsecond-aligned data, and immune to the JDBC driver rounding sub-microsecond values"
  - "Blank targetType/targetId are bound as-is (match nothing) rather than treated as absent; blank action/outcome/from/to are 400"

patterns-established:
  - "Audit read route: GET only on /api/admin/audit; read-only wiring asserted via RequestMappingHandlerMapping and the repository's declared methods"

requirements-completed: [ADM-13]

coverage:
  - id: D1
    description: "GET /api/admin/audit lists rows newest first (id descending) with all twelve fields, behind the admin chain (401 for no token, app JWT, legacy header)"
    requirement: ADM-13
    verification:
      - kind: integration
        ref: "AdminAuditListIntegrationTest#lists real audit rows newest first with every field populated"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#no token an app-user token and the legacy header alone are all 401"
        status: pass
    human_judgment: false
  - id: D2
    description: "Filters (actor, action, targetType, targetId, outcome) AND-combined; half-open date range exact to the microsecond; malformed inputs are 400, injection text is data"
    requirement: ADM-13
    verification:
      - kind: integration
        ref: "AdminAuditListIntegrationTest#single and combined filters return exactly the matching rows newest first"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#date range is half open to the microsecond"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#invalid enum and uuid filters are 400 problem bodies and injection text is data"
        status: pass
    human_judgment: false
  - id: D3
    description: "Keyset pagination: ties, adjacency, empty results, 1..200 clamp, forged cursors rejected, stable under concurrent inserts, GET-only"
    requirement: ADM-13
    verification:
      - kind: integration
        ref: "AdminAuditListIntegrationTest#ties on occurred_at paginate with no overlap and no gap"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#forged and non canonical cursors are 400 and never echoed"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#rows inserted between page requests never shift the walk in progress"
        status: pass
      - kind: integration
        ref: "AdminAuditListIntegrationTest#audit route is read only and exposes no write path"
        status: pass
    human_judgment: false

duration: 13min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 13: Audit List Summary

**GET /api/admin/audit: newest-first keyset listing over the append-only audit table with AND-combined filters, a half-open microsecond-exact date range, an opaque canonical `v1:<id>` cursor and a 1..200 page clamp, all through bound Criteria API parameters**

## Performance

- **Duration:** 13 min
- **Started:** 2026-12-10T18:50:19Z
- **Completed:** 2026-12-10T19:03:00Z
- **Tasks:** 3
- **Files modified:** 4 (all created)

## Accomplishments
- Operators with a live admin session can list audit rows newest first (id descending, so ties on `occurred_at` keep a total order); no token, an app-user JWT and the legacy header all get 401.
- Filters by actor, action, target type, target id, outcome and a half-open `[from, to)` range; `from == to` is a valid empty range, `from > to`, unknown action/outcome, malformed UUID and malformed dates are 400.
- Opaque cursor with exactly one valid string per id: padding, leading zeros, plus sign, whitespace, wrong version, zero, negative and out-of-range ids are all 400 with a fixed message that never echoes the input.
- Size-plus-one fetch: a page ending exactly on the last row returns `nextCursor: null`; walks under concurrent inserts return each original row exactly once.
- Read-only wiring proven: a single GET handler for the path, 405 for POST/PUT/PATCH/DELETE, and the repository declares only `save`, `findById`, `count`.

## Task Commits

1. **Task 1: List real audit rows newest first through the admin chain (tracer)** - `5f51e59` (feat)
2. **Task 2: Filters, half-open date range and input validation** - `154b2f0` (feat)
3. **Task 3: Keyset pagination tests (ties, adjacency, empty, clamp, tamper, stability, read-only)** - `8f986c9` (test)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

_Note: the service already carried the Task 3 behaviours (clamp, canonical decode) from Task 1, so Task 3's commit is tests only; every assertion passed without needing a production fix._

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/admin/audit/AuditDtos.kt` - `AuditEntryResponse` (twelve fields), `AuditPage`, `AuditCursor` codec
- `src/main/kotlin/com/catspell/api/admin/audit/AuditQueryService.kt` - `AuditFilter`, Criteria API keyset query, enum validation, microsecond bound rounding
- `src/main/kotlin/com/catspell/api/admin/audit/AuditController.kt` - `GET /api/admin/audit`
- `src/test/kotlin/com/catspell/api/admin/AdminAuditListIntegrationTest.kt` - 17 integration tests (Tests 1-16 of the plan, some split)

## Decisions Made
- Controller parses `from`/`to` itself (raw `String`, `Instant.parse`) so an empty value is a 400, matching the plan's own Test 6; `@DateTimeFormat` would silently turn it into "no filter".
- Bounds are rounded up to the next microsecond: stored values are microsecond-aligned and pgjdbc rounds finer values, which flipped a boundary row for `to=07.5000001Z`; ceiling is exact for both `>= from` and `< to`.
- Reading the audit log is not audited and any live admin may read it (flagged assumption from the plan, unchanged).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Sub-microsecond date bounds flipped boundary rows**
- **Found during:** Task 2 (iso instants test, `to=...07.5000001Z`)
- **Issue:** The JDBC driver rounds a nanosecond-precision bound to the microsecond, so a row stamped at `07.500000` was excluded by `to=07.5000001Z` although it is strictly earlier.
- **Fix:** `ceilToMicros` on both bounds before binding.
- **Files modified:** `AuditQueryService.kt`
- **Verification:** `iso instants with and without fractions are accepted and bad dates are 400` passes.
- **Committed in:** `154b2f0`

**2. [Rule 1 - Bug] `@DateTimeFormat` Instant params cannot reject an empty value**
- **Found during:** Task 1 design (conflict between the Task 1 action and Test 6)
- **Issue:** Spring converts `from=` to null, i.e. "no filter", but the plan requires an empty string to be a 400.
- **Fix:** Controller takes `from`/`to` as `String?` and parses with `Instant.parse`, throwing `IllegalArgumentException` (mapped to 400).
- **Files modified:** `AuditController.kt`
- **Committed in:** `5f51e59`

---

**Total deviations:** 2 auto-fixed (2 bug). **Impact on plan:** both necessary for the plan's own stated behaviour; no scope creep.

## Issues Encountered
None beyond the deviations above.

## Known Stubs
None.

## Threat Flags
None. The new route sits behind the admin chain (T-19-46), uses bound parameters and a canonical cursor (T-19-45), clamps page size (T-19-47) and maps GET only (T-19-48).

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- The audit read surface is available for the plan 19-15 canary test and a future operator panel; parameter names and the `v1:` cursor prefix are now a contract.
- Legacy X-Admin-Token test classes still fail with 401 until plan 19-07 (known interim state, untouched here).

## Self-Check: PASSED

- Created files exist on disk (AuditDtos.kt, AuditQueryService.kt, AuditController.kt, AdminAuditListIntegrationTest.kt).
- Commits `5f51e59`, `154b2f0`, `8f986c9` are on `phase/19-admin-identity-audit`.
- `./gradlew test --tests "*AdminAuditListIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest"`: 17 + 9 tests, 0 failures. Acceptance greps: `setMaxResults` 1, `createQuery` 2, `readOnly = true` 1.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
