# Roadmap: Cat Spell Backend

## Milestones

- ✅ **v1.0 MVP Backend** — Phases 1-6 (shipped 2026-06-16)
- ✅ **v1.1 Mixed Discovery** — Phase 7 (shipped 2026-06-23)
- ✅ **v2.0 Push Notifications** — Phases 8-9 (shipped 2026-07-30)
- ✅ **v2.1 Account Recovery & Email Verification** — Phases 10-12 (shipped 2026-08-24)
- ✅ **v2.2 Safety, Moderation & Gated Access** — Phases 13-18 (shipped 2026-10-05) — [archive](milestones/v2.2-ROADMAP.md)
- 🚧 **v2.3 Admin Moderation** — Phases 19-23 (in progress)

## Phases

<details>
<summary>✅ v1.0 MVP Backend (Phases 1-6) — SHIPPED 2026-06-16</summary>

- [x] Phase 1: Foundation & Auth (3/3 plans) — completed 2025-06-09
- [x] Phase 2: User Profiles & Photos (2/2 plans) — completed 2026-06-11
- [x] Phase 3: Cat Profiles (2/2 plans) — completed 2026-06-12
- [x] Phase 4: Discovery & Matching (2/2 plans) — completed 2026-06-15
- [x] Phase 5: Real-Time Chat (2/2 plans) — completed 2026-06-15
- [x] Phase 6: API Polish & Integration Tests (2/2 plans) — completed 2026-06-16

</details>

<details>
<summary>✅ v1.1 Mixed Discovery (Phase 7) — SHIPPED 2026-06-23</summary>

- [x] Phase 7: Mixed Discovery Feed (2/2 plans) — completed 2026-06-23

</details>

<details>
<summary>✅ v2.0 Push Notifications (Phases 8-9) — SHIPPED 2026-07-30</summary>

- [x] Phase 8: Push Delivery Foundation (3/3 plans) — completed 2026-07-17
- [x] Phase 9: Notification Triggers & Smart Delivery (3/3 plans) — completed 2026-07-29

_Full phase details: `.planning/milestones/v2.0-ROADMAP.md`_

</details>

<details>
<summary>✅ v2.1 Account Recovery & Email Verification (Phases 10-12) — SHIPPED 2026-08-24</summary>

- [x] Phase 10: Password Recovery (4/4 plans) — completed 2026-08-08
- [x] Phase 11: Email Verification (5/5 plans) — completed 2026-08-12
- [x] Phase 12: Account Credentials (5/5 plans) — completed 2026-08-19

_Full phase details: `.planning/milestones/v2.1-ROADMAP.md`_

</details>

<details>
<summary>✅ v2.2 Safety, Moderation & Gated Access (Phases 13-18) — SHIPPED 2026-10-05</summary>

- [x] Phase 13: Blocking & Unmatch (4/4 plans) — completed 2026-09-25
- [x] Phase 14: Report a User (4/4 plans) — completed 2026-09-28
- [x] Phase 15: Age Verification (2/2 plans) — completed 2026-09-29
- [x] Phase 16: Invite-Only Access & Referral (4/4 plans) — completed 2026-10-01
- [x] Phase 17: Waitlist / Landing-Page API (9/9 plans) — completed 2026-10-02
- [x] Phase 18: Address tech debt: post-block redelivery + waitlist review warnings (12/12 plans) — completed 2026-10-05

_Full phase details: `.planning/milestones/v2.2-ROADMAP.md`_

</details>

### 🚧 v2.3 Admin Moderation (In Progress)

**Milestone Goal:** Operators can moderate reported users and uploaded photos through separate admin accounts, replacing email-only reports and the shared `X-Admin-Token`.

**Phase Numbering:**
- Integer phases (19, 20, 21): Planned milestone work, continuing from Phase 18
- Decimal phases (19.1, 19.2): Urgent insertions (marked with INSERTED)

