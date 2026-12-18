---
phase: 20-sanction-enforcement
plan: 03
subsystem: auth
tags: [kotlin, spring, jwt, sanctions, problem-detail, denylist, testing]

requires:
  - phase: 20-sanction-enforcement
    provides: "20-01 BannedEmailService, SanctionTestSupport; 20-02 AccountAccessGate, SanctionService, SanctionActions"
provides:
  - AccountRestrictedException (type, reasonCode?, endsAt?) with a secondary constructor from ActiveRestriction
  - AccountRestrictionProblem (code, detail, properties, toJson) and writeAccountRestricted, one 403 body for handler and filter
  - GlobalExceptionHandler.handleAccountRestricted
  - AuthService sanction checks in login, refreshToken, register and confirmEmailChange
  - JwtAuthenticationFilter per-request gate check and SANCTION_EXEMPT_PATH_PREFIXES (empty)
affects: [20-04, 20-05, 20-06, 20-07, 20-08, 21-admin-actions]

tech-stack:
  added: []
  patterns:
    - "One 403 body builder shared by a @RestControllerAdvice handler and a servlet filter writer"
    - "Gate lookup placed outside the try block that maps token failures to 401"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/common/security/AccountRestrictionProblem.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAuthEnforcementIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAccessTokenIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt
    - src/main/kotlin/com/catspell/api/common/exception/GlobalExceptionHandler.kt
    - src/main/kotlin/com/catspell/api/auth/service/AuthService.kt
    - src/main/kotlin/com/catspell/api/common/security/JwtAuthenticationFilter.kt

key-decisions:
  - "The 403 body keys title, status, detail, code, reasonCode, suspendedUntil are the client contract; a ban omits suspendedUntil entirely and no free-text reason, report id or reporter data is ever emitted"
  - "Sanction check order in login: after the password match, before EMAIL_NOT_VERIFIED (A5); in refresh: before the revoked branch (D-09); in register: after age gate and invite validation, before the duplicate check (D-06)"
  - "SANCTION_EXEMPT_PATH_PREFIXES stays an empty named constant (A4: no user logout endpoint) and a test asserts it is empty; DELETE /api/devices/{deviceId} is gated"
  - "confirm-email-change under an active BAN denies the new address under the same sanction id so a lift releases both rows; suspensions deny nothing"

patterns-established:
  - "Servlet-side problem writers (writeUnauthorized, writeAccountRestricted) build JSON by hand; the controller-side handler uses ProblemDetail.setProperty with the same property map"

requirements-completed: [SANC-02, SANC-03, SANC-06]

coverage:
  - id: D1
    description: "A suspended or banned user is refused at login with 403 ACCOUNT_SUSPENDED or ACCOUNT_BANNED (reason code, end date for a suspension) only after the password matches; no token is minted and an ended or lifted sanction logs in normally"
    requirement: "SANC-02"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAuthEnforcementIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D2
    description: "A sanctioned refresh answers 403 before reuse detection and revokes nothing; after a lift the old token is 401"
    requirement: "SANC-03"
    verification:
      - kind: integration
        ref: "SanctionAuthEnforcementIntegrationTest#refresh with a pre sanction token answers 403 ACCOUNT_SUSPENDED not reuse and a lift makes it 401"
        status: pass
    human_judgment: false
  - id: D3
    description: "A banned email cannot register in original, upper-case, +tag spellings; repeated attempts return identical bodies and create no row; the denylist survives deleting users; confirm-email-change under a ban denies the new address"
    requirement: "SANC-06"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAuthEnforcementIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "A still-valid access token is refused with the shared 403 on every user route immediately after a sanction and works again after a lift or expiry; body parity with the login 403; garbage and missing tokens keep their 401 bodies"
    requirement: "SANC-03"
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/sanction/SanctionAccessTokenIntegrationTest.kt"
        status: pass
    human_judgment: false

duration: 45 min (wall clock, of which about 26 min was the wide wave-sampling run)
completed: 2026-12-11
status: complete
actuals:
  tokens: 22000
  tasks: 3
  commits: 3
commits: 3
plan_head_before: 0d55d86fcdd42a9dac42b3e76fc6dc9f55fefb44
plan_head_after: d296381
---

# Phase 20 Plan 03: Auth Surface Enforcement Summary

