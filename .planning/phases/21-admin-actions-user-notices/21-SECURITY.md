---
phase: "21"
slug: admin-actions-user-notices
status: verified
threats_open: 0
asvs_level: 1
created: "2026-12-13"
---

# Phase 21 — Security

> Per-phase security contract: threat register, accepted risks, and audit trail. Register authored at plan time in 21-01..21-06 PLAN.md `<threat_model>` blocks; mitigations verified by gsd-security-auditor (read-only code and test review, ASVS L1, block_on high).

---

## Trust Boundaries

| Boundary | Description | Data Crossing |
|----------|-------------|---------------|
| client to admin API | operator request into `/api/admin/**`; only a live admin session passes the order-1 chain | admin bearer token, reason text |
| request body to service | untrusted `reason`, `reasonCode`, `durationDays`, path ids | free text up to 1000 chars |
| service to database | action row and audit row in one transaction | moderation records |
| after-commit listener to email/push providers | notice content leaves the system | user email, device tokens, reason label |
| application to S3 | public bucket to private quarantine bucket | removed photo originals (evidence) |

---

## Threat Register

| Threat ID | Category | Component | Severity | Disposition | Mitigation | Status |
|-----------|----------|-----------|----------|-------------|------------|--------|
| T-21-01 | Spoofing / Elevation | warn route | high | mitigate | admin chain `hasRole("ADMIN")`; 401 tests (no token, app-user JWT) | closed |
| T-21-02 | Repudiation | warn audit | high | mitigate | `AdminAuditService.record` Propagation.MANDATORY in same transaction; coverage table | closed |
| T-21-03 | Tampering | admin identity | medium | mitigate | id only from `AdminPrincipal`; body `adminId` ignored (tested) | closed |
| T-21-04 | Tampering / Repudiation | `user_warnings` | medium | mitigate | bare Repository (no update/delete); no ON DELETE on FKs | closed |
| T-21-05 | Denial of Service | oversized text | low | mitigate | `@Size(1000)`, service `require`, `VARCHAR(1000)` | closed |
| T-21-06 | Information Disclosure | notice content | high | mitigate | event carries no report/reporter data; scan test with a real report | closed |
| T-21-07 | Tampering | HTML email body | high | mitigate | `htmlEscape` on all interpolated values | closed |
| T-21-08 | Information Disclosure | lock-screen push | medium | mitigate | push uses label and appeal address only, never free text | closed |
| T-21-09 | DoS / Repudiation | sender failure | high | mitigate | `@Async` + AFTER_COMMIT, per-channel try/catch; failure tests | closed |
| T-21-10 | Information Disclosure | logs | medium | mitigate | logs carry notice kind only | closed |
| T-21-11 | Tampering / misconfig | appeal address | medium | mitigate | startup fails on blank/malformed/missing; no default | closed |
| T-21-12 | Tampering | subject header | low | mitigate | fixed subject per kind | closed |
| T-21-13 | Spoofing / Elevation | suspend/ban/lift | high | mitigate | admin chain; 401 tests | closed |
| T-21-14 | Tampering (race) | double ban | high | mitigate | `lockById` before lookup; V28 unique open-ban index; concurrency test | closed |
| T-21-15 | Repudiation | sanction audit | high | mitigate | same-transaction audit rows; coverage entries | closed |
| T-21-16 | Tampering / DoS | durationDays | medium | mitigate | `@Min(1) @Max(365)`, Clock-based endsAt | closed |
| T-21-17 | Tampering | admin identity | medium | mitigate | principal-only ids; hostile body test | closed |
| T-21-18 | Spoofing / Elevation | photo removal | high | mitigate | admin chain; 401 tests | closed |
| T-21-19 | Tampering (race) | double removal | medium | mitigate | `PESSIMISTIC_WRITE` row lock; two-thread test | closed |
| T-21-20 | Repudiation | photo removal audit | high | mitigate | same-transaction audit; no-op/409/404 write nothing | closed |
| T-21-21 | Tampering | user vs cat type | medium | mitigate | exact case-sensitive `PhotoKind`; cross-type 404 | closed |
| T-21-22 | Information Disclosure | removed photo public | high | mitigate | copy-then-delete quarantine; sweeper; anonymous-GET tests | closed |
| T-21-23 | Information Disclosure | quarantine bucket | high | mitigate | distinct bucket name enforced; no policy/ACL calls; Block Public Access documented | closed |
| T-21-24 | Tampering / data loss | partial copy | high | mitigate | copy all, delete after, mark DONE last; only NoSuchKey tolerated | closed |
| T-21-25 | Denial of Service | sweeper | medium | mitigate | fixedDelay, batch 50, 120 s grace, Clock | closed |
| T-21-26 | Information Disclosure | logs | medium | mitigate | kind and photoId only | closed |
| T-21-27 | Repudiation / retention | quarantine retention | medium | accept | documented in docs/CONFIGURATION.md as an open owner decision | closed (accepted) |
| T-21-28 | Tampering / Repudiation | owner deletes removed photo | high | mitigate | delete of REMOVED returns 404 before any change | closed |
| T-21-29 | Information Disclosure | removed content on read paths | high | mitigate | ACTIVE filters on feed, profiles, matches, chat, blocks; matrix test | closed |
| T-21-30 | Information Disclosure | medium backfill | low | accept | backfill disabled by default and selects ACTIVE only | closed (accepted) |
| T-21-SC | Tampering | supply chain (plans 01-06) | high | mitigate | `build.gradle.kts` diff empty over the phase | closed |

*Status: open · closed · open — below block_on threshold (non-blocking)*

---

## Accepted Risks Log

| Risk ID | Threat Ref | Rationale | Accepted By | Date |
|---------|------------|-----------|-------------|------|
| AR-21-01 | T-21-27 | Retention and illegal-content handling of quarantined originals is not decided in this phase; flagged to the owner in docs/CONFIGURATION.md and 21-05-SUMMARY | plan decision (carried from 21-05-PLAN) | 2026-12-13 |
| AR-21-02 | T-21-30 | Medium-rendition backfill could recreate a public object; disabled by default, ACTIVE rows only | plan decision (carried from 21-06-PLAN) | 2026-12-13 |

---

## Security Audit Trail

| Audit Date | Threats Total | Closed | Open | Run By |
|------------|---------------|--------|------|--------|
| 2026-12-13 | 30 (+6 T-21-SC) | 30 (+6) | 0 | gsd-security-auditor |

---

## Sign-Off

- [x] All threats have a disposition (mitigate / accept / transfer)
- [x] Accepted risks documented in Accepted Risks Log
- [x] `threats_open: 0` confirmed

## Security Audit 2026-12-13

| Metric | Count |
|---|---|
| Threats found | 30 |
| Closed | 30 |
| Open | 0 |
