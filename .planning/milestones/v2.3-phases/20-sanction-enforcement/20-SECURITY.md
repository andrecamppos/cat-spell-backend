---
phase: "20"
slug: sanction-enforcement
status: verified
threats_open: 0
asvs_level: 1
created: "2026-12-12"
---

# Phase 20 — Security

> Per-phase security contract: threat register, accepted risks, and audit trail.

## Trust Boundaries

| Boundary | Description | Data Crossing |
|----------|-------------|---------------|
| Client → REST (JwtAuthenticationFilter) | Per-request sanction gate on every non-exempt route | Access token, 403 problem body (code, reasonCode, suspendedUntil only) |
| Client → STOMP | CONNECT gate, per-frame SEND/SUBSCRIBE gate, forced close | Frames, fixed close reason `ACCOUNT_RESTRICTED` |
| Client → register / change-email / confirm-email-change | Denylist check on normalized email hash | Email address (hashed SHA-256 at rest) |
| Viewer → discovery / match / chat / push | InteractionPolicy hides restricted users | Profiles, matches, messages, push payloads |
| Service → DB (user_sanctions, banned_emails) | Append-only sanction evidence, per-sanction denylist ownership | Sanction rows, email hashes |

## Threat Register

| Threat ID | Category | Component | Severity | Disposition | Mitigation | Status |
|-----------|----------|-----------|----------|-------------|------------|--------|
| T-20-01 | Information Disclosure | banned_emails | medium | mitigate | SHA-256 of normalized email only | closed |
| T-20-02 | Spoofing | re-register variants | medium | mitigate | WaitlistEmailNormalizer before hash | closed |
| T-20-03 | Tampering | user_sanctions state | medium | mitigate | DB CHECK constraints | closed |
| T-20-04 | Repudiation | history erased on delete | low | mitigate | no cascade on user_id | closed |
| T-20-05 | Tampering | concurrent denylist write | low | mitigate | ON CONFLICT DO NOTHING | closed |
| T-20-06 | Elevation of Privilege | stale gate entry | high | mitigate | AFTER_COMMIT eviction + 60s TTL | closed |
| T-20-07 | Elevation of Privilege | eviction ordering | high | mitigate | synchronous AFTER_COMMIT only | closed |
| T-20-08 | Elevation of Privilege | refresh tokens survive | high | mitigate | revokeAllForUser in same txn | closed |
| T-20-09 | Tampering | mixed time sources | medium | mitigate | injected Clock, strict ends_at > now | closed |
| T-20-10 | Repudiation | lift erases record | low | mitigate | lifted_at/lifted_by stamped, rows kept | closed |
| T-20-11 | Denial of Service | unbounded cache | low | mitigate | maximumSize + TTL | closed |
| T-20-12 | Tampering | irreversible match loss on ban | low | accept | decision D-04 | closed |
| T-20-13 | Elevation of Privilege | valid token after sanction | high | mitigate | per-request gate, 403 | closed |
| T-20-14 | Elevation of Privilege | refresh after sanction | high | mitigate | sanction check in refreshToken | closed |
| T-20-15 | Information Disclosure | login reveals status | medium | mitigate | check after password match | closed |
| T-20-16 | Information Disclosure | 403 body leaks | medium | mitigate | AccountRestrictionProblem limited fields | closed |
| T-20-17 | Spoofing | banned re-register | medium | mitigate | normalized-hash denylist | closed |
| T-20-18 | Spoofing | email swap via confirm | medium | mitigate | denylist check on confirm | closed |
| T-20-19 | Denial of Service | gate failure as 401 | low | mitigate | restrictionOf outside token try | closed |
| T-20-20 | Information Disclosure | register 403 oracle | low | accept | D-06 | closed |
| T-20-21 | Elevation of Privilege | open STOMP session | high | mitigate | forced close + per-frame gate | closed |
| T-20-22 | Elevation of Privilege | new STOMP session | high | mitigate | CONNECT gate | closed |
| T-20-23 | Tampering | preSend exception swallowed | high | mitigate | drop by returning null | closed |
| T-20-24 | Denial of Service | close blocks txn | low | mitigate | try/catch around close | closed |
| T-20-25 | Information Disclosure | close reason leak | low | mitigate | fixed reason string | closed |
| T-20-26 | Elevation of Privilege | other instances | medium | accept | A11 single instance, 60s TTL bound | closed |
| T-20-27 | Information Disclosure | distinct error for sanctioned target | medium | mitigate | reused 404 | closed |
| T-20-28 | Elevation of Privilege | feed surfaces sanctioned user | high | mitigate | InteractionPolicy in both branches | closed |
| T-20-29 | Tampering | swipe on restricted user | high | mitigate | guard before match creation | closed |
| T-20-30 | Information Disclosure | 404 vs 409 | medium | mitigate | guard before duplicate check | closed |
| T-20-31 | Denial of Service | clock skew | low | mitigate | single Clock bean | closed |
| T-20-32 | Elevation of Privilege | messaging existing match | high | mitigate | sendMessage guard | closed |
| T-20-33 | Information Disclosure | list shape reveals peer | medium | mitigate | silent omission | closed |
| T-20-34 | Information Disclosure | stale preview | medium | mitigate | sender-based suppression | closed |
| T-20-35 | Tampering | unmatch of dormant match | medium | mitigate | isHidden guard | closed |
| T-20-36 | Repudiation | rows deleted on sanction | medium | mitigate | no delete path | closed |
| T-20-37 | Denial of Service | per-row policy query | low | mitigate | set-based restrictedAmong | closed |
| T-20-38 | Information Disclosure | push reveals activity | medium | mitigate | notifyMessage/notifyMatch skip | closed |
| T-20-39 | Elevation of Privilege | pushes to restricted user | medium | mitigate | gate before lookups | closed |
| T-20-40 | Tampering | device tokens mutated | low | mitigate | no token mutation | closed |
| T-20-41 | Denial of Service | gate failure in async path | low | mitigate | listener isolation, fail-closed | closed |
| T-20-42 | Elevation of Privilege | future route bypass | high | mitigate | discovery-driven route sweep | closed |
| T-20-43 | Information Disclosure | surface leaks | high | mitigate | surface matrix test | closed |
| T-20-44 | Elevation of Privilege | lifted ban restores matches | medium | mitigate | matches stay ended | closed |
| T-20-45 | Repudiation | history lost | medium | mitigate | append-only assertions | closed |
| T-20-46 | Spoofing | altered spelling re-register | medium | mitigate | end-to-end denylist cases | closed |
| T-20-47 | Information Disclosure | docs expose reason | medium | mitigate | docs list only code fields | closed |
| T-20-48 | Information Disclosure | register oracle documented | low | accept | D-06 | closed |
| T-20-49 | Tampering | docs drift | low | mitigate | SanctionDocsConsistencyTest | closed |
| T-20-50 | Spoofing | change-email to banned mailbox | high | mitigate | isDenied in EmailChangeService | closed |
| T-20-51 | Spoofing | confirm swaps to banned mailbox | high | mitigate | isDenied in confirmEmailChange | closed |
| T-20-52 | Information Disclosure | change-email 403 oracle | low | accept | WR-04, same as D-06 | closed |
| T-20-53 | Tampering | ban commits mid-confirm | low | accept | one-transaction window | closed |
| T-20-54 | Elevation of Privilege | shared denylist row on lift | high | mitigate | V28 per-sanction ownership | closed |
| T-20-55 | Tampering | V28 corrupts rows | medium | mitigate | defensive backfill + upgrade test | closed |
| T-20-56 | Tampering | schema divergence | medium | mitigate | tested on both schemas | closed |
| T-20-57 | Information Disclosure | plaintext address / FK | low | mitigate | no new column | closed |
| T-20-58 | Tampering | second open BAN row | medium | mitigate | uq_user_sanctions_open_ban | closed |
| T-20-59 | Denial of Service | index rebuild lock | low | accept | empty tables at deploy | closed |
| T-20-60 | Tampering | concurrent ban() | medium | mitigate | FOR NO KEY UPDATE lock | closed |
| T-20-61 | Denial of Service | lock contention | low | mitigate | single-row lock, no cycle | closed |
| T-20-62 | Tampering | writer bypasses ban() | low | accept | fails loudly on unique index | closed |
| T-20-63 | Tampering | docs drift (change-email) | low | mitigate | docs consistency test | closed |
| T-20-64 | Information Disclosure | documented 403 oracle | low | accept | same as D-06 | closed |
| T-20-SC | Tampering | package installs | high | mitigate | build.gradle.kts unchanged (verified: no diff vs main) | closed |

