# Phase 22: Reports Triage - Discussion Log

> **Audit trail only.** Do not use as input to planning, research, or execution agents.
> Decisions are captured in CONTEXT.md — this log preserves the alternatives considered.

**Date:** 2026-12-14
**Phase:** 22-Reports Triage
**Areas discussed:** Resolve outcome & actions, Claim lifecycle & queue shape, Photo report API, Reporter reveal

---

## Resolve outcome & actions
| Question | Chosen | Alternative |
|---|---|---|
| Resolve behavior | Record only | Execute action atomically |
| Dismiss modeling | RESOLVED + outcome DISMISSED | Separate DISMISSED status |
| Bulk-resolve | One outcome, all-or-nothing | Partial success |
| Claim gate | Only claimer can resolve | Anyone can resolve OPEN/own |

## Claim lifecycle & queue shape
| Question | Chosen | Alternative |
|---|---|---|
| Claim unit | Single report | All open reports of a user |
| Release | Explicit release + stale takeover | Release only / scheduler auto-expire |
| Ordering | Most OPEN first, keyset | Oldest first / newest activity |
| Group row | Counts + expandable detail | Inline reports |

## Photo report API
| Question | Chosen | Alternative |
|---|---|---|
| Endpoint | New endpoint, shared table | Extend POST /api/reports |
| Rules | Reuse categories, rate limit, self-report 400 | Photo-specific categories |
| Removed photo | 404; reports kept | Auto-resolve on removal |
| Visibility | Must be able to see it | No check |

## Reporter reveal
| Question | Chosen | Alternative |
|---|---|---|
| Granularity | Per report | Per group |
| Reason | Mandatory | None |
| Default view | No reporter fields | Pseudonym |
| Deleted reporter | null + audit | 404 |

## Claude's Discretion
Names, enum values, TTL, caps, page size, cursor format, error codes, migrations, tests.

## Deferred Ideas
None.