- [x] **Phase 19: Admin Identity & Audit** - Separate admin accounts with TOTP login, short-lived rotating sessions, an append-only audit log, and the shared admin token retired (completed 2026-12-11)
- [x] **Phase 20: Sanction Enforcement** - Suspended and banned users are locked out of login, live sessions, discovery, matches, chat and push (completed 2026-12-12)
- [x] **Phase 21: Admin Actions & User Notices** - Admins suspend, ban, lift, warn and remove photos with a reason, and affected users are told why (completed 2026-12-13)
- [x] **Phase 22: Reports Triage** - Reports become a claimable, filterable queue grouped by reported user, including reports on a specific photo (completed 2026-12-15)
- [x] **Phase 23: Photo Review Queue** - Photos stay visible on upload and are reviewed afterward by admins, reported photos first (completed 2026-12-16)
- [x] **Phase 23.1: Address tech debt: email-change vs sanction race (INSERTED)** - Email-change confirm serializes with admin ban, suspend and lift (users-row lock first, open sanctions read from the database), and lift takes the same lock (completed 2026-12-18)

## Phase Details

### Phase 19: Admin Identity & Audit

**Goal**: Operators sign in with their own credentials and a TOTP second factor, hold short-lived rotating sessions, and every admin login and mutation leaves a tamper-resistant audit record, with the shared `X-Admin-Token` gone.
**Depends on**: Phase 18 (shipped v2.2 codebase: `AdminTokenFilter`, rate-limit infrastructure, `EmailSender` seam)
**Requirements**: ADM-01, ADM-08, ADM-09, ADM-10, ADM-11, ADM-12, ADM-13
**Success Criteria** (what must be TRUE):
  1. On startup the first admin is created from environment variables (restarting creates no duplicate), and that admin can log in with password plus a TOTP code; a password alone, a wrong code, or a replayed code does not produce a session.
  2. An app-user JWT is rejected on every admin route and an admin JWT is rejected on every user route; repeated failed admin logins are rate-limited and then lock the account out.
  3. An admin session is a 15-minute access token plus a rotating refresh token capped at 8 hours absolute; disabling an admin makes their very next request fail.
  4. The invite-issuance and waitlist operator endpoints work at their existing URLs with an admin JWT, and the old `X-Admin-Token` header no longer grants access anywhere.
  5. Every admin login (success or failure) and every admin mutation writes an append-only audit row in the same transaction, and actions that moderate users or content are rejected without a reason; an admin can list and filter the audit log, and audit rows cannot be updated or deleted.

**Plans**: 16/16 plans complete

Plans:
**Wave 1**
- [x] 19-01-PLAN.md — V26 migration, append-only audit table with triggers, entities, atomic claim queries, audit writer
- [x] 19-02-PLAN.md — TOTP (RFC 6238), AES-GCM secret cipher and password primitives
- [x] 19-03-PLAN.md — Admin rate-limit families and shared client-IP resolver

**Wave 2** *(blocked on Wave 1 completion)*
- [x] 19-04-PLAN.md — Admin JWT foundation, configuration block and shared test support

**Wave 3** *(blocked on Wave 2 completion)*
- [x] 19-05-PLAN.md — Order-1 admin security chain, live-session filter and deny-by-default CORS
- [x] 19-08-PLAN.md — Idempotent first-admin bootstrap and env-triggered TOTP recovery

**Wave 4** *(blocked on Wave 3 completion)*
- [x] 19-06-PLAN.md — Invite and waitlist operator endpoints on admin JWT with mandatory reason and audit
- [x] 19-09-PLAN.md — Password login step with lockout and failure audit
- [x] 19-13-PLAN.md — Audit log list with filters and keyset pagination

**Wave 5** *(blocked on Wave 4 completion)*
- [x] 19-10-PLAN.md — TOTP verification, first-login enrollment and session issuance
- [x] 19-11-PLAN.md — Forced and self-service password change
- [x] 19-12-PLAN.md — Admin account management API (create, disable, enable, reset, unlock)

**Wave 6** *(blocked on Wave 5 completion)*
- [x] 19-07-PLAN.md — Retire the shared operator token and migrate the legacy-header tests
- [x] 19-14-PLAN.md — Refresh rotation with reuse detection, 8-hour cap and logout

**Wave 7** *(blocked on Wave 6 completion)*
- [x] 19-15-PLAN.md — End-to-end flow, credential-isolation sweep and audit coverage sweep
- [x] 19-16-PLAN.md — Configuration and OpenAPI documentation, runbooks and cutover note

### Phase 20: Sanction Enforcement

