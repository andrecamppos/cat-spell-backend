---
phase: "22"
slug: reports-triage
status: verified
threats_open: 0
asvs_level: 1
created: "2026-12-15"
---

# Phase 22 — Security

> Per-phase security contract: threat register, accepted risks, and audit trail.

---

## Trust Boundaries

| Boundary | Description | Data Crossing |
|----------|-------------|---------------|
| admin client to `/api/admin/reports/**` | Untrusted body/path/query reaches state changes and SQL, guarded by the admin JWT chain | reason text, ids, status, cursor, limit |
| service to PostgreSQL | Concurrent admins race on the same report rows; the database arbitrates | report rows, claim state |
| admin API output and audit | Reporter identity must not leave except through the audited reveal | reporter identity (sensitive) |
| user client to `POST /api/reports/photos` | Untrusted photo id, type and free text | photo id, details |
| outcome reference to other tables | Client-supplied ids must belong to the reported user | warning / sanction / photo ids |
| response and cache layers | A revealed identity must not be cached | reporter identity |
| operator email | Free text rendered for operators (out-of-band channel) | details, ids |

---

## Threat Register

| Threat ID | Category | Component | Severity | Disposition | Mitigation (evidence) | Status |
|-----------|----------|-----------|----------|-------------|-----------------------|--------|
| T-22-01 | Tampering | claim race | high | mitigate | Single conditional UPDATE on status (`ReportRepository.kt:20-31`); `rows == 0` rejected; `ReportClaimRaceIntegrationTest` | closed |
| T-22-02 | Info Disclosure | reporter in claim response/audit | high | mitigate | No reporter property in DTOs; service reads only reported user; canary `ReportClaimIntegrationTest.kt:166` | closed |
| T-22-03 | Repudiation | mutation without audit/reason | high | mitigate | `AdminAuditService.record` MANDATORY propagation; `@NotBlank` reason; coverage table in `AdminAuditIntegrationTest` | closed |
| T-22-04 | Tampering | V30 migration | medium | mitigate | Default OPEN, CHECKs, FK ON DELETE SET NULL (`V30__reports_triage.sql`); upgrade/migration tests | closed |
| T-22-05 | Elevation of Privilege | unauthenticated / app-user access | high | mitigate | Order-1 admin chain `hasRole("ADMIN")` (`AdminSecurityConfig.kt`); denyAll backstop; 401 tests | closed |
| T-22-06 | Elevation of Privilege | release/takeover without claim | high | mitigate | Admin id and staleness in the UPDATE predicate (`ReportRepository.kt:38-66`), principal-sourced | closed |
| T-22-07 | Tampering | concurrent takeover/release | high | mitigate | Row-count winner, loser 409 with no audit row; `ReportClaimLifecycleRaceIntegrationTest` | closed |
| T-22-08 | Denial of Service | TTL <= 0 | medium | mitigate | `ReportClaimPolicy` fail-fast `require(ttl > 0)`; `ReportClaimPolicyTest` | closed |
| T-22-09 | Repudiation | release/takeover evidence | high | mitigate | One audit row per success in the same transaction with reason; coverage table | closed |
| T-22-10 | Info Disclosure | photo id enumeration | medium | mitigate | Uniform 404 `Photo not found` (`ReportService.kt:82-87`); ACTIVE-only owner lookup | closed |
| T-22-11 | Tampering | spoofed reported user | high | mitigate | No reported-user field in `PhotoReportRequest`; owner derived from photo row; spoof test | closed |
| T-22-12 | Denial of Service | report flooding | medium | mitigate | Single shared `reporterBuckets`, guards before token; 429 test | closed |
| T-22-13 | Info Disclosure | unescaped details in operator email | low | accept | Pre-existing; phase adds only enum and UUID lines (`ReportEmailRenderer.kt`) | closed |
| T-22-14 | Tampering | SQL injection | high | mitigate | Constant SQL fragments, bound parameters, enum-validated status (`ReportGroupSql.kt`, `ReportQueueQueryService.kt`) | closed |
| T-22-15 | Info Disclosure | reporter in list/detail | high | mitigate | No reporter property, only `distinctReporterCount`; service never reads relation | closed |
| T-22-16 | Tampering | forged cursor | medium | mitigate | Versioned canonical cursor, fixed "Invalid cursor" message (`ReportQueueDtos.kt`) | closed |
| T-22-17 | Denial of Service | unbounded page size | medium | mitigate | limit clamped 1..200, size+1 fetch, index `idx_reports_reported_status` | closed |
| T-22-18 | Info Disclosure | reporter free text in `details` | low | accept | User content needed for triage; documented residual (`docs/CONFIGURATION.md:271`) | closed |
| T-22-19 | Elevation of Privilege | resolve/bulk IDOR | high | mitigate | Claimer check on row-locked entities in tx (`ReportTriageService.kt:203-216`) | closed |
| T-22-20 | Denial of Service | bulk abuse/deadlock | medium | mitigate | Cap 100, dedupe/null rejection before locks, ascending-id `FOR UPDATE`; opposite-order test | closed |
| T-22-21 | Tampering | forged outcomeRefId/reportId | medium | mitigate | `ReportOutcomeRefValidator`, `requireReportAbout` before writes | closed |
| T-22-22 | Info Disclosure | reporter in resolve/bulk output | high | mitigate | No reporter fields; messages name only caller ids; canary `ReportBulkResolveIntegrationTest.kt:196` | closed |
| T-22-23 | Repudiation | missing audit / partial bulk | high | mitigate | All validation before first write; audit row per report in same tx; zero-change-on-failure test | closed |
| T-22-24 | Info Disclosure | reveal harvesting | high | mitigate | Per-report route only, mandatory reason, audit row per call, admin API rate limit | closed |
| T-22-25 | Info Disclosure | reveal cached | medium | mitigate | `CacheControl.noStore()` asserted in tests | closed |
| T-22-26 | Info Disclosure | leak via other admin paths | high | mitigate | Only `ReporterRevealService.kt:37` reads the relation; cross-plan canary `ReportTriageEndToEndIntegrationTest.kt:123` | closed |
| T-22-27 | Repudiation | reveal without audit | high | mitigate | Audit row on every call incl. deleted reporter; details carry only the flag | closed |
| T-22-28 | Info Disclosure | operator email names reporter id | low | accept | Pre-existing out-of-band channel, untouched by this phase; documented residual | closed |
| T-22-SC | Tampering | dependency installs (plans 01-06) | high | mitigate | `build.gradle.kts`, `settings.gradle.kts`, `gradle/` unchanged vs main | closed |

