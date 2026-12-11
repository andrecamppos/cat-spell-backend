---
phase: 19-admin-identity-audit
review: 19-REVIEW.md
critical: 0
warning: 7
info: 7
---

# Code review disposition (advisory)

All findings default to `open`; none was triaged at execution time.

| ID | Severity | Summary | Disposition |
|----|----------|---------|-------------|
| WR-01 | warning | Only `disable` re-checks the acting admin is still active under lock | open |
| WR-02 | warning | Password alone enrolls an authenticator for any admin without confirmed TOTP; login overwrites a pending secret | open |
| WR-03 | warning | `.env.example` ships working admin JWT/TOTP keys accepted as strong | open |
| WR-04 | warning | Unauthenticated login attempts write attacker-chosen audit rows; no retention | open |
| WR-05 | warning | Known admin email can be re-locked every 30 min; env TOTP recovery does not clear lock | open |
| WR-06 | warning | `application-dev.yml` logs bound parameters at TRACE (exposes hash and secret) | open |
| WR-07 | warning | Parallel refreshes revoke the session; false reuse row after the 8h cap | open |
| IN-01..IN-07 | info | Stale plan comments, broad DIVE mapping, audit-list text returned verbatim, invite email before audit row, JWT filter swallows DB errors, no purge of expired sessions, trigger disable by app role (accepted D-10) | open |
