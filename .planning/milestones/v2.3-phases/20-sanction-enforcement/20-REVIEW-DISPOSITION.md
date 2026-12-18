---
phase: 20-sanction-enforcement
review: 20-REVIEW.md
recorded: 2026-12-12
updated: 2026-12-17
---

# Review disposition

| Finding | Severity | Disposition | Note |
|---------|----------|-------------|------|
| CR-01 | critical | fixed | confirmEmailChange denies the new mailbox without the users-row lock and from the TTL cache; races with lift() and ban(). Fixed in Phase 23.1 (`AuthService.confirmEmailChange` takes `lockById` first and reads the open BAN from the database; proven by `EmailChangeSanctionRaceIntegrationTest` and `AuthServiceConfirmEmailChangeLockTest`) |
| WR-01 | warning | fixed | SanctionService.lift takes no users-row lock; a racing ban() can be lost. Fixed in Phase 23.1 (`SanctionService.lift` takes `lockById` first; proven by `SanctionLiftBanRaceIntegrationTest` and the lift cases in `SanctionServiceBanLockTest`) |
| IN-01 | info | open | ban() loads the user twice |
| IN-02 | info | open | V28 hard-codes banned_emails_pkey and aborts on duplicate open bans |
| IN-03 | info | open | BannedEmailV28UpgradeTest leaves scratch databases |

Phase 23.1 closes CR-01 and WR-01 only. The accepted risks T-20-53 and AR-20-04 (an alias-mailbox race between two different users' mailboxes) are a different race and stay as written in `20-SECURITY.md`. Optional operator data check (read-only, no repair code and no migration is planned): `SELECT b.* FROM banned_emails b JOIN user_sanctions s ON s.id = b.source_sanction_id WHERE s.lifted_at IS NOT NULL` returns orphan denylist rows that the pre-fix race could have produced in an environment with real bans.