*Status: open · closed · open — below high threshold (non-blocking)*
*Severity: critical > high > medium > low — only open threats at or above `high` count toward threats_open*
*Disposition: mitigate (implementation required) · accept (documented risk) · transfer (third-party)*

---

## Accepted Risks Log

| Risk ID | Threat Ref | Rationale | Accepted By | Date |
|---------|------------|-----------|-------------|------|
| AR-22-01 | T-22-13 | Operator email renders free-text details unescaped. Pre-existing operator-only channel; phase adds only fixed-format lines. | Plan 22-03 threat model (disposition: accept) | 2026-12-15 |
| AR-22-02 | T-22-18 | Reporter-written `details` may name the reporter. Admins need it for triage; user content, not a reporter field. | Plan 22-04 threat model (disposition: accept) | 2026-12-15 |
| AR-22-03 | T-22-28 | Operator email still names the reporter id. Out-of-band channel outside the admin API, unchanged by this phase. | Plan 22-06 threat model (disposition: accept) | 2026-12-15 |

*Accepted risks do not resurface in future audit runs.*

---

## Security Audit Trail

| Audit Date | Threats Total | Closed | Open | Run By |
|------------|---------------|--------|------|--------|
| 2026-12-15 | 34 (28 unique IDs, T-22-SC x6) | 34 | 0 | gsd-security-auditor (ASVS L1, block_on high) |

---

## Sign-Off

- [x] All threats have a disposition (mitigate / accept / transfer)
- [x] Accepted risks documented in Accepted Risks Log
- [x] `threats_open: 0` confirmed
- [x] `status: verified` set in frontmatter

**Approval:** verified 2026-12-15
