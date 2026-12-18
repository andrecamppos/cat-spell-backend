---
phase: 23-photo-review-queue
plan: 01
subsystem: api
tags: [actuator, micrometer, spring-security, admin-chain, metrics]

requires:
  - phase: 19-admin-foundation
    provides: order-1 admin security chain and AdminJwtAuthenticationFilter
provides:
  - "management.endpoints.web.exposure.include = health,metrics (main and test yml)"
  - "GET /actuator/metrics and /actuator/metrics/{name} served only through the admin JWT chain"
  - "Resolved assumption A2: MeterRegistry exists in @SpringBootTest and /actuator/metrics is served through MockMvc without extra test dependencies"
  - "PhotoReviewMetricsSecurityIntegrationTest access-control regression suite"
affects: [23-05-queue-depth-gauge, admin-ops-docs]

actuals:
  tokens: 9000
  tasks: 2
  commits: 2

tech-stack:
  added: []
  patterns:
    - "Operator-only actuator endpoints are claimed by the order-1 admin chain securityMatcher and skipped by the user JwtAuthenticationFilter"
    - "Gauge probe tests hold the observed object in a companion object (Micrometer keeps it weakly)"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewMetricsSecurityIntegrationTest.kt
  modified:
    - src/main/resources/application.yml
    - src/test/resources/application.yml
    - src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt
    - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt
    - docs/CONFIGURATION.md
    - docs/ARCHITECTURE.md
    - docs/API.md

key-decisions:
  - "Exposure include list is exactly health,metrics; metrics readable over HTTP only via the admin chain (D-13)"
  - "No /actuator/** deny-all backstop on the user chain: it would change authenticated access to /actuator/health/{component}; regression tests pin the boundary instead"
  - "No dependency added: @AutoConfigureMetrics (spring-boot-micrometer-metrics-test) was not needed"

patterns-established:
  - "Admin-claimed actuator paths: add to AdminSecurityConfig securityMatcher and mirror in JwtAuthenticationFilter.shouldNotFilter"

requirements-completed: [ADM-02]

duration: 12min
completed: 2026-12-16
status: complete
plan_head_before: 2c75792d3eec3dedc482789f137159278f400ab6
plan_head_after: 0ceaeb68df7008916e6b10eb5684e2d40456cb19
commits: 2

coverage:
  - id: D1
    description: "An admin access token reads a registered meter through GET /actuator/metrics/{name} (statistic VALUE, value 7.0) and lists meter names"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewMetricsSecurityIntegrationTest#an admin access token reads one registered meter through the metrics endpoint"
        status: pass
      - kind: integration
        ref: "PhotoReviewMetricsSecurityIntegrationTest#an admin lists the registered meter names"
        status: pass
    human_judgment: false
  - id: D2
    description: "Anonymous, app-user JWT, garbage bearer and revoked-session admin callers get 401 on both metrics paths"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewMetricsSecurityIntegrationTest (4 negative-credential tests)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Public contract unchanged: health anonymous 200 UP, info anonymous 401, /actuator/env not served with an admin token"
    requirement: ADM-02
    verification:
      - kind: integration
        ref: "PhotoReviewMetricsSecurityIntegrationTest#health stays public and info stays refused for anonymous callers"
        status: pass
      - kind: integration
        ref: "HealthEndpointIntegrationTest (6 tests)"
        status: pass
    human_judgment: false
  - id: D4
    description: "Operator docs (CONFIGURATION, ARCHITECTURE, API) describe the admin-only metrics endpoint"
    verification:
      - kind: unit
        ref: "AdminDocsConsistencyTest"
        status: pass
    human_judgment: true
    rationale: "Prose accuracy of operator documentation is not asserted by a test beyond the consistency checks"
---

# Phase 23 Plan 01: Metrics Endpoint Behind the Admin Chain Summary

