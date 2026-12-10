---
phase: 19-admin-identity-audit
plan: 06
subsystem: api
tags: [spring-security, audit, transactions, invites, waitlist, kotlin]

requires:
  - phase: 19-admin-identity-audit
    provides: "19-01 AdminAuditService.record (MANDATORY propagation), 19-04 AdminPrincipal/AdminRequestMetaResolver/AdminTestSupport, 19-05 order-1 admin JWT chain"
provides:
  - "AdminOperatorActions: transactional facade issueInvite and convertWaitlistEntry, each one mutation plus one audit row"
  - "POST /api/admin/invites, GET /api/admin/waitlist and POST /api/admin/waitlist/{id}/invite on admin JWT at their old URLs"
  - "Mandatory reason (D-08) on both mutations: IssueInviteRequest and ConvertWaitlistRequest"
affects: [19-07, 19-15]

requirements-completed: [ADM-11, ADM-12]

actuals:
  tokens: 14000
  tasks: 3
  commits: 5
plan_head_before: 7317f558150734b05acfce2332d8500f9ef0faff
plan_head_after: 796bdeb27f7c308f919c9a5262db713948fc0a22

tech-stack:
  added: []
  patterns:
    - "Audited-mutation facade: one @Transactional method calls the unchanged service, then the MANDATORY audit write, so rollback removes both"
    - "Audit target id for secrets is a hash prefix (first 12 hex of SHA-256), never the secret"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt
    - src/test/kotlin/com/catspell/api/admin/AdminOperatorActionsIntegrationTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/invite/controller/InviteAdminController.kt
    - src/main/kotlin/com/catspell/api/invite/model/IssueInviteRequest.kt
    - src/main/kotlin/com/catspell/api/waitlist/controller/WaitlistAdminController.kt
    - src/main/kotlin/com/catspell/api/waitlist/model/WaitlistDtos.kt

key-decisions:
  - "Facade methods take the already trimmed reason from the controller and trim again so the audit writer is safe against any other caller"
  - "Business rejections (409, 404, 400 unknown referrer) write no audit row: only authentication events carry FAILURE this phase (flagged assumption A8)"
  - "The audit write happens after the email send inside the same transaction, so every rollback path also removes the audit row"

duration: 27 min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 06: Audited operator invite and waitlist endpoints Summary

**Invite issuance and waitlist conversion now authenticate with the admin JWT at their old URLs, require a 1000-character-bounded reason, and write exactly one audit row in the same transaction through an `AdminOperatorActions` facade that leaves `InviteService` and `WaitlistService` untouched.**

## Performance

- **Duration:** 27 min
- **Completed:** 2026-12-10T18:27Z
- **Tasks:** 3
- **Files:** 6 (2 created, 4 modified)

## Accomplishments

- The acting admin is taken only from the authenticated `AdminPrincipal`; the controllers no longer read `X-Admin-Token` or depend on the legacy guard (the guard class is deleted in 19-07).
- `INVITE_ISSUED` rows carry target `INVITE`, a 12-character lowercase hex SHA-256 prefix of the code and `referrer=<uuid|none>`; `WAITLIST_CONVERTED` rows carry target `WAITLIST_ENTRY` and the entry id. Tests assert the raw code is absent from every audit column.
- Reason rules: missing body (with and without a content type), `{}`, empty, whitespace-only, null and 1001 characters are 400 with no side effects; exactly 1000 characters is accepted and stored in full; the stored reason is trimmed; newlines, quotes, markup and non-ASCII text round-trip unchanged.
- ADM-12 rollback: provider error, sender exception and a hung sender (timeout) all answer 502 with the entry still CONFIRMED and zero invite and zero audit rows.
- Two simultaneous conversions of one entry produce exactly one 201 and one 409, one invite, one email, one audit row.
- 409, 404 and unknown-referrer 400 leave no audit row; the waitlist list is not audited; unauthenticated calls are 401 with no rows.

## Task Commits

1. **Task 1: Audited invite issuance (tracer, TDD)** - `b260602` (test, RED), `a191862` (feat, GREEN)
2. **Task 2: Audited waitlist conversion (TDD)** - `111109b` (test, RED), `6b210d1` (feat, GREEN)
3. **Task 3: Contract edges and reason handling** - `796bdeb` (test)

