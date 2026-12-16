---
phase: 23
review: 23-REVIEW.md
titles: json
findings:
  - id: WR-01
    severity: warning
    disposition: open
    title: "Unlocked full-row UPDATEs can silently revert an approval (lost update on the new review columns)"
  - id: WR-02
    severity: warning
    disposition: open
    title: "V31 holds ACCESS EXCLUSIVE during a full-table CHECK validation, and the header comment understates it"
  - id: WR-03
    severity: warning
    disposition: open
    title: "A failing depth refresh is invisible, and a never-successful refresh reads as an empty queue"
  - id: IN-01
    severity: info
    disposition: open
    title: "Queue SQL duplication and layering inversion"
  - id: IN-02
    severity: info
    disposition: open
    title: "Review-state transition is spelled out twice, with raw status literals"
  - id: IN-03
    severity: info
    disposition: open
    title: "Two tests assert less than their names claim"
open: 6
total: 6
recorded: 2026-12-16T22:21:04.223Z
---

# Phase 23: Code Review Disposition

| Finding | Severity | Disposition | Source |
|---------|----------|-------------|--------|
| WR-01 | warning | open | - |
| WR-02 | warning | open | - |
| WR-03 | warning | open | - |
| IN-01 | info | open | - |
| IN-02 | info | open | - |
| IN-03 | info | open | - |

Dispositions: `open` (recorded, not yet triaged), `fixed`, `skipped`, `deferred`.
Set `deferred` by hand and put the reason in the Source cell; both are preserved. A `|` in the reason is kept as prose and escaped on the next run.
Re-running the gate keeps every row it can. A row the current review no longer reports is kept and its Source cell flagged, so a finding does not leave this record silently. ONE exception: when a finding id is REUSED by a different finding, the earlier decision cannot keep a row — the id is taken — and it is dropped. A RECORDED decision (anything but `open`) is named on the console when that happens; a row still at `open` is replaced silently, because `open` records no decision to lose.