**Sanctioned accounts are locked out of login, refresh, register (normalized denylist), confirm-email-change and every authenticated route via one shared 403 ACCOUNT_SUSPENDED / ACCOUNT_BANNED body**

## Performance

- **Duration:** about 45 min wall clock (16:55Z to about 17:35Z); the wide wave-sampling run alone took 26 min
- **Tasks:** 3 of 3
- **Files:** 3 created, 4 modified

## Accomplishments

- `AccountRestrictionProblem` is the single builder for the 403 body; `GlobalExceptionHandler` applies it with `setProperty`, `JwtAuthenticationFilter` writes it through `writeAccountRestricted`, and a test asserts the six documented values match across both writers.
- `AuthService.login` refuses after the password check and before `EMAIL_NOT_VERIFIED` (unknown email and wrong password stay a generic 401, no refresh token row is created). `refreshToken` checks the gate before the revoked branch, so a sanctioned refresh is a 403 with no "reuse" wording and no extra revocation.
- `register` rejects a denied mailbox after the age gate and invite validation and before the duplicate check; the denylist survives truncating the users table. `confirmEmailChange` denies the new address when the account has an active BAN.
- `JwtAuthenticationFilter` looks the restriction up outside the try block that maps token failures to 401, skips nothing (empty exempt list), and leaves the SecurityContext untouched on refusal.

## Task Commits

1. Task 1 (tracer): login refusal, exception, shared body, handler - `7e9b462`
2. Task 2: refresh before reuse, register denylist, confirm-email-change - `ad964a3`
3. Task 3: JwtAuthenticationFilter gate and access token tests - `d296381`

## Verification

- Task 1: `*SanctionAuthEnforcementIntegrationTest` 8 tests, 0 failures (tracer feedback gate: automated-only verify, passed, expansion proceeded).
- Task 2: `*SanctionAuthEnforcementIntegrationTest` 17 tests, `*RefreshTokenIntegrationTest` 8, `*AuthIntegrationTest` 15, `*AccountCredentialsIntegrationTest` 6, all green.
- Task 3: `*SanctionAccessTokenIntegrationTest` 7 tests, `*AuthIntegrationTest` 15, `*ErrorHandlingIntegrationTest` 10, all green.
- Wave sampling `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.auth.*" --tests "com.catspell.api.common.*" --tests "com.catspell.api.admin.*" --tests "com.catspell.api.waitlist.*"`: BUILD SUCCESSFUL (26m 29s). Admin and waitlist packages were included because the filter constructor changed and `AdminChainBoundaryIntegrationTest` and `WaitlistEnumerationSafetyIntegrationTest` autowire it.
- Acceptance greps: ACCOUNT_BANNED and ACCOUNT_SUSPENDED present in AccountRestrictionProblem.kt, `reasonText|reason_text` count 0, `restrictionOf` precedes `emailVerifiedAt` in login and `storedToken.revoked` in refreshToken, `isDenied` sits between `inviteService.validate` and `existsByEmail`, `bannedEmailService.deny` count 1, `SANCTION_EXEMPT_PATH_PREFIXES` count 2 in the filter, no edit inside `shouldNotFilter`.

## Deviations from Plan

None - plan executed exactly as written.

### Process notes

- Plan test case (d) asks the filter and login bodies to match on the six documented keys. The controller path also carries Spring's standard `instance` (and `type`) members, which the hand-built servlet body does not, so the test compares the six documented keys on both and allows only `type`/`instance` as extras on the login side. The filter body is asserted to contain exactly the six keys.
- A few extra test cases beyond the plan list (media type, free-text reason absent, no other session revoked by a refused refresh, lift releases both denylist rows) were added; they only strengthen the listed contracts.

## Known Stubs

None.

## Threat Flags

None. T-20-13 to T-20-19 mitigations are implemented and asserted; T-20-20 (register 403 oracle) is accepted per D-06.

## Issues Encountered

None.

## Next Phase Readiness

Ready for 20-04: the gate now refuses every REST route, so Plan 04 only needs to cover the WebSocket (STOMP) connect and live-session close path. `AccountRestrictedException` and `AccountRestrictionProblem` are available for any later surface that must emit the same 403.

## Self-Check: PASSED

- Created files exist on disk: AccountRestrictionProblem.kt, SanctionAuthEnforcementIntegrationTest.kt, SanctionAccessTokenIntegrationTest.kt.
- Commits `7e9b462`, `ad964a3`, `d296381` are ancestors of HEAD.
