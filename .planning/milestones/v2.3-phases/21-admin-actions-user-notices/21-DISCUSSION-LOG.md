# Phase 21: Admin Actions & User Notices - Discussion Log

> **Audit trail only.** Do not use as input to planning, research, or execution agents.
> Decisions are captured in CONTEXT.md — this log preserves the alternatives considered.

**Date:** 2026-12-13
**Phase:** 21-admin-actions-user-notices
**Areas discussed:** Admin action API shape, Warnings storage, Notice content/contest/delivery, Photo removal & quarantine

---

## Admin action API shape

| Question | Options | Selected |
|----------|---------|----------|
| Suspension length | durationDays; explicit endsAt; fixed presets | durationDays |
| reasonCode vs free-text reason | both required, reason = audit+notice text; both required, free text admin-only; free text only | Both required, reason is audit+notice text |
| Lift / repeat behavior | lift all open idempotent + suspend stacks; lift by id; reject suspend when sanctioned | Lift all open, suspend stacks |
| Routes | /api/admin/users/{id}/... and /api/admin/photos/...; single actions endpoint | Resource-oriented routes |

## Warnings storage

| Question | Options | Selected |
|----------|---------|----------|
| Persistence | append-only user_warnings table; audit row only | user_warnings table |
| Rules | same reason model, no limits; reject warn on sanctioned users | Same model, no limits |

## Notice content, contest & delivery

| Question | Options | Selected |
|----------|---------|----------|
| Contest path | support email; appeal URL; both | Configurable support email |
| Delivery | async after-commit swallow-logged; persisted outbox with retry | Async after-commit, swallow-logged |
| Notice scope | removal/warn/suspend/ban only; also lift | No notice on lift |

## Photo removal & quarantine

| Question | Options | Selected |
|----------|---------|----------|
| Model | status=REMOVED + metadata columns; hard-delete row | status=REMOVED |
| Quarantine mechanics | DB state + scheduled sweeper; in-process retry only | DB state + sweeper |
| Quarantine location | separate private bucket; same bucket restricted prefix | Separate private bucket |
| Primary photo removal | leave gaps; renumber | Leave gaps |

## Claude's Discretion

Audit action names, DTO naming, max suspension days, reference-id format, notice copy/templates, quarantine key layout and sweeper cadence, test layout.

## Deferred Ideas

- Notice on lift
- Persisted notice outbox
- In-product appeal flow/URL
- Warning-to-suspension auto-escalation
