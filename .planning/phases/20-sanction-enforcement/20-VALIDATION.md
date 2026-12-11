---
phase: "20"
slug: "sanction-enforcement"
status: draft
nyquist_compliant: false
wave_0_complete: false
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
| 20-XX-XX | — | — | SANC-02 | — | Login/refresh 403 ACCOUNT_SUSPENDED/BANNED; refresh tokens revoked at sanction time | integration | `./gradlew test --tests "*SanctionAuthEnforcementIntegrationTest"` | ❌ W0 | ⬜ pending |
| 20-XX-XX | — | — | SANC-03 | — | Issued access token 403 on every user route; gate evicted on commit; STOMP SEND/SUBSCRIBE dropped and session closed | integration | `./gradlew test --tests "*SanctionRouteSweepIntegrationTest" --tests "*StompSanctionEnforcementIntegrationTest"` | ❌ W0 | ⬜ pending |
| 20-XX-XX | — | — | SANC-04 | — | Sanctioned user hidden everywhere with pretend-not-exist 404; no pushes | integration | `./gradlew test --tests "*SanctionVisibilityMatrixIntegrationTest" --tests "*FeedSanctionPredicateIntegrationTest" --tests "*PushSanctionSuppressionTest"` | ❌ W0 | ⬜ pending |
| 20-XX-XX | — | — | SANC-05 | — | Ban ends matches (BAN); suspension keeps dormant and restores | integration | `./gradlew test --tests "*SanctionMatchSemanticsIntegrationTest"` | ❌ W0 | ⬜ pending |
| 20-XX-XX | — | — | SANC-06 | — | Banned email (normalized forms) cannot register; denylist survives user deletion | integration | `./gradlew test --tests "*SanctionAuthEnforcementIntegrationTest"` | ❌ W0 | ⬜ pending |
| 20-XX-XX | — | — | V27 | — | Flyway DDL validates on a private DB | migration | `./gradlew test --tests "*UserSanctionMigrationTest"` | ❌ W0 | ⬜ pending |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [ ] `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionTestSupport.kt` — shared fixtures and `sanction(...)` helper
- [ ] STOMP helper (connect, send, subscribe, closed-check via Awaitility)
- [ ] Failing-first STOMP test proving the forced close works end to end
- [ ] `UserSanctionMigrationTest` on a private database (copy `AdminAuditMigrationTest` setup)
- [ ] No TRUNCATE-blocking trigger on new tables

---

## Manual-Only Verifications

All phase behaviors have automated verification.

---

## Validation Sign-Off

- [ ] All tasks have `<automated>` verify or Wave 0 dependencies
- [ ] Sampling continuity: no 3 consecutive tasks without automated verify
- [ ] Wave 0 covers all MISSING references
- [ ] No watch-mode flags
- [ ] Feedback latency < 120s
- [ ] `nyquist_compliant: true` set in frontmatter

**Approval:** pending