**Goal**: A suspended or banned user is locked out everywhere on the user side (login, existing sessions, live chat, and every path by which another user could see or reach them) before any admin endpoint can create a sanction.
**Depends on**: Phase 19 (sanction rows reference the admin identity tables)
**Requirements**: SANC-02, SANC-03, SANC-04, SANC-05, SANC-06
**Success Criteria** (what must be TRUE):
  1. A user with an active suspension or ban cannot log in or refresh; they get `403 ACCOUNT_SUSPENDED` or `ACCOUNT_BANNED` with the end date and a reason code, and their refresh tokens are revoked when the sanction is applied (a sanctioned refresh never looks like token theft).
  2. A sanctioned user's already-issued access token and open STOMP session stop working promptly, without waiting for the 1-hour token expiry; their chat SEND and SUBSCRIBE attempts are rejected.
  3. A sanctioned user does not appear in the discovery feed (cat and human cards), profile detail, swipes, chat, match lists or reconnect redelivery; other users get a pretend-not-exist 404, and no match or message push is sent to the sanctioned user.
  4. Banning a user ends their active matches; suspending keeps them dormant and they return when the suspension ends.
  5. A banned email address cannot register a new account.

**Plans**: 13/13 plans complete (4 gap-closure plans pending)

Plans:
**Wave 1**
- [x] 20-01-PLAN.md — V27 migration (user_sanctions, banned_emails), entities, active-sanction loader, denylist service, shared HTTP test fixtures

**Wave 2**
- [x] 20-02-PLAN.md — AccountAccessGate (Caffeine), SanctionService suspend/ban/lift with AFTER_COMMIT eviction, InteractionPolicy

**Wave 3** *(blocked on Wave 2 completion)*
- [x] 20-03-PLAN.md — 403 ACCOUNT_* body, login/refresh/register/confirm-email-change enforcement, JWT filter gate
- [x] 20-04-PLAN.md — STOMP forced session close (failing-first) and CONNECT/SEND/SUBSCRIBE gating
- [x] 20-05-PLAN.md — Feed SQL twin in both UNION branches, profile and swipe pretend-not-exist guards
- [x] 20-06-PLAN.md — Chat and match enforcement, conversation/match list filtering, reconnect redelivery suppression
- [x] 20-07-PLAN.md — Push suppression for sanctioned users with device tokens retained

**Wave 4** *(blocked on Wave 3 completion)*
- [x] 20-08-PLAN.md — Visibility matrix, route sweep and lifecycle semantics acceptance tests

**Wave 5** *(blocked on Wave 4 completion)*
- [x] 20-09-PLAN.md — CONFIGURATION, API and OpenAPI documentation with a drift test; phase gate

**Gap closure** *(code-review warnings WR-01 to WR-03; WR-04 accepted, D-06 stays)*

**Gap wave 1**
- [x] 20-10-PLAN.md — Email-change denylist guards in change-email and confirm-email-change (WR-01)
- [x] 20-11-PLAN.md — V28 migration: per-sanction denylist ownership (WR-03) and open-BAN unique index (WR-02 database guarantee)

**Gap wave 2** *(blocked on gap wave 1 completion)*
- [x] 20-12-PLAN.md — ban() serialized per user by a row lock; concurrent-ban race tests (WR-02)

**Gap wave 3** *(blocked on gap wave 2 completion)*
- [x] 20-13-PLAN.md — OpenAPI, API and CONFIGURATION documentation plus drift guard for the gap closure; phase gate

### Phase 21: Admin Actions & User Notices

**Goal**: Admins can suspend, ban, lift, warn and remove photos with a mandatory reason, and each affected user is told what happened and how to contest it, without the reporter ever being revealed.
**Depends on**: Phase 19 (admin auth, audit writer), Phase 20 (enforcement must exist before any suspend endpoint)
**Requirements**: SANC-01, SANC-07, ADM-04, PHOTO-04, ADM-06, NOTE-02
**Success Criteria** (what must be TRUE):
  1. An admin can suspend a user for a finite period, ban a user permanently, and lift either, each with a required reason; sanctions take effect immediately per Phase 20, are stored append-only (lifting adds a record, nothing is hard-deleted), and each leaves an audit row.
  2. An admin can warn a user, which sends a notice and writes an audit entry but changes nothing about the user's access.
  3. An admin can remove a user photo or cat photo; it disappears from every surface including all renditions, its public URLs stop resolving, the originals are preserved in a private quarantine (cleanup retried after commit), and the removed photo no longer counts toward the user's upload cap.
  4. After a photo removal, warning, suspension or ban, the affected user receives an email (plus push where device tokens exist) stating the reason and how to contest it, with no reporter identity anywhere in it.
  5. Notices send asynchronously after commit: a failing email or push never rolls back the sanction or the removal.