*Verification depth: ASVS L1, grep-level evidence in src/main (gate, filter, listener, STOMP interceptor, denylist, V28, lock) plus test assertions reported in plan SUMMARYs.*

## Accepted Risks Log

| Risk ID | Threat Ref | Rationale | Accepted By | Date |
|---------|------------|-----------|-------------|------|
| AR-20-01 | T-20-12 | Locked decision D-04 | planning | 2026-12 |
| AR-20-02 | T-20-20, T-20-48, T-20-52, T-20-64 | Register/change-email 403 oracle, locked D-06, WR-04 accepted by user | user | 2026-12 |
| AR-20-03 | T-20-26 | Single instance (A11); 60s TTL bound | planning | 2026-12 |
| AR-20-04 | T-20-53 | One-transaction window, equivalent end state | planning | 2026-12 |
| AR-20-05 | T-20-59 | Tables empty until Phase 21 | planning | 2026-12 |
| AR-20-06 | T-20-62 | Phase 21 must call SanctionService.ban; bypass fails loudly | planning | 2026-12 |

## Unregistered Findings (pending user decision)

Raised by the advisory code review, not in any plan threat register, so they do not count toward `threats_open`. 20-VERIFICATION.md routes them to a human decision:

- **CR-01** (critical, advisory): `AuthService.confirmEmailChange` does not lock the user row and reads open sanctions from the TTL-cached gate, leaving a concurrency window on the denylist write path.
- **WR-01** (warning, advisory): related denylist write-path concurrency gap.

Needs either acceptance until Phase 21 exposes admin ban/lift endpoints, or a gap plan. Not yet decided.

## Security Audit Trail

| Audit Date | Threats Total | Closed | Open | Run By |
|------------|---------------|--------|------|--------|
| 2026-12-12 | 65 | 65 | 0 | gsd-secure-phase (L1 short-circuit, orchestrator) |

## Sign-Off

- [x] All threats have a disposition (mitigate / accept / transfer)
- [x] Accepted risks documented in Accepted Risks Log
- [x] `threats_open: 0` confirmed
- [x] `status: verified` set in frontmatter

**Approval:** verified 2026-12-12 (register only; CR-01/WR-01 pending user decision)
