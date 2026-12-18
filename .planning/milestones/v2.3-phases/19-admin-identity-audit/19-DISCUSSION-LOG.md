# Phase 19: Admin Identity & Audit - Discussion Log

> **Audit trail only.** Do not use as input to planning, research, or execution agents.
> Decisions are captured in CONTEXT.md — this log preserves the alternatives considered.

**Date:** 2026-12-10
**Phase:** 19-admin-identity-audit
**Areas discussed:** TOTP enrollment & recovery, Admin lifecycle management, Audit scope/reason/immutability, Lockout & login contract

---

## TOTP enrollment & recovery
| Question | Options | Chosen |
|---|---|---|
| Secret source | Enroll at first login / Env-supplied | Enroll at first login |
| Recovery | No codes (admin/DB reset) / One-time codes | No codes |
| Parameters | RFC 6238 ±1 step / Strict current step | RFC 6238 ±1 step |

## Admin lifecycle management
| Question | Options | Chosen |
|---|---|---|
| Scope | Minimal API / Bootstrap only / Bootstrap + disable | Minimal API |
| Safeguards | Block self + last / Block last only | Block both |
| Initial password | Temp + forced change / Final password | Temp + forced change |
| Password change | Self-service / Reset by admin only | Self-service |

## Audit scope, reason & immutability
| Question | Options | Chosen |
|---|---|---|
| Reason required | All except own session ops / Moderation only | All except own session ops |
| Append-only | Trigger / Trigger+REVOKE / App-level | DB trigger |
| Fields | Full (actor, action, target, reason, outcome, IP, UA, details) / Minimal | Full |
| Filters | Keyset w/ actor, action, target, outcome, dates / Offset | Keyset |

## Lockout & login contract
| Question | Options | Chosen |
|---|---|---|
| Lockout | 5/15min -> 30min auto-unlock / Manual unlock | Auto-unlock |
| Flow | Challenge token then TOTP / Single call | Challenge then TOTP |
| Routes/refresh | /api/admin/auth/*, body / httpOnly cookie | Body |
| CORS | Config allowlist / Defer | Config allowlist |

## Claude's Discretion
JWT claims, TOTP library, table/column names, challenge-token implementation, sole-admin reset mechanism, disabled-check caching, cursor format, error codes.

## Deferred Ideas
Recovery codes, role split, cookie refresh, REVOKE-based audit protection.