**Plans**: TBD
- [x] 21-01-PLAN.md
- [x] 21-02-PLAN.md
- [x] 21-03-PLAN.md
- [x] 21-04-PLAN.md
- [x] 21-05-PLAN.md
- [x] 21-06-PLAN.md

### Phase 22: Reports Triage

**Goal**: Admins work user reports as a queue (grouped by reported user, filterable by status, claimable without collisions, closed with a recorded outcome), and users can report a specific photo into the same queue.
**Depends on**: Phase 21 (resolving a report records the action taken, using the admin actions)
**Requirements**: ADM-03, RPT-02, RPT-03, ADM-07
**Success Criteria** (what must be TRUE):
  1. An admin can list reports grouped by reported user and filter them by `OPEN`, `IN_REVIEW` and `RESOLVED`; every report that existed before this phase shows as `OPEN`.
  2. An admin can claim a report; when two admins claim the same report at once exactly one succeeds, and resolving it records which action was taken.
  3. An admin can dismiss a report or bulk-resolve several at once, and the reporter's identity is hidden by default and shown only through an explicit reveal that writes an audit row.
  4. A user can report a specific photo (user photo or cat photo), and that report appears in the same triage queue.

**Plans**: 6/6 plans complete
**Wave 1**
- [x] 22-01-PLAN.md — V30 migration, claim path end to end, six audit actions, grouped-list SQL spike (wave 1)

**Wave 2** *(blocked on Wave 1 completion)*
- [x] 22-02-PLAN.md — release, stale-claim takeover with configured TTL, lifecycle races (wave 2)
- [x] 22-03-PLAN.md — photo reports: POST /api/reports/photos, shared rate limit, ACTIVE-only guards (wave 2)
- [x] 22-04-PLAN.md — grouped queue, status filter, keyset paging, per-user detail, no reporter fields (wave 2)

**Wave 3** *(blocked on Wave 2 completion)*
- [x] 22-05-PLAN.md — resolve, dismiss, bulk resolve, outcome references, report link on warn/suspend/ban (wave 3)

**Wave 4** *(blocked on Wave 3 completion)*
- [x] 22-06-PLAN.md — audited reporter reveal, end-to-end canary, OpenAPI and operator docs (wave 4)

### Phase 23: Photo Review Queue

**Goal**: Photos go live the moment they are uploaded and are reviewed afterward: admins work one queue of not-yet-reviewed user and cat photos, with reported photos first.
**Depends on**: Phase 21 (removal action), Phase 22 (photo reports drive the queue ordering)
**Requirements**: ADM-02, PHOTO-02
**Success Criteria** (what must be TRUE):
  1. A newly uploaded user or cat photo is visible to other users immediately and also appears in the admin review queue, which lists both photo types together.
  2. Photos with an open report are listed ahead of unreported photos, and the queue depth is exposed as a metric.
  3. An admin can approve a photo and it leaves the queue; photos that existed before deploy start as approved, so the queue begins empty rather than flooded.
  4. An admin can remove a photo directly from the queue (using the Phase 21 removal) and it leaves the queue.

**Plans**: 5/5 plans complete
**Wave 1**
- [x] 23-01-PLAN.md — metrics exposure and admin-chain access for /actuator/metrics, Wave 0 MeterRegistry spike (wave 1)
- [x] 23-02-PLAN.md — V31 review columns (legacy rows APPROVED), confirm-upload entry for user and cat photos, upgrade test (wave 1)

**Wave 2** *(blocked on Wave 1 completion)*
- [x] 23-03-PLAN.md — GET /api/admin/photos/review-queue: unified keyset queue, reported first, type filter, docs guards (wave 2)

**Wave 3** *(blocked on Wave 2 completion)*
- [x] 23-04-PLAN.md — POST /api/admin/photos/{type}/{photoId}/approve, PHOTO_APPROVED audit, optional-reason guard exemption (wave 3)

**Wave 4** *(blocked on Wave 3 completion)*
- [x] 23-05-PLAN.md — cached photo.review.queue.depth gauge, refresh job, config keys, docs, phase gate (wave 4)

## Progress

