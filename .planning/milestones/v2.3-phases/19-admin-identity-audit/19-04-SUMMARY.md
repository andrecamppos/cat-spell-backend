---
phase: 19-admin-identity-audit
plan: 04
subsystem: security
tags: [jwt, jjwt, hs512, aes-gcm, totp, fail-fast-config, test-support, kotlin]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 admin/session entities and repositories, 19-02 TOTP/cipher/password primitives, 19-03 shared ClientIpResolver bean"
provides:
  - "AdminJwtService: HS512 access (15 min) and challenge (5 min) tokens on app.admin.jwt-secret, issuer catspell-admin, audiences catspell-admin-api / catspell-admin-challenge, strict now < exp expiry, exp capped by the session expiry"
  - "AdminPrincipal, AdminChallengePurpose, IssuedAccessToken, AdminAccessClaims, AdminChallengeClaims"
  - "AdminBeansConfig: beans totpService, totpSecretCipher, adminPasswordService (no encoder bean)"
  - "AdminRequestMetaResolver.from(request) on the shared ClientIpResolver"
  - "app.admin.* config block (7 keys) in main, test, dev and .env.example with fail-fast validation and no committed production secret"
  - "Test infrastructure: MutableClock, AdminTestConfig, AdminTestSupport/AdminSeed for plans 19-05 through 19-15"
affects: [19-05, 19-06, 19-07, 19-08, 19-09, 19-15]

requirements-completed: [ADM-01, ADM-09, ADM-10]

actuals:
  tokens: 10750
  tasks: 3
  commits: 3
plan_head_before: 81574752bd0315ba16d4615579b0590879c56b88
plan_head_after: 3d992f9f6122dd7914d5dff1e24b306d17d9a074

tech-stack:
  added: []
  patterns:
    - "Eager (non-lazy) key decoding in the service initializer with fixed failure messages that never echo a secret, mirroring AdminTokenGuard"
    - "Strict expiry enforced by the service against the injected Clock (now must be strictly before exp), not by library defaults"
    - "@Primary MutableClock test bean plus AdminTestSupport bean imported through @TestConfiguration; tests call resetClock() in @BeforeEach because contexts are cached"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/security/AdminJwtService.kt
    - src/main/kotlin/com/catspell/api/admin/security/AdminPrincipal.kt
    - src/main/kotlin/com/catspell/api/admin/security/AdminChallengePurpose.kt
    - src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt
    - src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMetaResolver.kt
    - src/test/kotlin/com/catspell/api/admin/AdminTestConfig.kt
    - src/test/kotlin/com/catspell/api/admin/AdminTestSupport.kt
    - src/test/kotlin/com/catspell/api/admin/AdminJwtFoundationIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminJwtServiceTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminPropertiesStartupTest.kt
  modified:
    - src/main/resources/application.yml
    - src/main/resources/application-dev.yml
    - src/test/resources/application.yml
    - .env.example

key-decisions:
  - "The JWT data classes (IssuedAccessToken, AdminAccessClaims, AdminChallengeClaims) live in AdminJwtService.kt next to the service that returns them"
  - "MutableClock lives in AdminTestConfig.kt (the plan lists no separate file) and the test anchor is exposed as the top-level ADMIN_TEST_ANCHOR"
  - "Access tokens also require the header algorithm to be HS512, so an HS256/HS384 token under the same key is rejected"
  - "The secret-equality check compares both the raw strings and the decoded bytes (MessageDigest.isEqual) against jwt.secret"

patterns-established:
  - "Failure message for a malformed admin secret is thrown without chaining the decoder exception, because Base64 decoder messages can name offending characters"

duration: 25 min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 04: Admin JWT foundation Summary

**AdminJwtService issues 15-minute access and 5-minute challenge tokens on a separate HS512 key, issuer and audiences with strict second-level expiry, backed by fail-fast `app.admin.*` validation, bean wiring of the 19-02 primitives and a reusable MutableClock/AdminTestSupport test harness.**

## Performance

- **Duration:** 25 min
- **Completed:** 2026-12-10
- **Tasks:** 3
- **Files modified:** 14 (10 created, 4 modified)

## Accomplishments

