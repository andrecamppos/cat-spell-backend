---
phase: 21
review: 21-REVIEW.md
titles: json
findings:
  - id: WR-01
    severity: warning
    disposition: open
    title: "Cat profile deletion destroys unquarantined evidence when quarantine fails"
  - id: WR-02
    severity: warning
    disposition: open
    title: "Owner delete can race a moderator removal and destroy the evidence"
  - id: WR-03
    severity: warning
    disposition: open
    title: "Quarantine sweeper can starve behind permanently failing rows"
  - id: WR-04
    severity: warning
    disposition: open
    title: "A photo is marked DONE when none of its objects exist in either bucket"
  - id: IN-01
    severity: info
    disposition: open
    title: "Suspension end rendered as raw ISO instant in the push body"
  - id: IN-02
    severity: info
    disposition: open
    title: "Duplicated user/cat branches and a throwaway `Removal` holder in `PhotoRemovalService`"
  - id: IN-03
    severity: info
    disposition: open
    title: "`ensureBucket` logs a misleading message when another instance wins the create"
  - id: IN-04
    severity: info
    disposition: open
    title: "`ModerationNoticeEvent` auto-generated `toString` includes the free-text reason and user id"
open: 8
total: 8
recorded: 2026-12-13T18:47:49.261Z
---

# Phase 21: Code Review Disposition

| Finding | Severity | Disposition | Source |
|---------|----------|-------------|--------|
| WR-01 | warning | open | - |
| WR-02 | warning | open | - |
| WR-03 | warning | open | - |
| WR-04 | warning | open | - |
| IN-01 | info | open | - |
| IN-02 | info | open | - |
| IN-03 | info | open | - |
| IN-04 | info | open | - |

Dispositions: `open` (recorded, not yet triaged), `fixed`, `skipped`, `deferred`.
Set `deferred` by hand and put the reason in the Source cell; both are preserved. A `|` in the reason is kept as prose and escaped on the next run.
Re-running the gate keeps every row it can. A row the current review no longer reports is kept and its Source cell flagged, so a finding does not leave this record silently. ONE exception: when a finding id is REUSED by a different finding, the earlier decision cannot keep a row — the id is taken — and it is dropped. A RECORDED decision (anything but `open`) is named on the console when that happens; a row still at `open` is replaced silently, because `open` records no decision to lose.
