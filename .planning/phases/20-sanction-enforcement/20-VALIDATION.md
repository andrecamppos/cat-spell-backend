---
phase: "20"
slug: "sanction-enforcement"
status: validated
nyquist_compliant: true
wave_0_complete: true
created: "2026-12-11"
---

# Phase 20 — Validation Strategy

> Per-phase validation contract for feedback sampling during execution.

---

## Test Infrastructure

| Property | Value |
|----------|-------|
| **Framework** | JUnit 5 + Spring Boot Test (MockMvc, `WebSocketStompClient`) + MockK + Awaitility + Testcontainers |
| **Config file** | `src/test/resources/application.yml` (Hibernate `create-drop`, Flyway disabled); `BaseIntegrationTest` truncates all public tables per test |
| **Quick run command** | `./gradlew test --tests "*AccountAccessGateTest"` |
| **Full suite command** | `./gradlew test` |
| **Estimated runtime** | ~600 seconds (full suite) |

---

## Sampling Rate

- **After every task commit:** Run the task's own test class via `./gradlew test --tests "<Class>"`
- **After every plan wave:** Run `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.chat.*" --tests "com.catspell.api.auth.*" --tests "com.catspell.api.discovery.*" --tests "com.catspell.api.push.*" --tests "com.catspell.api.match.*"`
- **Before `/gsd-verify-work`:** Full suite must be green
- **Max feedback latency:** 120 seconds (per task)

---

## Per-Task Verification Map

