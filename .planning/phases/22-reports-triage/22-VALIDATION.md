---
phase: "22"
slug: "reports-triage"
# status lifecycle: draft (seeded by plan-phase) → validated (set by validate-phase §6)
status: draft
nyquist_compliant: false
wave_0_complete: false
created: "2026-12-15"
---

# Phase 22 — Validation Strategy

> Per-phase validation contract for feedback sampling during execution.

---

## Test Infrastructure

| Property | Value |
|----------|-------|
| **Framework** | JUnit 5 + Spring Boot test (`@SpringBootTest`, `@AutoConfigureMockMvc`) + Testcontainers (PostgreSQL/PostGIS, MinIO) + mockk |
| **Config file** | `src/test/resources/application.yml` (create-drop schema, Flyway disabled) |
| **Quick run command** | `./gradlew test --tests "com.catspell.api.moderation.triage.*"` |
| **Full suite command** | `./gradlew test` |
| **Estimated runtime** | ~300 seconds (full suite, container startup dominates) |

---

## Sampling Rate

- **After every task commit:** Run the single new test class touched (`./gradlew test --tests "<FQCN>"`)
- **After every plan wave:** Run `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"`
- **Before `/gsd-verify-work`:** Full suite must be green
- **Max feedback latency:** 300 seconds

---

## Per-Task Verification Map

Requirement-level map seeded from RESEARCH.md; the planner/executor refines it to task IDs.

| Task ID | Plan | Wave | Requirement | Threat Ref | Secure Behavior | Test Type | Automated Command | File Exists | Status |
|---------|------|------|-------------|------------|-----------------|-----------|-------------------|-------------|--------|
| 22-TBD | TBD | TBD | ADM-03 | — | Grouped list, status filter, keyset paging, legacy rows read OPEN | integration / migration | `./gradlew test --tests "com.catspell.api.moderation.triage.ReportGroupListIntegrationTest"` / `ReportsV30MigrationTest` | ❌ W0 | ⬜ pending |
| 22-TBD | TBD | TBD | RPT-02 | — | Claim is atomic (one winner of two), release/takeover rules, resolve needs claim by caller | integration / concurrency | `./gradlew test --tests "com.catspell.api.moderation.triage.ReportClaimRaceIntegrationTest"` | ❌ W0 | ⬜ pending |
| 22-TBD | TBD | TBD | RPT-03 | — | Dismiss/bulk all-or-nothing; reporter identity absent by default, reveal audited | integration | `./gradlew test --tests "com.catspell.api.moderation.triage.ReportBulkResolveIntegrationTest"` / `ReportReporterRevealIntegrationTest` | ❌ W0 | ⬜ pending |
| 22-TBD | TBD | TBD | ADM-07 | — | Photo report derives owner server-side, shares rate-limit bucket, 404 on non-ACTIVE/hidden | integration | `./gradlew test --tests "com.catspell.api.moderation.triage.PhotoReportEndpointIntegrationTest"` | ❌ W0 | ⬜ pending |
| 22-TBD | TBD | TBD | D-16 | — | Every new admin mutation writes one audit row and enforces `reason` | integration (existing, extended) | `./gradlew test --tests "com.catspell.api.admin.AdminAuditIntegrationTest"` | ✅ | ⬜ pending |
| 22-TBD | TBD | TBD | Docs | — | New routes in openapi + `ADMIN_ROUTES`; new audit actions in CONFIGURATION.md | unit | `./gradlew test --tests "com.catspell.api.admin.AdminDocsConsistencyTest"` | ✅ | ⬜ pending |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [ ] `src/test/kotlin/com/catspell/api/moderation/triage/ReportTriageTestSupport.kt` — JDBC seeding in every report state (supply `status` and all NOT NULL columns; create-drop schema has no defaults), photo/owner seeding, `race(...)` helper, two distinct admins
- [ ] `ReportsV30MigrationTest` — private DB, stepwise Flyway to V29 then latest, plus `validate` boot
- [ ] Spike test (first grouped-list test) proving native-query `Instant`/`UUID` binding and row-value keyset
- [ ] Extend `AdminAuditIntegrationTest.table()` and `AdminDocsConsistencyTest.ADMIN_ROUTES`
- [ ] Framework install: none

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
