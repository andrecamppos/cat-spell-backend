# Phase 23: Photo Review Queue - Discussion Log

> **Audit trail only.** Do not use as input to planning, research, or execution agents.
> Decisions are captured in CONTEXT.md — this log preserves the alternatives considered.

**Date:** 2026-12-16
**Phase:** 23-photo-review-queue
**Areas discussed:** Review state model, Queue API & ordering, Approve/remove semantics, Queue-depth metric

---

## Review state model
- State location: column on both photo tables ✓ (vs separate photo_reviews table)
- Queue entry: on confirm → ACTIVE ✓ (vs on presign)
- Backfill: migration sets all existing rows APPROVED ✓ (vs ACTIVE only)

## Queue API & ordering
- Order: open-report count desc, then oldest upload ✓ (vs oldest open report first)
- Open report = OPEN or IN_REVIEW ✓ (vs OPEN only)
- Shape: keyset cursor + photoType filter ✓ (vs no filter)

## Approve/remove semantics
- Approve: no reason, idempotent, audited ✓ (vs mandatory reason)
- Remove: reuse Phase 21 endpoint ✓ (vs queue alias)
- Reports: no auto-resolve, approve not blocked ✓ (vs block while open reports)

## Queue-depth metric
- Gauges tagged type + reported ✓ (vs single total)
- Cached, scheduled refresh ✓ (vs live count per scrape)
- Exposure: planner verifies actuator, no Prometheus dep ✓ (vs add registry)

## Claude's Discretion
Names, cursor format, page size, refresh interval, DTOs, error codes, test layout.

## Deferred Ideas
None.
