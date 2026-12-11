---
status: testing
phase: 20-sanction-enforcement
source: [20-VERIFICATION.md]
started: 2026-12-11T23:19:19Z
updated: 2026-12-11T23:19:19Z
---

## Current Test

number: 1
name: Decide on WR-01: email-change into a denylisted mailbox
expected: |
  Accept as a known limitation, or open a small gap plan so EmailChangeService.requestChange and AuthService.confirmEmailChange reject a denied target with the same 403 ACCOUNT_BANNED.
awaiting: user response

## Tests

### 1. Decide on WR-01: email-change into a denylisted mailbox
expected: Accept as a known limitation (a banned person can already register with another mailbox) or open a gap plan to reject denied targets on email change.
result: [pending]

### 2. Decide on WR-02 and WR-03: denylist and open-BAN data integrity edges
expected: Accept, or schedule hardening: partial unique index on open BAN rows; per-sanction ownership of banned_emails rows.
result: [pending]

### 3. Decide on WR-04: unauthenticated ban-status oracle on register
expected: Accept as a documented tradeoff, or make register respond indistinguishably for denied mailboxes.
result: [pending]

## Summary

total: 3
passed: 0
issues: 0
pending: 3
skipped: 0
blocked: 0

## Gaps
