---
phase: 19-admin-identity-audit
plan: 05
subsystem: security
tags: [spring-security, filter-chain, jwt, cors, kotlin]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 AdminSessionRepository.findLiveAdminEmail, 19-04 AdminJwtService, AdminPrincipal, AdminTestSupport, app.admin.allowed-origins key"
provides:
  - "Order-1 SecurityFilterChain on /api/admin/** (adminSecurityFilterChain) with an inline, non-bean AdminJwtAuthenticationFilter"
  - "Per-request live admin-and-session check (D-05), strict expiry, no cache"
  - "AdminCorsPolicy: deny-by-default config-driven origin allowlist (D-15), AdminAccessDeniedHandler (403 problem+json)"
  - "User chain at order 2 with /api/admin/** denyAll backstop; legacy AdminTokenFilter servlet registration removed"
affects: [19-06, 19-07, 19-15]

requirements-completed: [ADM-01, ADM-09]

actuals:
  tokens: 9500
  tasks: 3
  commits: 3
plan_head_before: fd3b51c322df3aa0e4d0e6d9d6b3cc269e46d799
plan_head_after: f0e48260b0d3b2e821cf246a3327b51be233ee1f

tech-stack:
  added: []
  patterns:
    - "Security filter constructed inside the chain @Bean (no stereotype, no FilterRegistrationBean) so Boot cannot register it on every path"
    - "Public auth paths tolerate a stale or garbage Bearer (ignored as no credentials); every other admin path answers 401"
    - "CORS deny-by-default via an empty CorsConfiguration registered on the admin path, which makes preflights answer 403"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt
    - src/main/kotlin/com/catspell/api/admin/config/AdminCorsPolicy.kt
    - src/main/kotlin/com/catspell/api/admin/security/AdminJwtAuthenticationFilter.kt
    - src/main/kotlin/com/catspell/api/admin/security/AdminAccessDeniedHandler.kt
    - src/test/kotlin/com/catspell/api/admin/AdminChainBoundaryIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminJwtAuthenticationFilterTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminCorsPolicyTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/common/config/SecurityConfig.kt
    - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt
    - src/main/kotlin/com/catspell/api/common/security/AdminTokenFilter.kt

key-decisions:
  - "A blank admin allowlist registers an empty CorsConfiguration on the admin source (configuration property stays null) so a preflight is rejected with 403 instead of Spring's silent 200 with no headers"
  - "An invalid token on one of the four public auth paths is ignored by the filter (flagged plan assumption); the controllers authenticate from their own credential"

patterns-established:
  - "Kotlin KDoc must not contain the text /** or /* (for example an /api/admin/** path): Kotlin comments nest and the file fails to compile"

duration: 30 min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 05: Admin chain, JWT filter and CORS Summary

**An order-1 `/api/admin/**` chain with an inline admin JWT filter that re-checks the live admin and session row on every request, a fail-closed user chain, and a deny-by-default operator CORS allowlist.**

## Performance

- **Duration:** 30 min
- **Tasks:** 3
- **Files:** 10 (7 created, 3 modified)

## Accomplishments

- Operator paths need ROLE_ADMIN except POST login, totp, refresh and change-password; a live admin token on an unknown route is 404, while no token, a garbage token, an app-user JWT, a challenge token and a legacy-header-only request are all 401. An admin token on `/api/profile` is 401.
- D-05: disabling the admin, revoking or deleting the session, deleting the admin and session expiry (strict, at exactly `expiresAt`) all flip the same unexpired token to 401 on the next request; an expired 15-minute access token is 401 with a live session.
- The admin filter is in the admin chain only (asserted through `FilterChainProxy`) and is neither a bean nor a servlet registration.
- The legacy `AdminTokenFilterConfig` registration is gone; `SecurityConfig` is `@Order(2)` and `denyAll`s `/api/admin/**`; `JwtAuthenticationFilter` keeps its admin skip with a corrected comment.
- `AdminCorsPolicy`: exact origins, wildcards fail startup with a fixed message, no credentials, preflight allowed for the configured origin, 403 for a foreign origin and for everything when blank.

## Task Commits

1. **Task 1: Admin chain, inline JWT filter, fail-closed user chain (tracer)** - `72ba612` (feat)
2. **Task 2: Immediate-effect matrix and filter unit coverage** - `bdec629` (test)
3. **Task 3: CORS deny-by-default, wiring and no-bean assertions** - `f0e4826` (test, includes the CORS fix below)

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Blank allowlist answered preflights with 200, not 403**
- **Found during:** Task 3 (`AdminCorsDenyByDefaultIntegrationTest`)
- **Issue:** With nothing registered on the CORS source, Spring's `CorsFilter` returns 200 with no headers for a preflight; the plan's truth requires every preflight to be rejected.
- **Fix:** `source` registers an empty `CorsConfiguration` for the admin path when `configuration` is null, which produces 403. `configuration` stays null as specified.
- **Files modified:** src/main/kotlin/com/catspell/api/admin/config/AdminCorsPolicy.kt
- **Commit:** f0e4826

**2. [Rule 3 - Blocking] KDoc containing `/api/admin/**` broke compilation**
- **Found during:** Task 1 first compile
- **Issue:** Kotlin comments nest, so `/**` inside a KDoc opened an unclosed comment.
- **Fix:** Reworded the KDoc text in three new files (no behavior change).
- **Commit:** 72ba612

**Total deviations:** 2 auto-fixed. **Impact:** none on scope.

## Interim state (by design)

The seven test classes that authenticate with the legacy `X-Admin-Token` header now fail by design; plan 19-06 migrates the controllers and plan 19-07 rewrites those tests and deletes `AdminTokenFilter`/guard. The orchestrator's full-suite gate will show them red until then; they were deliberately not run. `compileKotlin compileTestKotlin` succeeds.

## Known Stubs

None.

## Threat Flags

None. T-19-17 (chain gap, user chain permitting admin paths, filter outside chain), T-19-18 (next-request effect) and T-19-19 (permissive CORS) are covered by the tests above.

## Next Phase Readiness

Plan 19-06 can add admin controllers under `/api/admin/**` and rely on ROLE_ADMIN plus an `AdminPrincipal` principal; auth controllers on the four public paths must validate their own challenge, password or refresh credential. The operator panel origin is still unknown, so set `app.admin.allowed-origins` once it is known.

## Self-Check: PASSED

- All created files exist on disk; commits 72ba612, bdec629, f0e4826 are ancestors of HEAD.
- `./gradlew test --tests "*AdminChainBoundaryIntegrationTest" --tests "*AdminJwtAuthenticationFilterTest" --tests "*AdminCorsPolicyTest" --tests "*AdminCors*"` green: 9 + 4 + 3 + 2 + 1 tests, 0 failures.
- Acceptance greps: `@Order(1)` 1, `@Order(2)` 1, `denyAll` 1, `AdminTokenFilterConfig` 0, `class AdminJwtAuthenticationFilter` 1.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