Tracer gate: `<verify>` re-run end to end after Task 1 (3 tests green), then expansion continued.

## Files Created/Modified

- `src/main/kotlin/com/catspell/api/admin/action/AdminOperatorActions.kt` - transactional audited facade
- `src/main/kotlin/com/catspell/api/invite/controller/InviteAdminController.kt` - admin JWT principal, delegates to the facade
- `src/main/kotlin/com/catspell/api/invite/model/IssueInviteRequest.kt` - mandatory reason
- `src/main/kotlin/com/catspell/api/waitlist/controller/WaitlistAdminController.kt` - admin JWT, list unaudited, convert audited
- `src/main/kotlin/com/catspell/api/waitlist/model/WaitlistDtos.kt` - `ConvertWaitlistRequest`
- `src/test/kotlin/com/catspell/api/admin/AdminOperatorActionsIntegrationTest.kt` - 15 integration tests

## Decisions Made

See key-decisions above; otherwise followed the plan as specified.

## Deviations from Plan

### Auto-fixed Issues

**1. [Interpretation - test contract] Disabled-admin 401 compared with a garbage token, not with a missing token**
- **Found during:** Task 3
- **Issue:** The plan asks for "the same generic 401 body for no token and for a token of a disabled admin". By plan 19-05's design a missing token is answered by the entry point (`Authentication required`) while any presented-but-invalid token, including a disabled admin's, is answered by the JWT filter (`Not authorized`). Both are generic 401 problem bodies; the filter and entry point belong to 19-05 and are outside this plan's files.
- **Fix:** The test asserts the property that matters for secrecy: a disabled admin's token yields exactly the same body as a garbage token on both endpoints (no account-state oracle), both endpoints agree with each other, the body does not mention "disabled", and a missing token is a 401 that is identical across the two endpoints. No production code changed.
- **Files modified:** src/test/kotlin/com/catspell/api/admin/AdminOperatorActionsIntegrationTest.kt
- **Committed in:** 796bdeb

**2. [Scope note] `convertWaitlistEntry` was added to the facade in Task 1**
- The facade constructor needs `WaitlistService` and both methods are small, so the conversion method was committed with the Task 1 file; the Task 2 tests (RED) still failed until the controller and DTO were migrated, and passed afterwards.

**Total deviations:** 1 test-contract interpretation, 1 sequencing note. **Impact:** none on behavior or scope.

## Issues Encountered

A failed Python rewrite of the test file (surrogate escape) truncated it once; it was restored from the last commit and the Task 3 tests re-appended. No committed work was lost.

## Known Stubs

None.

## Threat Flags

None. T-19-20 (attribution, mandatory reason), T-19-21 (no raw code in audit) and T-19-22 (rollback of audit with conversion) are covered by the integration tests.

## Interim state (by design)

The legacy `X-Admin-Token` test classes (`InviteAdminEndpointIntegrationTest`, `WaitlistAdminIntegrationTest`, `WaitlistConvertIntegrationTest` HTTP tests and others) still fail with 401 until plan 19-07 rewrites them and deletes `AdminTokenGuard`. `compileKotlin compileTestKotlin` succeeds.

## Next Phase Readiness

Plan 19-07 can delete `AdminTokenGuard`/`AdminTokenFilter` and rewrite the legacy test classes against admin JWT with the reason in the body. The facade pattern is reusable for later audited operator mutations.

## Self-Check: PASSED

- Created files exist; commits b260602, a191862, 111109b, 6b210d1, 796bdeb are ancestors of HEAD.
- `./gradlew test --tests "*AdminOperatorActionsIntegrationTest" --tests "*AdminChainBoundaryIntegrationTest" --tests "*WaitlistServiceConvertTest" --tests "*InviteServiceTest" --tests "*WaitlistJoinIntegrationTest"` green (42 tests, 0 failures).
- Acceptance greps: `INVITE_ISSUED` 1, `WAITLIST_CONVERTED` 1, `AuthenticationPrincipal` 2 in the invite controller, `@field:NotBlank` 1 in IssueInviteRequest, `ConvertWaitlistRequest` 2 in the waitlist controller.

---
*Phase: 19-admin-identity-audit*
*Completed: 2026-12-10*
