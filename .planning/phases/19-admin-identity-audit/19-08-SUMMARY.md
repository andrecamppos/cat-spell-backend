---
phase: 19-admin-identity-audit
plan: 08
subsystem: auth
tags: [spring-boot, application-runner, bootstrap, totp-recovery, audit, kotlin]

requires:
  - phase: 19-admin-identity-audit
    provides: "AdminRepository atomic statements, AdminAuditService, AdminPasswordService, AdminSessionRepository, admin test support (plans 19-01, 19-02, 19-04)"
provides:
  - "AdminBootstrapRunner: idempotent first-admin bootstrap from env (D-16)"
  - "Env TOTP recovery applied once per request id with session revocation and audit (D-02)"
  - "Fail-fast startup validation of the bootstrap and recovery settings with fixed messages"
affects: [19-16-docs, 19-10-admin-login, phase-20, phase-21]

actuals:
  tokens: 9500
  tasks: 3
  commits: 3
plan_head_before: 1a1dd31fb88a7989f3b835908257d50befbd3891
plan_head_after: 8efc8274b7b5808aadef2b1c33ac3bef84e80c73

tech-stack:
  added: []
  patterns:
    - "ApplicationRunner using TransactionTemplate (a @Transactional method called from run on the same instance would not be proxied)"
    - "Runner built directly in tests with explicit parameters instead of extra Spring contexts"
    - "Constructor-time validation with fixed IllegalStateException messages that never echo the value"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/bootstrap/AdminBootstrapRunner.kt
    - src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt
  modified: []

key-decisions:
  - "Env recovery covers TOTP only; a sole admin who forgot the password needs another admin's reset (D-04); no password or account creation path exists in the recovery"
  - "Bootstrap short-circuits on count() > 0 before hashing, so a restart never pays for a BCrypt-12 hash; the atomic insert still guards the race"
  - "Recovery email is not shape-validated: an unknown address logs a fixed WARN and changes nothing"

patterns-established:
  - "Startup runners log fixed text only: no email, password, hash or request id in any log line"

requirements-completed: [ADM-08, ADM-10]

coverage:
  - id: D1
    description: "Bootstrap creates one ADMIN, enabled, must_change_password, BCrypt hash, normalized email, one ADMIN_BOOTSTRAP_CREATED audit row (null actor, system meta); rerun, other email case and existing admin create nothing"
    requirement: ADM-08
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D2
    description: "Two threads bootstrapping an empty table (5 rounds) end with exactly one admin and one audit row"
    requirement: ADM-08
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt#two simultaneous bootstraps"
        status: pass
    human_judgment: false
  - id: D3
    description: "Env recovery clears TOTP, revokes sessions, audits ADMIN_TOTP_RESET_ENV once per request id, never touches the password, silent for an unknown email"
    requirement: ADM-10
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "Paired settings, email shape, password 12 characters / 72 bytes boundaries and request-id format fail startup with fixed messages that never contain the value"
    requirement: ADM-08
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt"
        status: pass
    human_judgment: false

duration: 22min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 08: Admin Bootstrap and Env TOTP Recovery Summary

**ApplicationRunner that creates the first admin from env exactly once (BCrypt-12, forced password change, audited) and applies an env TOTP reset once per request id, with fail-fast validation that never echoes a value**

## Performance

- **Duration:** about 22 min
- **Tasks:** 3 (1 tracer, 2 auto/tdd)
- **Files:** 2 created

## Accomplishments

- First operator exists without a database step; restarts and concurrent starts leave one admin and one audit row (proved with a two-thread test repeated five times inside the test).
- A lost authenticator is recoverable by a deploy-time request id: TOTP secret, confirmation and replay step cleared, sessions revoked, audited with the request id, password untouched.
- Misconfiguration (half-set pairs, bad email, 11-char or 73-byte password, bad request id) stops startup with fixed messages; 12 characters and 72 bytes are accepted.

## Task Commits

1. **Task 1: Idempotent first-admin bootstrap with audit (tracer)** - `7457ea8` (feat)
2. **Task 2: Env TOTP recovery once per request id, concurrent bootstrap** - `e451f3a` (feat)
3. **Task 3: Fail-fast configuration validation** - `8efc827` (feat)

Tracer gate: automated-only verify, re-run green on the tracer commit (5 tests) and again after each expansion task.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Test 14 could not assert the lowercase CHECK in the shared test schema**
- **Found during:** Task 3
- **Issue:** `src/test/resources/application.yml` uses Hibernate `ddl-auto: create-drop`, so the shared integration schema has only a case-sensitive unique email, not the V26 `chk_admins_email_lowercase` CHECK; inserting an uppercase address through JDBC succeeded.
- **Fix:** Test 14 now asserts the stored email equals the normalized spelling and that a duplicate exact address is rejected. The V26 lowercase CHECK remains proven by `AdminAuditMigrationTest` against the Flyway-built schema.
- **Files modified:** src/test/kotlin/com/catspell/api/admin/AdminBootstrapIntegrationTest.kt
- **Commit:** 8efc827

**2. [Rule 1 - Bug] Test boundary for the 255-character email**
- A 250-character local part plus `@b.co` is exactly 255 characters and is valid; the test now uses 251 to exceed the limit. Same commit.

## Issues Encountered

- Kotlin warned that `?: false` on the transaction result was redundant; replaced by `== true` (Task 1 commit).

## Known Stubs

None.

## Threat Flags

None. Threat register T-19-25 and T-19-27 mitigated as planned; T-19-26 accepted. No new endpoints or trust boundaries.

## Notes for Later Plans

- Plan 19-16 docs must tell operators to unset `ADMIN_BOOTSTRAP_EMAIL` and `ADMIN_BOOTSTRAP_PASSWORD` after first start and to change `ADMIN_RECOVERY_REQUEST_ID` to apply a new recovery.
- Bootstrap concurrency guarantee relies on the same email on both instances (unique-email conflict); instances configured with different bootstrap emails could each insert, which is a misconfiguration outside the plan's scope.

## Verification Results

- `./gradlew test --tests "*AdminBootstrapIntegrationTest" --tests "*AdminPropertiesStartupTest" --tests "*AdminRepositoriesIntegrationTest"`: green (14 + 7 + 8 tests, 0 failures).

## Self-Check: PASSED

Created files exist (AdminBootstrapRunner.kt, AdminBootstrapIntegrationTest.kt); commits 7457ea8, e451f3a, 8efc827 are ancestors of HEAD.
