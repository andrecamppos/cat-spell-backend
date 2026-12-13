---
phase: "21"
slug: admin-actions-user-notices
status: draft
nyquist_compliant: false
wave_0_complete: false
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
| SANC-01 | suspend/ban/lift require reason; append-only rows; immediate enforcement; lift idempotent; validation 400/404/401 | integration | `./gradlew test --tests "*AdminSanctionActionsIntegrationTest"` | ❌ W0 |
| SANC-07 | warn writes warning + audit row, access unchanged | integration | `./gradlew test --tests "*AdminWarnIntegrationTest"` | ❌ W0 |
| ADM-04 | photo removal: REMOVED, hidden everywhere, public keys 404, originals quarantined | integration (MinIO) | `./gradlew test --tests "*AdminPhotoRemovalIntegrationTest"` | ❌ W0 |
| ADM-04 | sweeper retry idempotent; owner delete of REMOVED 404 | integration | `./gradlew test --tests "*PhotoQuarantineSweeperIntegrationTest"` | ❌ W0 |
| PHOTO-04 | removed photo frees upload cap | integration | in AdminPhotoRemovalIntegrationTest | ❌ W0 |
| ADM-06 | email + push after warn/suspend/ban/removal; none on lift; no reporter identity | integration + unit | `./gradlew test --tests "*ModerationNotice*"` | ❌ W0 |
| NOTE-02 | failing email/push never rolls back; sent after commit | integration | same | ❌ W0 |
| cross | V29 migration on pristine DB | migration | `./gradlew test --tests "*ModerationV29MigrationTest"` | ❌ W0 |
| cross | startup fails when appeal-email blank | context | `./gradlew test --tests "*ModerationPropertiesStartupTest"` | ❌ W0 |
| cross | audit coverage table + docs route/action lists | existing, edited | `./gradlew test --tests "*AdminAuditIntegrationTest" --tests "*AdminDocsConsistencyTest"` | ✅ |

## Wave 0 Requirements

- [ ] Test classes listed above
- [ ] src/test/resources/application.yml: app.moderation.appeal-email, storage.s3.quarantine-bucket
- [ ] Helper to seed removable photos and read S3 object existence per bucket
- [ ] Mechanism to force a quarantine copy failure for the sweeper test
- [ ] Extend AdminAuditIntegrationTest.table() and AdminDocsConsistencyTest.ADMIN_ROUTES

## Manual-Only Verifications

All phase behaviors have automated verification.

## Validation Sign-Off

- [ ] All tasks have `<automated>` verify or Wave 0 dependencies
- [ ] Sampling continuity: no 3 consecutive tasks without automated verify
- [ ] Wave 0 covers all MISSING references
- [ ] No watch-mode flags
- [ ] `nyquist_compliant: true` set in frontmatter

**Approval:** pending
