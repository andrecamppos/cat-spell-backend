---
phase: "23"
slug: "photo-review-queue"
# status lifecycle: draft (seeded by plan-phase) → validated (set by validate-phase §6)
status: draft
nyquist_compliant: false
wave_0_complete: false
created: "2026-12-16"
---

# Phase 23 — Validation Strategy

> Per-phase validation contract for feedback sampling during execution.

---

## Test Infrastructure

| Property | Value |
|----------|-------|
| **Framework** | JUnit 5 (`spring-boot-starter-test`, `spring-boot-starter-webmvc-test`), MockK, Awaitility, Testcontainers (PostGIS 16, MinIO) |
| **Config file** | `src/test/resources/application.yml` (create-drop, Flyway off) |
| **Quick run command** | `./gradlew test --tests "*PhotoReview*"` |
| **Full suite command** | `./gradlew test` |
| **Estimated runtime** | ~300 seconds (full suite) |

---

## Sampling Rate

- **After every task commit:** Run `./gradlew test --tests "*PhotoReview*"`
- **After every plan wave:** Run `./gradlew test --tests "com.catspell.api.admin.*" --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.profile.*" --tests "com.catspell.api.cat.*" --tests "com.catspell.api.common.*"`
- **Before `/gsd-verify-work`:** `./gradlew test` fully green
- **Max feedback latency:** 300 seconds

---

## Per-Task Verification Map

| Task ID | Plan | Wave | Requirement | Threat Ref | Secure Behavior | Test Type | Automated Command | File Exists | Status |
|---------|------|------|-------------|------------|-----------------|-----------|-------------------|-------------|--------|
| 23-XX-XX | TBD | TBD | PHOTO-02 (D-03) | — | V31 backfills all rows APPROVED; CHECKs and partial indexes exist | upgrade | `./gradlew test --tests "*PhotoReviewV31UpgradeTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-01) | — | Flyway + `ddl-auto=validate` accepts new entity fields | integration | `./gradlew test --tests "*PhotoReviewV31MigrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-02, SC1) | — | Confirm sets ACTIVE + PENDING_REVIEW; unconfirmed uploads never queued | integration | `./gradlew test --tests "*PhotoReviewEntryIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-04..D-07, SC2) | — | Reported first, FIFO; keyset exact-once; no reporter fields; 401 without admin | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | PHOTO-02 (D-08, D-10, SC3) | — | Approve idempotent, audited in-tx, 409 on REMOVED, reports untouched | integration | `./gradlew test --tests "*PhotoReviewApproveIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-09, SC4) | — | Phase 21 remove drops photo from queue | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-11, D-12, SC2) | — | Cached gauges equal queue contents; failure keeps last value | integration | `./gradlew test --tests "*PhotoReviewQueueDepthIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | ADM-02 (D-13) | T-23 metrics exposure | Metric readable only with admin token; health anon 200; info anon 401 | integration | `./gradlew test --tests "*PhotoReviewMetricsSecurityIntegrationTest"` | ❌ W0 | ⬜ pending |
| 23-XX-XX | TBD | TBD | Docs | — | Routes, openapi, audit enum, env var documented | plain JUnit | `./gradlew test --tests "com.catspell.api.admin.AdminDocsConsistencyTest"` | ✅ (edit) | ⬜ pending |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [ ] Spike: autowire `MeterRegistry` in a `@SpringBootTest` and hit `/actuator/metrics` via MockMvc with `metrics` exposed (resolves research assumption A2)
- [ ] `PhotoReviewV31UpgradeTest`, `PhotoReviewV31MigrationTest` (mirror `ReportsV30UpgradeTest` / `ReportsV30MigrationTest`)
- [ ] `ModerationTestSupport.seed*`: optional `reviewStatus` and reviewer params, defaults keep existing callers compiling
- [ ] Photo-report seeding via `ReportTriageTestSupport.seedReport(... photoType, photoId)`
- [ ] `AdminDocsConsistencyTest.ADMIN_ROUTES`, `docs/openapi.yaml`, `docs/CONFIGURATION.md` edited together with the controller
- [ ] Test yml: `include: health,metrics` and `86400000` for the new refresh keys

---

## Manual-Only Verifications

All phase behaviors have automated verification.

---

## Validation Sign-Off

- [ ] All tasks have `<automated>` verify or Wave 0 dependencies
- [ ] Sampling continuity: no 3 consecutive tasks without automated verify
- [ ] Wave 0 covers all MISSING references
- [ ] No watch-mode flags
- [ ] Feedback latency < 300s
- [ ] `nyquist_compliant: true` set in frontmatter

**Approval:** pending
