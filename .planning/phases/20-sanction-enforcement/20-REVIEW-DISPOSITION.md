---
phase: 20-sanction-enforcement
review: 20-REVIEW.md
recorded: 2026-12-12
---

# Review disposition

| Finding | Severity | Disposition | Note |
|---------|----------|-------------|------|
| CR-01 | critical | open | confirmEmailChange denies the new mailbox without the users-row lock and from the TTL cache; races with lift() and ban() |
| WR-01 | warning | open | SanctionService.lift takes no users-row lock; a racing ban() can be lost |
| IN-01 | info | open | ban() loads the user twice |
| IN-02 | info | open | V28 hard-codes banned_emails_pkey and aborts on duplicate open bans |
| IN-03 | info | open | BannedEmailV28UpgradeTest leaves scratch databases |
