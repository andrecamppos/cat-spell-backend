# Phase 20: Sanction Enforcement - Discussion Log

> **Audit trail only.** Decisions are captured in CONTEXT.md.

**Date:** 2026-12-11
**Areas discussed:** Own API access, Promptness & session kill, Dormant vs ended matches, Banned-email denylist

| Area | Chosen | Alternatives |
|---|---|---|
| Own access | Block all but logout | + GET /me; + account deletion |
| Token promptness | Explicit eviction + ~60s TTL | TTL only |
| STOMP | Gate SEND/SUBSCRIBE + best-effort close | Gate only |
| Ban matches | ENDED permanent | ENDED, restore on lift |
| Suspension, other party | Vanish + 404 | Marked unavailable |
| Banned email | 403 ACCOUNT_BANNED, normalized | Generic failure; exact match |
