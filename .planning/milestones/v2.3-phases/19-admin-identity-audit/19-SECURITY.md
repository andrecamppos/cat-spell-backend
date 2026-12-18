---
phase: "19"
slug: "admin-identity-audit"
status: verified
threats_open: 0
asvs_level: 1
created: "2026-12-11"
---

# Phase 19 — Security

> Per-phase security contract: threat register, accepted risks, and audit trail.

## Trust Boundaries

| Boundary | Description | Data Crossing |
|----------|-------------|---------------|
| application code to PostgreSQL | `admin_audit_log` is the evidence store; app credentials can write to it | audit rows (append-only via triggers) |
| request metadata to audit rows | IP and user agent come from untrusted headers | client IP, UA |
| client to /api/admin/** | separate admin security chain, separate JWT key/issuer/audience | passwords, TOTP codes, challenge/access/refresh tokens |
| bootstrap env to admin store | first-admin and TOTP recovery env vars | bootstrap credential |

## Threat Register

Per-threat evidence (file:line) was verified by gsd-security-auditor on 2026-12-11 and is reproduced in the audit session; all 58 numbered threats and T-19-SC (x16 plans) are CLOSED.

| Threat ID | Category | Component | Severity | Disposition | Status |
|-----------|----------|-----------|----------|-------------|--------|
| T-19-01 | Tampering | admin_audit_log rows (UPDATE/DELETE/TRUNCATE triggers, save/read-only repo) | high | mitigate | closed |
| T-19-02 | Repudiation | audit write path (Propagation.MANDATORY) | high | mitigate | closed |
| T-19-03 | Tampering | table-owner trigger bypass | medium | accept | closed |
| T-19-04 | Info disclosure | secrets in reason/details | high | mitigate | closed |
| T-19-05 | Spoofing | duplicate operator emails by case | medium | mitigate | closed |
| T-19-06 | Spoofing | TOTP guessing | high | mitigate | closed |
| T-19-07 | Info disclosure | TOTP secret/key in exceptions or logs | high | mitigate | closed |
| T-19-08 | Tampering | TOTP ciphertext at rest (AES-GCM) | medium | mitigate | closed |
| T-19-09 | DoS | over-long password to BCrypt | medium | mitigate | closed |
| T-19-10 | Spoofing | credential stuffing on /api/admin/auth/* | high | mitigate | closed |
| T-19-11 | Spoofing | forged X-Forwarded-For | high | mitigate | closed |
| T-19-12 | DoS | preflight flood / shared-NAT exhaustion | low | accept | closed |
| T-19-13 | EoP | app JWT on admin routes or reverse | critical | mitigate | closed |
| T-19-14 | Spoofing | weak/default admin signing key | high | mitigate | closed |
| T-19-15 | EoP | challenge token used as access token | high | mitigate | closed |
| T-19-16 | Info disclosure | secret echoed in startup failure | high | mitigate | closed |
| T-19-17 | EoP | chain gap / wrong-domain access | critical | mitigate | closed |
| T-19-18 | EoP | disabled/revoked operator keeps acting | high | mitigate | closed |
| T-19-19 | Spoofing | permissive CORS | high | mitigate | closed |
| T-19-20 | Repudiation | mutation without attribution/reason | high | mitigate | closed |
| T-19-21 | Info disclosure | raw invite code in audit | high | mitigate | closed |
| T-19-22 | Tampering | audit row vs rollback/commit mismatch | high | mitigate | closed |
| T-19-23 | EoP | residual static-secret path | high | mitigate | closed |
| T-19-24 | DoS | scripts break at cutover | low | accept | closed |
| T-19-25 | Spoofing | weak/long-lived bootstrap credential | high | mitigate | closed |
| T-19-26 | EoP | env TOTP recovery takeover | medium | accept | closed |
| T-19-27 | Tampering | concurrent first-admin creation | medium | mitigate | closed |
| T-19-28 | Info disclosure | account enumeration (response/timing) | high | mitigate | closed |
| T-19-29 | Spoofing | lockout bypass by parallel requests | high | mitigate | closed |
| T-19-30 | Repudiation | failure evidence rolled back | high | mitigate | closed |
| T-19-31 | DoS | deliberate lockout of operator | medium | accept | closed |
| T-19-32 | Spoofing | TOTP guess and replay | high | mitigate | closed |
| T-19-33 | EoP | session without fresh second factor | high | mitigate | closed |
| T-19-34 | Info disclosure | refresh/challenge/TOTP secret persisted or logged in clear | high | mitigate | closed |
| T-19-35 | Spoofing | enrollment takeover by temp-password holder | medium | accept | closed |
| T-19-36 | Spoofing | current-password brute force via change-password | high | mitigate | closed |
| T-19-37 | EoP | challenge reuse to skip forced change | high | mitigate | closed |
| T-19-38 | Info disclosure | passwords/challenge in audit, logs, responses | high | mitigate | closed |
| T-19-39 | Repudiation | stolen session survives password change | high | mitigate | closed |
| T-19-40 | EoP | hijacked session rewrites own factors | high | mitigate | closed |
| T-19-41 | DoS | no active admin left | high | mitigate | closed |
| T-19-42 | Info disclosure | hash/secret/temp password in responses/audit/logs | high | mitigate | closed |
| T-19-43 | Repudiation | management action without same-tx evidence | high | mitigate | closed |
| T-19-44 | Spoofing | temporary password intercepted | medium | accept | closed |
| T-19-45 | Tampering | SQL injection / cursor forgery | high | mitigate | closed |
| T-19-46 | Info disclosure | audit rows to non-admins / secrets in rows | high | mitigate | closed |
| T-19-47 | DoS | unbounded page / expensive scans | medium | mitigate | closed |
| T-19-48 | Tampering | read route used to alter audit | high | mitigate | closed |
| T-19-49 | Spoofing | stolen refresh-token replay | high | mitigate | closed |
| T-19-50 | EoP | session beyond 8 h or surviving state change | high | mitigate | closed |
| T-19-51 | Info disclosure | tokens in audit/logs/error bodies | high | mitigate | closed |
| T-19-52 | DoS | leaked old refresh token revokes victim session | low | accept | closed |
| T-19-53 | EoP | route accepting other-domain credential/legacy header | critical | mitigate | closed |
| T-19-54 | Repudiation | future mutating route without audit/reason | high | mitigate | closed |
| T-19-55 | Info disclosure | secrets copied into audit rows | high | mitigate | closed |
| T-19-56 | Info disclosure | doc example copied as real secret | high | mitigate | closed |
| T-19-57 | EoP | bootstrap vars left set / secrets missing | medium | mitigate | closed |
| T-19-58 | Repudiation | audit guarantee overstated | medium | mitigate | closed |
| T-19-SC (x16) | Tampering | package installs (only commons-codec, BOM-managed, added in 19-02) | high | accept | closed |

## Accepted Risks Log

| Risk ID | Threat Ref | Rationale | Accepted By | Date |
|---------|------------|-----------|-------------|------|
| AR-19-01 | T-19-03 | Table owner can disable audit triggers; REVOKE role split deferred (D-10); documented docs/CONFIGURATION.md:312,351; disabled trigger detected by migration test | plan 19-01 | 2026-12-11 |
| AR-19-02 | T-19-12 | Shared-NAT per-IP exhaustion; CONFIGURATION.md:32,151 | plan | 2026-12-11 |
| AR-19-03 | T-19-24 | Scripts get 401 at cutover; CONFIGURATION.md:333-335 | plan | 2026-12-11 |
| AR-19-04 | T-19-26 | Env recovery + stolen password; CONFIGURATION.md:246-255 | plan | 2026-12-11 |
| AR-19-05 | T-19-31 | Deliberate lockout, 30 min auto-expiry, unlock by another admin; CONFIGURATION.md:230-232 | plan | 2026-12-11 |
| AR-19-06 | T-19-35 | Enrollment by temp-password holder; CONFIGURATION.md:208,348 | plan | 2026-12-11 |
| AR-19-07 | T-19-44 | Temp password delivered out of band; CONFIGURATION.md:273,348 | plan | 2026-12-11 |
| AR-19-08 | T-19-52 | Reuse detection can burn a session; bounded by ADMIN_AUTH rate limit; CONFIGURATION.md:222 | plan | 2026-12-11 |
| AR-19-09 | T-19-SC | No new packages beyond BOM-managed commons-codec | plan | 2026-12-11 |

## Unregistered Flags (non-blocking, from 19-REVIEW.md; not counted in threats_open)

- WR-01: only `disable` re-checks actor active under lock; other mutations have an in-flight TOCTOU window.
- WR-02: password alone can enroll an authenticator after resetTotp/env recovery; each password login overwrites the pending secret.
- WR-03: `.env.example:12-13` publishes admin JWT/TOTP keys that pass startup validators; reject known dev keys outside dev.
- WR-04: unauthenticated login failures write attacker-chosen audit rows; no retention strategy (table cannot be pruned).
- WR-05: known admin email can be re-locked every 30 min; env TOTP recovery does not clear the lock (sole-admin lockout).
- WR-06: `application-dev.yml` logs bound SQL parameters (hashes, ciphertext) at TRACE.
- WR-07: parallel refreshes treated as reuse (documented).

## Security Audit Trail

| Audit Date | Threats Total | Closed | Open | Run By |
|------------|---------------|--------|------|--------|
| 2026-12-11 | 74 | 74 | 0 | gsd-security-auditor (ASVS 1, block_on high) |

## Sign-Off

- [x] All threats have a disposition (mitigate / accept / transfer)
- [x] Accepted risks documented in Accepted Risks Log
- [x] `threats_open: 0` confirmed
- [x] `status: verified` set in frontmatter

**Approval:** verified 2026-12-11
