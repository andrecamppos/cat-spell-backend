---
phase: 21-admin-actions-user-notices
plan: 02
subsystem: moderation
tags: [spring-boot, kotlin, async-events, email, push, fcm, notices]

requires:
  - phase: 21-admin-actions-user-notices
    provides: AdminModerationActions warn orchestrator, V29 schema, AdminWarnIntegrationTest seeding (plan 01)
  - phase: 20-sanction-enforcement
    provides: AccountAccessGate and the restricted-user push suppression this plan deliberately exempts
provides:
  - "ModerationNoticeEvent, NoticeKind and exhaustive SanctionReasonCode.noticeLabel() for all four notice kinds"
  - "ModerationNoticeListener: @Async AFTER_COMMIT delivery, email then push in isolated try/catch, kind-only logs"
  - "ModerationNoticeEmailRenderer: fixed subjects, HTML-escaped bodies, appeal address and reference id, no URL"
  - "PushNotificationService.notifyModerationNotice: push without the restricted-account gate"
  - "ModerationAppealContact plus app.moderation.appeal-email (MODERATION_APPEAL_EMAIL): fail-fast at startup"
  - "ModerationNoticeTestConfig shared fixture (relaxed MockK EmailSender and PushSendService) for plans 03 to 05"
affects: [21-03, 21-04, 21-05, 22-reports-queue]

actuals:
  tokens: 14900
  tasks: 3
  commits: 3
plan_head_before: 8998d5d5d7145ab97252c68d51d143221c8aefbb
plan_head_after: 24c0858003e99fd5e1d5f1eb6373e49442e63e07

tech-stack:
  added: []
  patterns:
    - "After-commit async notice listener with per-channel try/catch and kind-only logging"
    - "Event carries ids and precomputed strings only (no entity, address, or report field)"
    - "Shared @TestConfiguration with uniquely named @Primary mocks so all action tests share one cached Spring context"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeEvents.kt
    - src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt
    - src/main/kotlin/com/catspell/api/moderation/service/ModerationAppealContact.kt
    - src/main/kotlin/com/catspell/api/email/service/ModerationNoticeEmailRenderer.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeTestConfig.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeEmailIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticePushIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeFailureIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeRendererTest.kt
    - src/test/kotlin/com/catspell/api/moderation/admin/ModerationPropertiesStartupTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt
    - src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt
    - src/main/resources/application.yml
    - src/test/resources/application.yml
    - .env.example
    - docs/CONFIGURATION.md

key-decisions:
  - "Notice delivery is best effort: @Async + AFTER_COMMIT, no outbox, no retry, no delivery status (D-11)"
  - "Push omits the admin free text and carries the reason label plus appeal address; email carries the escaped free text (A5)"
  - "notifyModerationNotice is the single deliberate exemption from the restricted-account push gate; notifyMatch and notifyMessage are untouched (D-12)"
  - "Event published only from AdminModerationActions so no-ops and lifts can never notify (D-08)"
  - "Renderer builds bodies line by line instead of trimIndent so multi-line admin text cannot break indentation"

patterns-established:
  - "Plans 03 and 04 only publish ModerationNoticeEvent from their audited action wrapper; renderer, push composer and labels already cover all four kinds"
  - "Test mock beans use unique names (moderationNoticeEmailSender) because bean overriding is disabled"

requirements-completed: [ADM-06, NOTE-02]

coverage:
  - id: D1
    description: "Warn commits, then the user's account email receives exactly one fixed-subject notice with escaped reason, reference id and appeal address"
    requirement: ADM-06
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeEmailIntegrationTest.kt#tracer - a warn emails the user one escaped notice with the reason, reference id and appeal address"
        status: pass
    human_judgment: false
  - id: D2
    description: "Push to every active device token with type moderation_notice, label and appeal address but no free text, delivered to suspended and banned users while match and message pushes stay suppressed"
    requirement: ADM-06
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticePushIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D3
    description: "Email failure, push failure or both leave the warn 200 with warning and audit rows; no cross-channel skip; notice sent only after commit; rejected requests send nothing"
    requirement: NOTE-02
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeFailureIntegrationTest.kt"
        status: pass
    human_judgment: false
  - id: D4
    description: "A real report against the user leaks no reporter id, reporter email, report id or report details into subject, html, text or push"
    requirement: ADM-06
    verification:
      - kind: integration
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeFailureIntegrationTest.kt#a notice for a user with a report against them contains no report or reporter detail"
        status: pass
    human_judgment: false
  - id: D5
    description: "Renderer escaping, fixed subjects against header injection, no URL, all four kinds, push composer without free text"
    requirement: ADM-06
    verification:
      - kind: unit
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationNoticeRendererTest.kt"
        status: pass
    human_judgment: false
  - id: D6
    description: "Application refuses to start when app.moderation.appeal-email is blank, malformed or absent, without echoing the value"
    requirement: ADM-06
    verification:
      - kind: unit
        ref: "src/test/kotlin/com/catspell/api/moderation/admin/ModerationPropertiesStartupTest.kt"
        status: pass
    human_judgment: false

duration: 31min
completed: 2026-12-13
status: complete
---

# Phase 21 Plan 02: Moderation Notice Pipeline Summary

**Async after-commit moderation notice pipeline (escaped email, then label-only push) triggered by the warn action, with isolated failure handling, a fail-fast appeal address and all four notice kinds ready for plans 03 and 04.**

## Performance

