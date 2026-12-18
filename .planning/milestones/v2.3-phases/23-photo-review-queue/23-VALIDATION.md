---
phase: "23"
slug: "photo-review-queue"
# status lifecycle: draft (seeded by plan-phase) → validated (set by validate-phase §6)
status: validated
nyquist_compliant: true
wave_0_complete: true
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
| 23-02-03 | 23-02 | 1 | PHOTO-02 (D-03) | — | V31 backfills all rows APPROVED; CHECKs and partial indexes exist | upgrade | `./gradlew test --tests "*PhotoReviewV31UpgradeTest"` | ✅ | ✅ green |
| 23-02-01 | 23-02 | 1 | ADM-02 (D-01) | — | Flyway + `ddl-auto=validate` accepts new entity fields | integration | `./gradlew test --tests "*PhotoReviewV31MigrationTest"` | ✅ | ✅ green |
| 23-02-01 | 23-02 | 1 | ADM-02 (D-02, SC1) | — | Confirm sets ACTIVE + PENDING_REVIEW; unconfirmed uploads never queued | integration | `./gradlew test --tests "*PhotoReviewEntryIntegrationTest"` | ✅ | ✅ green |
| 23-03-01 | 23-03 | 2 | ADM-02 (D-04..D-07, SC2) | — | Reported first, FIFO; keyset exact-once; no reporter fields; 401 without admin | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` | ✅ | ✅ green |
| 23-04-01 | 23-04 | 3 | PHOTO-02 (D-08, D-10, SC3) | — | Approve idempotent, audited in-tx, 409 on REMOVED, reports untouched | integration | `./gradlew test --tests "*PhotoReviewApproveIntegrationTest"` | ✅ | ✅ green |
| 23-03-02 | 23-03 | 2 | ADM-02 (D-09, SC4) | — | Phase 21 remove drops photo from queue | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` | ✅ | ✅ green |
| 23-05-01 | 23-05 | 4 | ADM-02 (D-11, D-12, SC2) | — | Cached gauges equal queue contents; failure keeps last value | integration | `./gradlew test --tests "*PhotoReviewQueueDepthIntegrationTest"` | ✅ | ✅ green |
| 23-01-01 | 23-01 | 1 | ADM-02 (D-13) | T-23 metrics exposure | Metric readable only with admin token; health anon 200; info anon 401 | integration | `./gradlew test --tests "*PhotoReviewMetricsSecurityIntegrationTest"` | ✅ | ✅ green |
| 23-01..05 | 23-01..05 | 1-4 | Docs | — | Routes, openapi, audit enum, env var documented | plain JUnit | `./gradlew test --tests "com.catspell.api.admin.AdminDocsConsistencyTest"` | ✅ | ✅ green |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [x] Spike: autowire `MeterRegistry` in a `@SpringBootTest` and hit `/actuator/metrics` via MockMvc with `metrics` exposed (resolves research assumption A2)
- [x] `PhotoReviewV31UpgradeTest`, `PhotoReviewV31MigrationTest` (mirror `ReportsV30UpgradeTest` / `ReportsV30MigrationTest`)
- [x] `ModerationTestSupport.seed*`: optional `reviewStatus` and reviewer params, defaults keep existing callers compiling
- [x] Photo-report seeding via `ReportTriageTestSupport.seedReport(... photoType, photoId)`
- [x] `AdminDocsConsistencyTest.ADMIN_ROUTES`, `docs/openapi.yaml`, `docs/CONFIGURATION.md` edited together with the controller
- [x] Test yml: `include: health,metrics` and `86400000` for the new refresh keys

---

## Manual-Only Verifications

All phase behaviors have automated verification.

---

## Validation Sign-Off

- [x] All tasks have `<automated>` verify or Wave 0 dependencies
- [x] Sampling continuity: no 3 consecutive tasks without automated verify
- [x] Wave 0 covers all MISSING references
- [x] No watch-mode flags
- [x] Feedback latency < 300s
- [x] `nyquist_compliant: true` set in frontmatter

**Approval:** validated 2026-12-16. All 8 mapped test classes pass (69 tests); the full suite is green when run as two fresh-JVM invocations (60 classes / 382 tests, then 117 classes / 929 tests). A single `./gradlew test` JVM runs out of heap across all 172 classes, so the full-suite command and its ~300 s estimate above are not accurate for this repo; the quick command runs in under 3 minutes.

## Validation Audit 2026-12-16

| Metric | Count |
|---|---|
| Gaps found | 0 |
| Resolved | 0 |
| Escalated | 0 |
