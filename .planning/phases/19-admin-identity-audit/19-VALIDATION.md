---
phase: "19"
slug: "admin-identity-audit"
# status lifecycle: draft (seeded by plan-phase) → validated (set by validate-phase §6)
status: validated
nyquist_compliant: true
wave_0_complete: true
created: "2026-12-10"
---

# Phase 19 — Validation Strategy

> Per-phase validation contract for feedback sampling during execution.

---

## Test Infrastructure

| Property | Value |
|----------|-------|
| **Framework** | JUnit 5 + spring-boot-starter-webmvc-test (MockMvc), spring-security-test, MockK, Testcontainers (Postgres/PostGIS) |
| **Config file** | `src/test/resources/application.yml` (Hibernate create-drop, Flyway disabled; Flyway-enabled tests override via `@TestPropertySource`) |
| **Quick run command** | `./gradlew test --tests "com.catspell.api.admin.*"` |
| **Full suite command** | `./gradlew test` |
| **Estimated runtime** | ~300 seconds (Podman machine must be running) |

---

## Sampling Rate

- **After every task commit:** Run the targeted `--tests` class(es) for the files touched
- **After every plan wave:** Run `./gradlew test --tests "com.catspell.api.admin.*" --tests "com.catspell.api.invite.*" --tests "com.catspell.api.waitlist.*" --tests "com.catspell.api.common.*"`
- **Before `/gsd-verify-work`:** Full suite must be green
- **Max feedback latency:** 300 seconds

---

## Per-Task Verification Map

Task IDs are assigned by the planner; rows map requirement → test class (from 19-RESEARCH.md § Validation Architecture).

| Task ID | Plan | Wave | Requirement | Threat Ref | Secure Behavior | Test Type | Automated Command | File Exists | Status |
|---------|------|------|-------------|------------|-----------------|-----------|-------------------|-------------|--------|
| 19-XX-XX | — | — | ADM-10 | — | RFC 6238 vectors, ±1 window | unit | `./gradlew test --tests "*TotpServiceTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-10 | — | AES-GCM round trip, tamper rejected | unit | `./gradlew test --tests "*TotpSecretCipherTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-10 | — | password alone / wrong / replayed / concurrent code → no session | integration | `./gradlew test --tests "*AdminLoginIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-10 | — | TOTP enrollment at first login | integration | `./gradlew test --tests "*AdminTotpEnrollmentIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-01 | — | app JWT rejected on admin routes and vice versa; challenge token not an access token | integration | `./gradlew test --tests "*AdminTokenIsolationIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-01 | — | weak/identical admin keys fail startup | unit | `./gradlew test --tests "*AdminPropertiesStartupTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-08 | — | idempotent bootstrap; env TOTP reset once per request id | integration | `./gradlew test --tests "*AdminBootstrapIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-08 | — | 5 failures/15 min lock 30 min; auto-unlock; generic 401 | integration | `./gradlew test --tests "*AdminLockoutIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-08 | — | strict per-IP admin-auth 429; OPTIONS exempt | integration | `./gradlew test --tests "*AdminRateLimitIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-09 | — | 15-min access, refresh rotation, reuse revokes, 8h cap, disable → next request 401 | integration | `./gradlew test --tests "*AdminSessionIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-09 | — | cannot disable self / last active admin (concurrent) | integration | `./gradlew test --tests "*AdminAccountLifecycleIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-11 | — | invite/waitlist work with admin JWT; X-Admin-Token rejected everywhere | integration | `./gradlew test --tests "*InviteAdminEndpointIntegrationTest" --tests "*WaitlistAdminIntegrationTest" --tests "*WaitlistConvertIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-12 | — | one audit row per login/mutation in same tx; missing reason → 400, no row | integration | `./gradlew test --tests "*AdminAuditIntegrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-12 | — | trigger rejects UPDATE/DELETE/TRUNCATE on real V26 | integration | `./gradlew test --tests "*AdminAuditMigrationTest"` | ✅ | ✅ green |
| 19-XX-XX | — | — | ADM-13 | — | filters, keyset paging, size clamp, cursor tamper → 400 | integration | `./gradlew test --tests "*AdminAuditListIntegrationTest"` | ✅ | ✅ green |

*Status: ⬜ pending · ✅ green · ❌ red · ⚠️ flaky*

---

## Wave 0 Requirements

- [x] `src/test/kotlin/com/catspell/api/admin/AdminTestSupport.kt` — insert admin/session, mint admin access token (replaces `TestAdminToken.kt`)
- [x] `src/test/resources/application.yml` — add `app.admin.*` test secrets, remove `app.invite.admin-token`
- [x] Mutable `Clock` test bean for lockout / 8h cap / TOTP step
- [x] RFC 6238 vector fixtures
- [x] `AdminAuditMigrationTest` modeled on `WaitlistMigrationTest` (private database, Flyway enabled)
- [x] `implementation("commons-codec:commons-codec")` in `build.gradle.kts`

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

**Approval:** validated 2026-12-11

## Validation Audit 2026-12-11

| Metric | Count |
|---|---|
| Gaps found | 0 |
| Resolved | 0 |
| Escalated | 0 |
