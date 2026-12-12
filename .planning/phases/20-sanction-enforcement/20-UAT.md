---
status: testing
phase: 20-sanction-enforcement
source: [20-VERIFICATION.md]
started: 2026-12-12T01:38:24Z
updated: 2026-12-12T01:38:24Z
---

## Current Test

number: 1
name: Decide on CR-01 and WR-01: concurrency holes in the denylist write paths
expected: |
  Accept both as known limitations until Phase 21 exposes admin ban/lift endpoints, or open a small gap plan (or fold it into Phase 21): (a) AuthService.confirmEmailChange calls userRepository.lockById and reads open sanctions from the database before denying the new mailbox, (b) SanctionService.lift calls userRepository.lockById before reading open rows, plus race tests for confirm-vs-ban, confirm-vs-lift and lift-vs-ban.
awaiting: user response

## Tests

### 1. Decide on CR-01 and WR-01: concurrency holes in the denylist write paths
expected: Accept as known limitations until Phase 21, or close with lockById in confirmEmailChange and lift plus race tests.
result: [pending]

## Summary

total: 1
passed: 0
issues: 0
pending: 1
skipped: 0
blocked: 0

## Gaps

Earlier items (WR-01 email-change, WR-02/WR-03 integrity) were closed by plans 20-10 to 20-12; WR-04 (register ban-status oracle) was accepted by the user.
