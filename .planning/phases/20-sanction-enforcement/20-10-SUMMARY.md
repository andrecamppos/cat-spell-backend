---
phase: 20-sanction-enforcement
plan: 10
subsystem: auth
tags: [sanctions, denylist, email-change, spring-boot, kotlin, integration-test]

requires:
  - phase: 20-sanction-enforcement
    provides: BannedEmailService denylist (plan 03) and the register 403 ACCOUNT_BANNED contract (D-06)
provides:
  - denylist guard in EmailChangeService.requestChange (403 ACCOUNT_BANNED, no side effects)
  - denylist guard in AuthService.confirmEmailChange before the token claim
  - SanctionEmailChangeDenylistIntegrationTest (11 HTTP-level cases)
affects: [20-sanction-enforcement verification, SANC-06]

actuals:
  tokens: 6500
  tasks: 2
  commits: 2
plan_head_before: 9cb56f8b978623867cc32d262c55a46742b9777a
plan_head_after: 7b1ccaba4093c9c6f4e7d071e91567c59608e7a3
commits: 2

tech-stack:
  added: []
  patterns:
    - "Denylist check is read-only and runs before any state mutation or single-use claim, so a refusal leaves no side effects"

key-files:
  created:
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionEmailChangeDenylistIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/auth/service/EmailChangeService.kt
    - src/main/kotlin/com/catspell/api/auth/service/AuthService.kt

key-decisions:
  - "Request-step guard sits before existsByEmail (not after, as the review sketch has it) so a banned owner whose account row still exists answers 403, never a masking 409"
  - "A denied confirm does not consume the token; it stays usable once the denylist row is released"

requirements-completed: [SANC-06]

coverage:
  - id: D1
    description: "change-email to a banned mailbox (original, upper-case, +tag) answers 403 ACCOUNT_BANNED with the register body and creates no row, sends no mail, invalidates no earlier request, consumes no throttle token"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#change-email to a banned mailbox answers 403 ACCOUNT_BANNED in every spelling and does nothing"
        status: pass
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#a denied request invalidates no earlier pending request"
        status: pass
    human_judgment: false
  - id: D2
    description: "Check order in requestChange: password, denylist, existsByEmail, throttle (wrong password still INVALID_CURRENT_PASSWORD; no-account denied mailbox is 403)"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#a wrong current password with a denied target answers INVALID_CURRENT_PASSWORD not ACCOUNT_BANNED"
        status: pass
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#a denied attempt consumes no per address throttle token"
        status: pass
    human_judgment: false
  - id: D3
    description: "confirm-email-change toward a target that became denied answers 403, leaves the token unused and every row untouched, and the same token works after release"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#confirm toward a target that became denied answers 403 writes nothing and a release makes the same token work"
        status: pass
      - kind: integration
        ref: "SanctionEmailChangeDenylistIntegrationTest#the same denied confirm twice returns equal bodies and changes nothing"
        status: pass
    human_judgment: false
  - id: D4
    description: "Existing behavior kept: banned requester swapping to a clean address still succeeds and denies it; suspension denylists nothing"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionAuthEnforcementIntegrationTest (17 tests), AccountCredentialsIntegrationTest (6), SanctionRouteSweepIntegrationTest (6)"
        status: pass
    human_judgment: false

duration: 9min
completed: 2026-12-12
status: complete
---

# Phase 20 Plan 10: Email-change denylist guard Summary

**A banned mailbox can no longer be attached to another account via change-email: both the request step and the confirm step now answer the register 403 ACCOUNT_BANNED and leave no row, mail or consumed token behind (WR-01 closed).**

## Performance

- **Duration:** 9 min
- **Started:** 2026-12-11T23:58:07Z
- **Completed:** 2026-12-12T00:05:06Z
- **Tasks:** 2
- **Files modified:** 3 (2 main, 1 new test)

## Accomplishments
- `EmailChangeService.requestChange` rejects a denied target (any normalized spelling) right after the password check and before `existsByEmail`, the rate bucket and prior-request invalidation.
- `AuthService.confirmEmailChange` rejects a target that became denied after issuance, before the atomic `markUsed` claim, so the token stays unused and reusable after the denylist row is released.
- Only writer of `users.email` besides register is now behind the denylist (`user.email = ` appears once in src/main, in confirmEmailChange).
- 11-case integration test drives the real endpoints; the 17 + 6 + 6 existing sanction auth, credentials and route-sweep tests stay green.

## Task Commits

1. **Task 1: Request-step tracer** - `c20a50a` (fix)
2. **Task 2: Confirm-step guard and regression pack** - `7b1ccab` (fix)

**Plan metadata:** committed separately (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/auth/service/EmailChangeService.kt` - injects BannedEmailService, denylist guard in requestChange, KDoc order updated
- `src/main/kotlin/com/catspell/api/auth/service/AuthService.kt` - denylist guard in confirmEmailChange before markUsed
- `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionEmailChangeDenylistIntegrationTest.kt` - request and confirm step cases with mail capture

## Decisions Made
- Guard placed before `existsByEmail` per the plan (differs from the review sketch) so 403 is never masked by 409.
- Tracer gate: the tracer `<verify>` is automated-only and was run to green (7 request-step tests) before the confirm-step expansion.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Plan assumption incorrect] Post-lift and suspended-owner controls cannot answer 202 while the owner row exists**
- **Found during:** Task 1 (test design)
- **Issue:** The plan expects the formerly denied address to answer 202 after `actions.lift` on the owner, and 202 for a suspended owner's mailbox. The owner's account row still holds that address, so `existsByEmail` answers 409 in both cases. Likewise a post-lift confirm to the owner's still-registered mailbox would hit the users.email unique constraint.
- **Fix:** Tests assert 409 (proves the denylist no longer refuses, and a suspension denylists nothing) for the existing-owner cases, and use a synthetic denylist row (`bannedEmailService.deny` then `releaseForSanction`, no FKs by design) for the 202 and the confirm-200-after-release proofs, which model a lifted ban for a mailbox with no live account.
- **Files modified:** SanctionEmailChangeDenylistIntegrationTest.kt
- **Verification:** 11/11 tests pass
- **Committed in:** c20a50a, 7b1ccab

**2. [Rule 3 - Blocking/compile safety] MockEmailConfig is a public nested class, not private**
- **Issue:** `@Import(Outer.MockEmailConfig::class)` on the enclosing class cannot reference a private nested class; the existing AccountCredentialsIntegrationTest uses a public nested class.
- **Fix:** Public nested `@TestConfiguration`, same shape as the existing test.

---

**Total deviations:** 2 auto-fixed (1 Rule 1 test-expectation correction, 1 Rule 3). **Impact:** test-only adjustments; production behavior is exactly as specified, no scope creep.

## Issues Encountered
None.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- WR-01 closed; plans 20-11 to 20-13 (WR-02, WR-03) are independent of these files.

## Known Stubs
None.

## Threat Flags
None - no new endpoint, trust boundary or schema change.

## Self-Check: PASSED

- Files exist: EmailChangeService.kt, AuthService.kt, SanctionEmailChangeDenylistIntegrationTest.kt
- Commits exist: c20a50a, 7b1ccab
- Acceptance greps: `isDenied` line (70) between `matches` (62) and `existsByEmail` (76); confirm `isDenied` (227) between `expiresAt.isBefore` (221) and `markUsed` (233); `user.email = ` appears once; build.gradle.kts unchanged since afabec2.
- Verify command: 11 + 17 + 6 + 6 tests, 0 failures.

---
*Phase: 20-sanction-enforcement*
*Completed: 2026-12-12*