**Execution Order:**
Phases execute in numeric order: 19 → 20 → 21 → 22 → 23

| Phase | Milestone | Plans Complete | Status | Completed |
|-------|-----------|----------------|--------|-----------|
| 1. Foundation & Auth | v1.0 | 3/3 | ✅ Complete | 2025-06-09 |
| 2. User Profiles & Photos | v1.0 | 2/2 | ✅ Complete | 2026-06-11 |
| 3. Cat Profiles | v1.0 | 2/2 | ✅ Complete | 2026-06-12 |
| 4. Discovery & Matching | v1.0 | 2/2 | ✅ Complete | 2026-06-15 |
| 5. Real-Time Chat | v1.0 | 2/2 | ✅ Complete | 2026-06-15 |
| 6. API Polish & Integration Tests | v1.0 | 2/2 | ✅ Complete | 2026-06-16 |
| 7. Mixed Discovery Feed | v1.1 | 2/2 | ✅ Complete | 2026-06-23 |
| 8. Push Delivery Foundation | v2.0 | 3/3 | ✅ Complete | 2026-07-17 |
| 9. Notification Triggers & Smart Delivery | v2.0 | 3/3 | ✅ Complete | 2026-07-29 |
| 10. Password Recovery | v2.1 | 4/4 | ✅ Complete | 2026-08-08 |
| 11. Email Verification | v2.1 | 5/5 | ✅ Complete | 2026-08-12 |
| 12. Account Credentials | v2.1 | 5/5 | ✅ Complete | 2026-08-19 |
| 13. Blocking & Unmatch | v2.2 | 4/4 | ✅ Complete | 2026-09-25 |
| 14. Report a User | v2.2 | 4/4 | ✅ Complete | 2026-09-28 |
| 15. Age Verification | v2.2 | 2/2 | ✅ Complete | 2026-09-29 |
| 16. Invite-Only Access & Referral | v2.2 | 4/4 | ✅ Complete | 2026-10-01 |
| 17. Waitlist / Landing-Page API | v2.2 | 9/9 | ✅ Complete | 2026-10-02 |
| 18. Address tech debt: post-block redelivery + waitlist review warnings | v2.2 | 12/12 | ✅ Complete | 2026-10-05 |
| 19. Admin Identity & Audit | v2.3 | 16/16 | Complete    | 2026-12-11 |
| 20. Sanction Enforcement | v2.3 | 13/13 | Complete    | 2026-12-12 |
| 21. Admin Actions & User Notices | v2.3 | 6/6 | Complete    | 2026-12-13 |
| 22. Reports Triage | v2.3 | 6/6 | Complete    | 2026-12-15 |
| 23. Photo Review Queue | v2.3 | 5/5 | Complete    | 2026-12-16 |
| 23.1. Address tech debt: email-change vs sanction race (INSERTED) | v2.3 | 3/3 | Complete    | 2026-12-18 |

---
*Roadmap created: 2025-06-09*
*Last updated: 2026-12-10 — v2.3 Admin Moderation roadmap created (Phases 19-23, 24/24 requirements mapped)*

### Phase 23.1: Address tech debt: email-change vs sanction race (INSERTED)

**Goal:** Fix CR-01 so `AuthService.confirmEmailChange` serializes with admin ban, suspend and lift (users-row `lockById` first, open sanctions read from the database instead of the 60 s cached `AccountAccessGate`), and close WR-01 (`SanctionService.lift` takes the same lock), with forced-interleaving race tests for confirm-vs-ban, confirm-vs-lift and lift-vs-ban (source: v2.3 milestone audit tech debt, phase 20)
**Requirements**: TBD
**Depends on:** Phase 23
**Plans:** 3/3 plans complete

Plans:
**Wave 1**
- [x] 23.1-01-PLAN.md — CR-01: lock-first, database-read `confirmEmailChange`; stale-cache and forced-interleaving confirm-vs-ban / confirm-vs-lift tests

**Wave 2** *(blocked on Wave 1 completion)*
- [x] 23.1-02-PLAN.md — WR-01: lock-first `SanctionService.lift`; lift-vs-ban forced interleavings; unknown-user behavior as a separate task

**Wave 3** *(blocked on Wave 2 completion)*
- [x] 23.1-03-PLAN.md — Docs: lock-contract Javadoc and Phase 20 review disposition closed
