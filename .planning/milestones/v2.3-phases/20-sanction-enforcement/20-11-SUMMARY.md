---
phase: 20-sanction-enforcement
plan: 11
subsystem: database
tags: [flyway, postgres, jpa, idclass, denylist, sanctions]

requires:
  - phase: 20-sanction-enforcement
    provides: V27 user_sanctions and banned_emails, BannedEmailService, SanctionService ban/lift
provides:
  - V28 migration: banned_emails keyed by (email_hash, source_sanction_id) with NOT NULL owner
  - uq_user_sanctions_open_ban partial unique index (database half of WR-02)
  - per-sanction owned denylist rows; isDenied by hash existence; release by owning sanction only
affects: [20-12, phase-21-admin-sanction-endpoints, phase-22-reports-migration-numbering]

plan_head_before: 90310139dd62aaea90f5e8d74bf8b692f4e3fc26
plan_head_after: c261a6d10b7443e75f568e564487c58d0b8f2202
actuals:
  tokens: 21000
  tasks: 3
  commits: 3

tech-stack:
  added: []
  patterns:
    - "Composite JPA identity via @IdClass (first in this repository), validated by create-drop and ddl-auto=validate suites"
    - "Private Flyway database per test, upgrade test drives the Flyway Java API with target(27) then latest"

key-files:
  created:
    - src/main/resources/db/migration/V28__harden_sanction_integrity.sql
    - src/test/kotlin/com/catspell/api/moderation/sanction/SanctionDenylistOwnershipIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailV28UpgradeTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt
    - src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt
    - src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/BannedEmailServiceTest.kt
    - src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt

key-decisions:
  - "Per-sanction denylist rows (key = hash + owning sanction, existence by hash) chosen over re-pointing; lift and ban callers needed no change"
  - "Legacy NULL-owner rows are backfilled with the all-zero UUID so no lift can ever release them"
  - "V28 carries both the denylist key change and uq_user_sanctions_open_ban; V27 is untouched (Flyway checksum)"

patterns-established:
  - "A mailbox is denied while ANY owning sanction row exists; release deletes by sanction id only"

requirements-completed: [SANC-05, SANC-06]

coverage:
  - id: D1
    description: "banned_emails rows owned per sanction: lifting one ban never releases a mailbox another open ban owns, in either order, register stays 403 until the last ban is lifted"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "SanctionDenylistOwnershipIntegrationTest (alias pair both lift orders, register 403/201, releaseForSanction, race)"
        status: pass
      - kind: integration
        ref: "UserSanctionMigrationTest#two bans whose emails normalize to one mailbox own separate rows (Flyway database)"
        status: pass
    human_judgment: false
  - id: D2
    description: "uq_user_sanctions_open_ban partial unique index refuses a second open BAN and allows every legitimate combination"
    requirement: SANC-05
    verification:
      - kind: integration
        ref: "UserSanctionMigrationTest#a second open BAN for one user is rejected / the open BAN index still allows every legitimate combination"
        status: pass
    human_judgment: false
  - id: D3
    description: "V27 to V28 upgrade is non-destructive and refuses duplicate open BANs"
    requirement: SANC-06
    verification:
      - kind: integration
        ref: "BannedEmailV28UpgradeTest"
        status: pass
    human_judgment: false

duration: 9min
completed: 2026-12-12
status: complete
---

# Phase 20 Plan 11: Per-sanction denylist ownership and open-BAN index Summary

**V28 re-keys banned_emails on (email_hash, source_sanction_id) so one lift can never release another ban's mailbox, and adds the partial unique open-BAN index, proven on the Hibernate schema, a Flyway database and a V27-to-V28 upgrade.**

## Performance

- **Duration:** 9 min
- **Started:** 2026-12-12T00:06:44Z
- **Completed:** 2026-12-12T00:15:56Z
- **Tasks:** 3
- **Files modified:** 8

## Accomplishments
- WR-03 closed: alias accounts (a@x.com, a+1@x.com) each own a denylist row; the mailbox stays denied and register keeps answering 403 ACCOUNT_BANNED until the last owning ban is lifted, in both lift orders and under a 20-round lift-versus-ban race.
- Database half of WR-02 shipped: `uq_user_sanctions_open_ban` (UNIQUE on user_id WHERE type = 'BAN' AND lifted_at IS NULL), with accepted and rejected cases asserted on a Flyway-built database.
- Upgrade safety: a V27 database with sanction history and denylist rows (including a NULL-owner row) migrates with every row intact; two open BANs for one user fail the migration loudly.

## Task Commits

1. **Task 1: V28, composite-key entity, owner-aware repository and service, Flyway-database tracer** - `b01b692` (fix)
2. **Task 2: Alias, lift-order, register and race coverage on the default test schema** - `ea7a8ac` (test)
3. **Task 3: Open-BAN index, key shape and V27 to V28 upgrade proofs** - `c261a6d` (test)

**Plan metadata:** committed separately (docs: complete plan)

## Files Created/Modified
- `src/main/resources/db/migration/V28__harden_sanction_integrity.sql` - backfill, composite primary key, NOT NULL owner, owner index, open-BAN unique index
- `src/main/kotlin/com/catspell/api/moderation/model/BannedEmail.kt` - `BannedEmailId` and `@IdClass` composite identity
- `src/main/kotlin/com/catspell/api/moderation/model/BannedEmailRepository.kt` - ON CONFLICT (email_hash, source_sanction_id), `existsByEmailHash`
- `src/main/kotlin/com/catspell/api/moderation/service/BannedEmailService.kt` - `isDenied` by hash existence, per-owner KDocs (signatures unchanged)
- `src/test/.../SanctionDenylistOwnershipIntegrationTest.kt` - 10 tests on the default schema
- `src/test/.../BannedEmailV28UpgradeTest.kt` - plain JUnit Flyway-API upgrade tests
- `src/test/.../UserSanctionMigrationTest.kt`, `BannedEmailServiceTest.kt` - updated key assertions plus tracer and index tests

## Decisions Made
- Per-sanction rows over re-pointing on release (the review's smaller route); SanctionService and AuthService needed no edit.
- All-zero UUID backfill for any unowned legacy row so it is permanent.

## Deviations from Plan

None - plan executed exactly as written. (A trivial Kotlin nullability fix, `filterNotNull()` on a JDBC UUID list, was made inside Task 2 before its commit.)

## Issues Encountered
None. SanctionService.kt and AuthService.kt were not edited; V27 and build.gradle.kts are unchanged.

## Known Stubs
None.

## Threat Flags
None - no new endpoints, auth paths or trust-boundary surface beyond the plan's threat model.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 12 can build the `ban()` serialization on top of `uq_user_sanctions_open_ban`.
- Phase 22's reports migration must take the next free version after V28.

## Self-Check: PASSED

- Created files exist: V28 migration, SanctionDenylistOwnershipIntegrationTest, BannedEmailV28UpgradeTest.
- Commits b01b692, ea7a8ac, c261a6d are on the branch.
- Targeted suites green: UserSanctionMigrationTest (16), BannedEmailServiceTest (7), SanctionServiceIntegrationTest (14), SanctionDenylistOwnershipIntegrationTest (10), BannedEmailV28UpgradeTest (2); SanctionAuthEnforcementIntegrationTest and SanctionMatchSemanticsIntegrationTest passed in the Task 1 run.

---
*Phase: 20-sanction-enforcement*
*Completed: 2026-12-12*
