---
phase: "21"
slug: admin-actions-user-notices
status: validated
nyquist_compliant: true
wave_0_complete: true
created: "2026-12-13"
---

# Phase 21 — Validation Strategy

> Per-phase validation contract for feedback sampling during execution. Source: 21-RESEARCH.md § Validation Architecture.

## Test Infrastructure

| Property | Value |
|----------|-------|
| **Framework** | JUnit 5 + Spring Boot Test + MockMvc + MockK + Awaitility, Testcontainers (Postgres/PostGIS + MinIO) |
| **Config file** | src/test/resources/application.yml (shadows main), BaseIntegrationTest.kt |
| **Quick run command** | `./gradlew test --tests "<touched test class>"` |
| **Full suite command** | `./gradlew test` |
| **Estimated runtime** | ~600 seconds (full), ~60 seconds (targeted) |

## Sampling Rate

- **After every task commit:** targeted `--tests` class for the touched area
- **After every plan wave:** `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*" --tests "com.catspell.api.push.*"`
- **Before `/gsd-verify-work`:** full `./gradlew test` green
- **Max feedback latency:** 120 seconds (targeted)

## Per-Task Verification Map

| Req | Behavior | Test Type | Automated Command | File Exists |
|-----|----------|-----------|-------------------|-------------|
| SANC-01 | suspend/ban/lift require reason; append-only rows; immediate enforcement; lift idempotent; validation 400/404/401 | integration | `./gradlew test --tests "*AdminSanctionActionsIntegrationTest"` | ✅ green |
| SANC-07 | warn writes warning + audit row, access unchanged | integration | `./gradlew test --tests "*AdminWarnIntegrationTest"` | ✅ green |
| ADM-04 | photo removal: REMOVED, hidden everywhere, public keys 404, originals quarantined | integration (MinIO) | `./gradlew test --tests "*AdminPhotoRemovalIntegrationTest"` | ✅ green |
| ADM-04 | sweeper retry idempotent; owner delete of REMOVED 404 | integration | `./gradlew test --tests "*PhotoQuarantineSweeperIntegrationTest" --tests "*PhotoRemovalOwnerRulesIntegrationTest" --tests "*AdminPhotoVisibilityIntegrationTest"` | ✅ green |
| PHOTO-04 | removed photo frees upload cap | integration | `./gradlew test --tests "*PhotoRemovalOwnerRulesIntegrationTest"` | ✅ green |
| ADM-06 | email + push after warn/suspend/ban/removal; none on lift; no reporter identity | integration + unit | `./gradlew test --tests "*ModerationNotice*"` | ✅ green |
| NOTE-02 | failing email/push never rolls back; sent after commit | integration | same | ✅ green |
| cross | V29 migration on pristine DB | migration | `./gradlew test --tests "*ModerationV29MigrationTest"` | ✅ green |
| cross | startup fails when appeal-email blank | context | `./gradlew test --tests "*ModerationPropertiesStartupTest"` | ✅ green |
| cross | audit coverage table + docs route/action lists | existing, edited | `./gradlew test --tests "*AdminAuditIntegrationTest" --tests "*AdminDocsConsistencyTest"` | ✅ green |

## Wave 0 Requirements

- [x] Test classes listed above
- [x] src/test/resources/application.yml: app.moderation.appeal-email, storage.s3.quarantine-bucket
- [x] Helper to seed removable photos and read S3 object existence per bucket
- [x] Mechanism to force a quarantine copy failure for the sweeper test
- [x] Extend AdminAuditIntegrationTest.table() and AdminDocsConsistencyTest.ADMIN_ROUTES

## Manual-Only Verifications

All phase behaviors have automated verification.

## Validation Sign-Off

- [x] All tasks have `<automated>` verify or Wave 0 dependencies
- [x] Sampling continuity: no 3 consecutive tasks without automated verify
- [x] Wave 0 covers all MISSING references
- [x] No watch-mode flags
- [x] `nyquist_compliant: true` set in frontmatter

**Approval:** validated 2026-12-13

## Validation Audit 2026-12-13

| Metric | Count |
|---|---|
| Gaps found | 0 |
| Resolved | 0 |
| Escalated | 0 |