- Admin tokens are a separate trust domain at the key level: a user-JWT token is rejected by `parseAccess` and an admin token is rejected by the user `JwtService`; challenge and access tokens reject each other (audience and purpose enforced).
- `exp` is a whole-second NumericDate equal to the lesser of issue time plus 15 minutes and the session expiry truncated down; a session already over cannot be issued a token. Accepted at 899 s, rejected at 900 s and 901 s.
- Startup fails with fixed messages (value never echoed) for a blank, non-base64, 63-byte or equal-to-`jwt.secret` admin JWT secret, and for an AES key that is blank, malformed, 31 or 33 bytes.
- Test secrets are present in `src/test/resources/application.yml` in the same commit as the validation, so existing contexts still boot (verified with `WaitlistJoinIntegrationTest`).
- `AdminTestSupport` (`createAdmin`, `createSession`, `accessToken`, `authenticated`, `bearer`, `totpCode`, `resetClock`) and the `@Primary` `MutableClock` exist for every later plan.

## Task Commits

1. **Task 1: Mint, parse and live-resolve an admin access token end to end** - `4b8ab53` (feat)
2. **Task 2: Request-metadata resolver and fail-fast startup validation** - `87a9d08` (feat)
3. **Task 3: Boundary, precision and claim-layout unit tests** - `3d992f9` (test)

**Plan metadata:** committed separately (docs: complete plan).

## Files Created/Modified

- `src/main/kotlin/com/catspell/api/admin/security/AdminJwtService.kt` - issue/parse of access and challenge tokens, eager key validation
- `src/main/kotlin/com/catspell/api/admin/security/AdminPrincipal.kt`, `AdminChallengePurpose.kt` - contract types for plans 19-05+
- `src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt` - TotpService, TotpSecretCipher, AdminPasswordService beans
- `src/main/kotlin/com/catspell/api/admin/audit/AdminRequestMetaResolver.kt` - audit metadata from the shared ClientIpResolver
- `src/main/resources/application.yml`, `application-dev.yml`, `.env.example`, `src/test/resources/application.yml` - the whole `app.admin` block (jwt-secret, totp-encryption-key, allowed-origins, bootstrap and recovery keys); dev-only throwaway values only in `.env.example`
- `src/test/kotlin/com/catspell/api/admin/AdminTestConfig.kt`, `AdminTestSupport.kt` - clock and seeding helpers
- `AdminJwtFoundationIntegrationTest` (4 tests), `AdminJwtServiceTest` (9), `AdminPropertiesStartupTest` (7)

## Decisions Made

See key-decisions above. The flagged ADM-01 assumption (separate trust domain: own table, key, issuer, audience, filter chain, both-direction rejection) is honored at the key level here; the filter chain (19-05) and route sweep (19-15) complete it.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Doc comment tripped the "no PasswordEncoder in AdminBeansConfig" acceptance grep**
- **Found during:** Task 2 acceptance check
- **Issue:** `grep -c "PasswordEncoder" AdminBeansConfig.kt` printed 1 because the KDoc named the type (acceptance requires 0)
- **Fix:** Reworded the comment; no code change
- **Files modified:** src/main/kotlin/com/catspell/api/admin/config/AdminBeansConfig.kt
- **Verification:** grep prints 0
- **Committed in:** 87a9d08 (amended into the Task 2 commit)

---

**Total deviations:** 1 auto-fixed (1 comment wording)
**Impact on plan:** None. TDD red commits were not made separately: the service and its tests were written together for the tracer and all tests passed on first run, so no service defect surfaced from Task 3.

## Issues Encountered

None. All tests green on first run; no Task 3 service fixes were needed.

## Known Stubs

None.

## Threat Flags

None. No new endpoint, auth path or schema change; the threat register items T-19-13 to T-19-16 are covered by the tests above (route-level sweep remains plan 19-15).

## User Setup Required

None for tests. For any non-local environment set `ADMIN_JWT_SECRET` (`openssl rand -base64 64`, different from `JWT_SECRET`) and `ADMIN_TOTP_ENCRYPTION_KEY` (`openssl rand -base64 32`); the application now refuses to start without them. The dev values in `.env.example` are local-only.

## Next Phase Readiness

Plans 19-05 onward can inject `AdminJwtService`, `AdminRequestMetaResolver`, `AdminTestSupport` and use `app.admin.allowed-origins`, `bootstrap-*`, `recovery-*` without editing any config file. Production deploys must provision the two new secrets before this branch ships.

## Self-Check: PASSED

- Created files exist on disk (verified); commits 4b8ab53, 87a9d08, 3d992f9 are ancestors of HEAD.
- `./gradlew test --tests "*AdminJwtServiceTest" --tests "*AdminPropertiesStartupTest" --tests "*AdminJwtFoundationIntegrationTest"` green (9 + 7 + 4 tests); `WaitlistJoinIntegrationTest` green.
- Decoded test secrets: jwt-secret 64 bytes, totp-encryption-key 32 bytes.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
