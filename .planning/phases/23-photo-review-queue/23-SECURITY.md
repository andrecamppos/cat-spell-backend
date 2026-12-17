---
phase: "23"
slug: "photo-review-queue"
status: verified
threats_open: 0
asvs_level: 1
created: "2026-12-16"
---

# Phase 23 — Security

> Per-phase security contract: threat register, accepted risks, and audit trail.

---

## Trust Boundaries

| Boundary | Description | Data Crossing |
|----------|-------------|---------------|
| anonymous/user client → /actuator/metrics | Only the admin chain may read meters | Moderation backlog sizes |
| operator JWT → user JwtAuthenticationFilter | Operator token judged only by admin chain | Bearer tokens |
| config → actuator exposure list | Include list is exactly `health,metrics` | Endpoint availability |
| owner client → PhotoService / CatPhotoService | Owners cannot choose review state | Upload confirm |
| V31 migration → production rows | Backfill must be APPROVED | Photo rows |
| admin client → review-queue / approve routes | Query params, path vars, optional reason are untrusted | Queue rows, free-text reason |
| app → PostgreSQL | Constant native SQL, bound parameters | Photo and report rows |
| scheduled job → PostgreSQL | Periodic grouped read | Counts |

---

## Threat Register

| Threat ID | Category | Component | Severity | Disposition | Mitigation | Status |
|-----------|----------|-----------|----------|-------------|------------|--------|
| T-23-01 | Information disclosure | /actuator/metrics | high | mitigate | Order-1 admin chain `hasRole("ADMIN")` (AdminSecurityConfig.kt:39,46); 401 tests in PhotoReviewMetricsSecurityIntegrationTest | closed |
| T-23-02 | Information disclosure | exposure include list | high | mitigate | `health,metrics` in main and test application.yml; /actuator/env test | closed |
| T-23-03 | Spoofing | user JwtAuthenticationFilter vs operator token | medium | mitigate | `shouldNotFilter` skips metrics paths (JwtAuthenticationFilter.kt:50-51); garbage-Bearer 401 test | closed |
| T-23-04 | Information disclosure | meters readable by any admin | low | accept | See Accepted Risks Log | closed |
| T-23-05 | Tampering | V31 backfill | high | mitigate | Constant default APPROVED, no data UPDATE; PhotoReviewV31UpgradeTest | closed |
| T-23-06 | Tampering | owner-controlled review state | high | mitigate | Only confirmUpload writes PENDING_REVIEW; no DTO field; CHECK constraints; entry test | closed |
| T-23-07 | Elevation of privilege | review state leaking into visibility | medium | mitigate | Readers filter on status only; entry test | closed |
| T-23-08 | Denial of service | ALTER TABLE lock time | low | accept | See Accepted Risks Log | closed |
| T-23-09 | Tampering | SQL from photoType/cursor | high | mitigate | Constant SQL by closed scope, bound params, exact parse, fixed-message 400 tests | closed |
| T-23-10 | Information disclosure | reporter identity | high | mitigate | No reporter column in SQL or DTOs; body test | closed |
| T-23-11 | Information disclosure | unauthenticated queue read | high | mitigate | Route under /api/admin/**; 401 tests | closed |
| T-23-12 | Denial of service | unbounded page size | medium | mitigate | `coerceIn(1,200)`, size+1 paging, ADMIN_API bucket; limit tests | closed |
| T-23-13 | Tampering | cursor forging | low | accept | See Accepted Risks Log | closed |
| T-23-14 | Elevation of privilege | approve without admin session | high | mitigate | Admin chain; actor from principal; 401 tests | closed |
| T-23-15 | Repudiation | approval without audit | high | mitigate | @Transactional + MANDATORY audit propagation; one PHOTO_APPROVED row tests | closed |
| T-23-16 | Tampering | approving REMOVED/non-ACTIVE | high | mitigate | 409 checks before write; unchanged-row tests | closed |
| T-23-17 | Tampering | concurrent approve/remove | medium | mitigate | PESSIMISTIC_WRITE `findByIdForUpdate`; race tests | closed |
| T-23-18 | Information disclosure | free-text reason | medium | mitigate | Size(max=1000), stored only in audit row, not logged or returned | closed |
| T-23-19 | Tampering | approve altering reports | medium | mitigate | No report dependency; before/after report test | closed |
| T-23-20 | Information disclosure | depth metric to non-admins | high | mitigate | Admin chain; 401/200 tests on metric path | closed |
| T-23-21 | Denial of service | scrapes hitting DB | medium | mitigate | Gauges read atomics only; 30s scheduled refresh; unit test | closed |
| T-23-22 | Information disclosure | identifying/high-cardinality tags | medium | mitigate | Only `type` and `reported` tags; four-meter test | closed |
| T-23-23 | Denial of service | refresh failure | low | mitigate | Catch, keep last values, fixed log; unit test | closed |
| T-23-24 | Tampering | exporter dependency | high | mitigate | No build-file change; build-file guard test | closed |
| T-23-SC | Tampering | package installs | high | mitigate | No dependency manifest changed on the branch | closed |

*Status: open · closed · open — below high threshold (non-blocking)*

---

## Accepted Risks Log

| Risk ID | Threat Ref | Rationale | Accepted By | Date |
|---------|------------|-----------|-------------|------|
| AR-23-01 | T-23-04 | Meters are operator-only, low-cardinality tags, no personal data; same stance as audit list reads | plan 23-01 | 2026-12-16 |
| AR-23-02 | T-23-08 | Constant NOT NULL default is metadata-only on PostgreSQL 16; noted in V31 comment for the deploy window | plan 23-02 | 2026-12-16 |
| AR-23-03 | T-23-13 | Cursor only repositions inside an admin-only list; non-canonical cursors rejected; live-count drift documented in KDoc | plan 23-03 | 2026-12-16 |

*Informational (not a registered threat): `/actuator/metrics` is not in the ADMIN_API rate-limit bucket (RateLimitFilter registers `/api/admin/*` only). It remains admin-JWT-only.*

---

## Security Audit Trail

| Audit Date | Threats Total | Closed | Open | Run By |
|------------|---------------|--------|------|--------|
| 2026-12-16 | 25 | 25 | 0 | gsd-security-auditor (ASVS L1, presence check; tests not re-run) |

---

## Sign-Off

- [x] All threats have a disposition (mitigate / accept / transfer)
- [x] Accepted risks documented in Accepted Risks Log
- [x] `threats_open: 0` confirmed
- [x] `status: verified` set in frontmatter

**Approval:** verified 2026-12-16

## Security Audit 2026-12-17

| Metric | Count |
|---|---|
| Threats found | 25 |
| Closed | 25 |
| Open | 0 |