| Task ID | Plan | Wave | Requirement | Threat Ref | Secure Behavior | Test Type | Automated Command | File Exists | Status |
|---------|------|------|-------------|------------|-----------------|-----------|-------------------|-------------|--------|
| 20-01-01 | 01 | 1 | SANC-05, SANC-06 | T-20-01..05 | V27 applies on a Flyway-built private DB; entities validate; strict ends_at boundary; no cascade on user_id | migration | `./gradlew test --tests "*UserSanctionMigrationTest"` | ✅ | ✅ green |
| 20-01-02 | 01 | 1 | SANC-06 | T-20-01..05 | Denylist stores only the SHA-256 of the normalized email; insert-if-absent; survives user deletion | unit + migration | `./gradlew test --tests "*BannedEmailServiceTest" --tests "*UserSanctionMigrationTest"` | ✅ | ✅ green |
| 20-01-03 | 01 | 1 | SANC-04 | T-20-01..05 | Shared fixtures work against an unsanctioned baseline (controls visible) | integration | `./gradlew test --tests "*SanctionFixturesBaselineIntegrationTest"` | ✅ | ✅ green |
| 20-02-01 | 02 | 2 | SANC-02, SANC-03 | T-20-06..12 | Suspend persists, revokes refresh tokens, gate evicted after commit on the same JVM | integration | `./gradlew test --tests "*SanctionServiceIntegrationTest"` | ✅ | ✅ green |
| 20-02-02 | 02 | 2 | SANC-05, SANC-06 | T-20-06..12 | Ban ends matches (BAN), denies the email; lift releases; idempotent; suspension leaves matches dormant | integration | `./gradlew test --tests "*SanctionServiceIntegrationTest"` | ✅ | ✅ green |
| 20-02-03 | 02 | 2 | SANC-02, SANC-04 | T-20-06..12 | Strongest-restriction ordering, strict expiry boundary, empty-set short-circuit, no bean cycle | unit | `./gradlew test --tests "*AccountAccessGateTest" --tests "*InteractionPolicyTest"` | ✅ | ✅ green |
| 20-03-01 | 03 | 3 | SANC-02 | T-20-13..20 | Login 403 ACCOUNT_SUSPENDED/BANNED with reason code and end date after the password check | integration | `./gradlew test --tests "*SanctionAuthEnforcementIntegrationTest"` | ✅ | ✅ green |
| 20-03-02 | 03 | 3 | SANC-02, SANC-06 | T-20-13..20 | Refresh 403 before reuse branch; banned email (normalized forms) cannot register; confirm-email-change denies new address | integration | `./gradlew test --tests "*SanctionAuthEnforcementIntegrationTest" --tests "*RefreshTokenIntegrationTest"` | ✅ | ✅ green |
| 20-03-03 | 03 | 3 | SANC-03 | T-20-13..20 | Issued access token gets 403 on user routes; body parity with login 403 | integration | `./gradlew test --tests "*SanctionAccessTokenIntegrationTest"` | ✅ | ✅ green |
| 20-04-01 | 04 | 3 | SANC-03 | T-20-21..26 | Failing-first forced STOMP close works for suspend, ban, multiple sessions | integration | `./gradlew test --tests "*StompForcedCloseIntegrationTest" --tests "*PresenceRegistryTest"` | ✅ | ✅ green |
| 20-04-02 | 04 | 3 | SANC-03 | T-20-21..26 | STOMP CONNECT/SEND/SUBSCRIBE dropped and session closed with the close bypassed | integration | `./gradlew test --tests "*StompSanctionEnforcementIntegrationTest" --tests "*ChatIntegrationTest"` | ✅ | ✅ green |
| 20-05-01 | 05 | 3 | SANC-04 | T-20-27..31 | Feed SQL twin in both UNION branches matches the gate (8 targets), strict boundary, empty, pagination | integration | `./gradlew test --tests "*FeedSanctionPredicateIntegrationTest"` | ✅ | ✅ green |
| 20-05-02 | 05 | 3 | SANC-04 | T-20-27..31 | Profile and swipe pretend-not-exist 404s; guard before duplicate swipe | integration | `./gradlew test --tests "*SanctionDiscoveryEnforcementIntegrationTest"` | ✅ | ✅ green |
| 20-06-01 | 06 | 3 | SANC-04 | T-20-32..37 | Chat send/history/list and reconnect redelivery skip restricted peers; order preserved | integration + unit | `./gradlew test --tests "*SanctionChatMatchEnforcementIntegrationTest" --tests "*ChatServiceDeliverUnreadTest"` | ✅ | ✅ green |
| 20-06-02 | 06 | 3 | SANC-04, SANC-05 | T-20-32..37 | Match list and unmatch guard; suspension matches return intact; ban matches stay ended after lift | integration + unit | `./gradlew test --tests "*SanctionChatMatchEnforcementIntegrationTest" --tests "*MatchServiceTest"` | ✅ | ✅ green |
| 20-07-01 | 07 | 3 | SANC-04 | T-20-38..41 | Message push skipped for restricted recipient or sender; device token kept | unit + integration | `./gradlew test --tests "*PushNotificationServiceTest" --tests "*PushSanctionSuppressionIntegrationTest"` | ✅ | ✅ green |
| 20-07-02 | 07 | 3 | SANC-04 | T-20-38..41 | Match push skipped, async pipeline, token retention across suspend/ban/lift, resume | integration | `./gradlew test --tests "*PushSanctionSuppressionIntegrationTest" --tests "*PushTriggerIntegrationTest"` | ✅ | ✅ green |
| 20-08-01 | 08 | 4 | SANC-04, SANC-05 | T-20-42..46 | Visibility matrix across every surface for suspension and ban; no sanction hint to other users | integration | `./gradlew test --tests "*SanctionVisibilityMatrixIntegrationTest"` | ✅ | ✅ green |
| 20-08-02 | 08 | 4 | SANC-02, SANC-03, SANC-05, SANC-06 | T-20-42..46 | Discovery-driven route sweep 403 for sanctioned token; lifecycle and denylist semantics | integration | `./gradlew test --tests "*SanctionRouteSweepIntegrationTest" --tests "*SanctionMatchSemanticsIntegrationTest"` | ✅ | ✅ green |
| 20-09-01 | 09 | 5 | SANC-03 | T-20-47..49 | SANCTION_ placeholders documented; Account Sanctions section | docs (plain JUnit) | `./gradlew test --tests "*SanctionDocsConsistencyTest"` | ✅ | ✅ green |
| 20-09-02 | 09 | 5 | SANC-02, SANC-04, SANC-06 | T-20-47..49 | 403 contract and per-surface behavior in API.md and openapi.yaml; phase gate full suite | docs + full suite | `./gradlew test --tests "*SanctionDocsConsistencyTest" --tests "*AdminDocsConsistencyTest"` | ✅ | ✅ green |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [x] `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionTestSupport.kt` — shared fixtures and `sanction(...)` helper
- [x] STOMP helper (connect, send, subscribe, closed-check via Awaitility)
- [x] Failing-first STOMP test proving the forced close works end to end
- [x] `UserSanctionMigrationTest` on a private database (copy `AdminAuditMigrationTest` setup)
- [x] No TRUNCATE-blocking trigger on new tables

---

## Manual-Only Verifications

All phase behaviors have automated verification.

---

## Validation Sign-Off

- [x] All tasks have `<automated>` verify or Wave 0 dependencies
- [x] Sampling continuity: no 3 consecutive tasks without automated verify
- [x] Wave 0 covers all MISSING references
- [x] No watch-mode flags
- [x] Feedback latency < 120s
- [x] `nyquist_compliant: true` set in frontmatter

**Approval:** validated 2026-12-12

## Validation Audit 2026-12-12

| Metric | Count |
|---|---|
| Gaps found | 0 |
| Resolved | 0 |
| Escalated | 0 |