- **Duration:** 31 min
- **Started:** 2026-12-13T15:45:47Z
- **Completed:** 2026-12-13T16:16:35Z
- **Tasks:** 3
- **Files modified:** 16

## Accomplishments
- Warn tracer end to end: `AdminModerationActions.warn` publishes `ModerationNoticeEvent` inside the transaction; `ModerationNoticeListener` (`@Async` + `AFTER_COMMIT`) emails the user a fixed-subject, HTML-escaped notice quoting the warning id and the appeal address.
- Push channel: `PushNotificationService.notifyModerationNotice` skips the restricted-account gate so suspended and banned users still learn why, while `notifyMatch` and `notifyMessage` suppression is proven unchanged; the push body carries the reason label and appeal address, never the free text.
- Failure isolation and secrecy proven by tests: email, push or both failing leave the 200 response and the warning and audit rows; the send is observed after commit from a second connection; 400, 404 and 401 send nothing; a real report against the user leaks nothing into any channel.
- `app.moderation.appeal-email` (`MODERATION_APPEAL_EMAIL`) fails startup when blank, malformed or absent, with messages that never echo the value; documented in `docs/CONFIGURATION.md` and `.env.example`.

## Task Commits

1. **Task 1: Tracer - warn sends the user an escaped email after commit** - `3a073ae` (feat)
2. **Task 2: Expansion - push channel without the restricted-user gate** - `ad37eb6` (feat)
3. **Task 3: Expansion - failure isolation, after-commit proof, renderer and property tests, config docs** - `24c0858` (test)

**Plan metadata:** committed with this SUMMARY (docs: complete plan)

## Files Created/Modified
- `src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeEvents.kt` - `NoticeKind`, event, exhaustive reason labels
- `src/main/kotlin/com/catspell/api/moderation/event/ModerationNoticeListener.kt` - async after-commit email and push delivery, kind-only logs
- `src/main/kotlin/com/catspell/api/moderation/service/ModerationAppealContact.kt` - fail-fast appeal address component
- `src/main/kotlin/com/catspell/api/email/service/ModerationNoticeEmailRenderer.kt` - escaped notice email, shared fixed subjects
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt` - publishes the WARNING notice after the audit row
- `src/main/kotlin/com/catspell/api/push/service/PushNotificationService.kt` - `notifyModerationNotice` without the gate
- `src/main/resources/application.yml`, `src/test/resources/application.yml`, `.env.example`, `docs/CONFIGURATION.md` - config key, env var, notice documentation
- Tests: `ModerationNoticeTestConfig` (shared fixture), `ModerationNoticeEmailIntegrationTest` (1), `ModerationNoticePushIntegrationTest` (4), `ModerationNoticeFailureIntegrationTest` (6), `ModerationNoticeRendererTest` (7), `ModerationPropertiesStartupTest` (4)

## Decisions Made
- Bodies are assembled with `buildString` rather than `trimIndent()` raw strings: an interpolated multi-line admin reason defeats indentation stripping of a raw-string template. Behavior, escaping and content are as specified.
- Test mock beans are named `moderationNoticeEmailSender` and `moderationNoticePushSendService` (not `emailSender` or `pushSendService`) because Spring Boot disables bean definition overriding and `PushSendService` is itself a bean named `pushSendService`; `@Primary` makes them win by type.
- The HTML reason paragraph carries `white-space: pre-wrap` so a multi-line reason stays readable without converting text to markup.
- `ModerationNoticeEmailRenderer.subjectFor` is a public companion function reused as the push title so the wording lives in one place.

## Deviations from Plan

None - plan executed exactly as written (the `buildString` assembly and unique mock bean names above are implementation details inside the plan's stated behavior, not changes to it).

## Issues Encountered
None. Verification: all three task `<automated>` runs green; acceptance greps pass (0 report-identifier matches, 7 `htmlEscape`, 0 `e.message` in the listener, one `appeal-email` key in each yml, 2 `isRestricted` gate lines in `PushNotificationService`); `AdminDocsConsistencyTest` and `SanctionDocsConsistencyTest` pass after the docs edit; wave run `com.catspell.api.moderation.*` + `com.catspell.api.admin.*` + `com.catspell.api.push.*` finished BUILD SUCCESSFUL with 569 tests, 1 skipped (pre-existing), 0 failures, 0 errors; `build.gradle.kts` unchanged.

## User Setup Required
**Deployments must set `MODERATION_APPEAL_EMAIL`.** The application now refuses to start without a valid support address (no default in `application.yml`). `.env.example` carries a local value; set a real monitored mailbox in every shared environment. No USER-SETUP.md generated (no `user_setup` in the plan).

## Next Phase Readiness
- Plans 03 (suspend, ban) and 04 (photo removal) only need to publish `ModerationNoticeEvent` from their audited action wrapper after the audit row, with `NoticeKind.SUSPENSION` (set `endsAt`), `BAN` or `PHOTO_REMOVED` and the sanction or photo id as `referenceId`.
- Import `ModerationNoticeTestConfig` in their integration tests and call `clearMocks` on both mocks in `@BeforeEach`.
- Known limit by design: no retry, outbox or delivery status; a failed send is lost and only logged by kind.

## Self-Check: PASSED

All created files exist; commits 3a073ae, ad37eb6, 24c0858 are on the branch; all task acceptance criteria and plan-level verification passed.

---
*Phase: 21-admin-actions-user-notices*
*Completed: 2026-12-13*