**Spring Boot `metrics` actuator endpoint exposed over HTTP and claimed by the order-1 admin JWT chain, with the user JWT filter skipping it and an 8-test regression suite pinning the boundary.**

## Performance

- **Duration:** ~12 min
- **Started:** 2026-12-16T11:36:00Z (approx.)
- **Completed:** 2026-12-16T11:46:16Z
- **Tasks:** 2
- **Files modified:** 8 (1 created, 7 modified)

## Accomplishments
- `exposure.include` is `health,metrics` in main and test `application.yml`; `/actuator/metrics` and `/actuator/metrics/**` are in the admin chain `securityMatcher` (`hasRole("ADMIN")`).
- `JwtAuthenticationFilter.shouldNotFilter` skips the metrics paths so an admin Bearer is never answered 401 by the user filter.
- Wave 0 spike result (research A2): a `MeterRegistry` bean is present in a plain `@SpringBootTest` and `/actuator/metrics` is served through MockMvc once `metrics` is exposed. `@AutoConfigureMetrics` and the `spring-boot-micrometer-metrics-test` artifact were NOT needed, so no dependency was added and the T-23-SC checkpoint did not trigger.
- Regression suite: 401 for anonymous, app-user JWT, garbage Bearer and revoked-session admin; admin lists names and reads one meter; `/actuator/env` is 4xx with an admin token; health anonymous 200 UP, info anonymous 401.
- Operator docs updated in `docs/CONFIGURATION.md`, `docs/ARCHITECTURE.md`, `docs/API.md`.

## Task Commits

1. **Task 1: Admin token reads a registered meter through /actuator/metrics (tracer spike)** - `e07139b` (feat)
2. **Task 2: Pin the metrics access boundary with regression tests and document the exposure** - `0ceaeb6` (test)

**Plan metadata:** committed separately (docs: complete plan)

Tracer gate: the Task 1 verify (`PhotoReviewMetricsSecurityIntegrationTest` + `HealthEndpointIntegrationTest`) passed end-to-end (1 + 6 tests) before expansion.

## Files Created/Modified
- `src/main/resources/application.yml`, `src/test/resources/application.yml` - exposure include `health,metrics`
- `src/main/kotlin/com/catspell/api/admin/config/AdminSecurityConfig.kt` - securityMatcher widened, KDoc updated
- `src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt` - skip for `/actuator/metrics` paths
- `src/test/kotlin/com/catspell/api/admin/photo/PhotoReviewMetricsSecurityIntegrationTest.kt` - spike plus access-control suite (8 tests, probe gauge `access.probe`)
- `docs/CONFIGURATION.md`, `docs/ARCHITECTURE.md`, `docs/API.md` - exposure contract

## Decisions Made
- No `/actuator/**` deny-all backstop on the user chain (would alter authenticated `/actuator/health/{component}` access); tests pin the boundary.
- Gauge probe observed object lives in the test companion object because Micrometer holds it weakly and JUnit creates a new instance per method.

## Deviations from Plan

None - plan executed exactly as written.

## Issues Encountered
None. Test runs take ~2-3 min each because of Testcontainers startup.

## Authentication Gates
None.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 23-05 can register the `photo.review.queue.depth` gauge and read it through `/actuator/metrics/photo.review.queue.depth` with an admin token; the probe pattern (companion-held gauge object, `MeterRegistry` injected) is proven.
- Known stubs: none.

## Self-Check: PASSED
- Created file present: PhotoReviewMetricsSecurityIntegrationTest.kt
- Commits `e07139b` and `0ceaeb6` are on branch phase/23-photo-review-queue
- Acceptance greps pass (include list x2, matcher entries, filter skip, docs lines, 8 @Test)
- Verify command: PhotoReviewMetricsSecurityIntegrationTest 8/8, HealthEndpointIntegrationTest 6/6, AdminDocsConsistencyTest 12/12

---
*Phase: 23-photo-review-queue*
*Completed: 2026-12-16*
