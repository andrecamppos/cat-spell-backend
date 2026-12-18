---
gsd_state_version: "1.0"
milestone: v2.3
milestone_name: Admin Moderation
current_phase: "23.1"
current_phase_name: "Address tech debt: email-change vs sanction race (INSERTED)"
status: verifying
stopped_at: Completed 23.1-03-PLAN.md
last_updated: "2026-12-18T12:38:35.241Z"
last_activity: 2026-12-18
last_activity_desc: Phase 23.1 execution resumed (wave continue)
state_head: 18c80d53ee9c037866f4796e11057bca10408cc8
progress:
  total_phases: 6
  completed_phases: 5
  total_plans: 49
  completed_plans: 49
  percent: 83
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-12-10 after v2.3 milestone start)

**Core value:** Cat-preferred discovery — cat cards for cat owners, human cards for cat lovers without cats.
**Current focus:** Phase 23.1 — Address tech debt: email-change vs sanction race (INSERTED)

## Current Position

Phase: 23.1 (Address tech debt: email-change vs sanction race (INSERTED)) — EXECUTING
Plan: 3 of 3
Status: Phase complete — ready for verification
Last activity: 2026-12-18 — Phase 23.1 execution resumed (wave continue)

Progress: [████████░░] 83%

## Milestone History

- v1.0 MVP Backend — shipped 2026-06-16 (`.planning/milestones/v1.0-ROADMAP.md`)
- v1.1 Mixed Discovery — shipped 2026-06-23 (`.planning/milestones/v1.1-ROADMAP.md`)
- v2.0 Push Notifications — shipped 2026-07-30 (`.planning/milestones/v2.0-ROADMAP.md`)
- v2.1 Account Recovery & Email Verification — shipped 2026-08-24 (`.planning/milestones/v2.1-ROADMAP.md`)
- v2.2 Safety, Moderation & Gated Access — shipped 2026-10-05, override closeout (`.planning/milestones/v2.2-ROADMAP.md`); 6 phases (13-18), 35 plans, 511 tests, 21,328 LOC Kotlin

## Performance Metrics

v2.3 execution metrics start empty. v2.2 per-plan metrics are archived with the milestone.

| Plan | Duration | Tasks | Files |
|------|----------|-------|-------|
| - | - | - | - |
| Phase 19 P01 | 12 min | 3 tasks | 14 files |
| Phase 19 P02 | 12 min | 3 tasks | 7 files |
| Phase 19 P03 | 10 min | 3 tasks | 7 files |
| Phase 19 P04 | 25 min | 3 tasks | 14 files |
| Phase 19 P05 | 30 min | 3 tasks | 10 files |
| Phase 19 P08 | 22min | 3 tasks | 2 files |
| Phase 19 P06 | 27 min | 3 tasks | 6 files |
| Phase 19 P09 | 19 min | 3 tasks | 9 files |
| Phase 19 P13 | 13 min | 3 tasks | 4 files |
| Phase 19 P10 | 55 min | 3 tasks | 7 files |
| Phase 19 P11 | 35 min | 3 tasks | 4 files |
| Phase 19 P12 | 22 min | 3 tasks | 6 files |
| Phase 19 P07 | 78 min | 3 tasks | 14 files |
| Phase 19 P14 | 45 min | 3 tasks | 4 files |
| Phase 19 P15 | 100min | 3 tasks | 4 files |
| Phase 19 P16 | 80 min | 3 tasks | 3 files |
| Phase 20 P01 | 13 min | 3 tasks | 12 files |
| Phase 20 P02 | 17 min | 3 tasks | 12 files |
| Phase 20 P03 | 45 min | 3 tasks | 7 files |
| Phase 20 P04 | 14 min | 2 tasks | 10 files |
| Phase 20 P05 | 14 min | 2 tasks | 4 files |
| Phase 20 P06 | 16 min | 2 tasks | 5 files |
| Phase 20 P07 | 5 min | 2 tasks | 3 files |
| Phase 20 P08 | 40 min | 2 tasks | 3 files |
| Phase 20 P09 | 36 min | 2 tasks | 4 files |
| Phase 20 P10 | 9 min | 2 tasks | 3 files |
| Phase 20 P11 | 9 min | 3 tasks | 8 files |
| Phase 20 P12 | 25 min | 2 tasks | 5 files |
| Phase 20 P13 | 5 min | 2 tasks | 4 files |
| Phase 21 P01 | 28 min | 3 tasks | 14 files |
| Phase 21 P02 | 31 min | 3 tasks | 16 files |
| Phase 21 P03 | 47 min | 3 tasks | 10 files |
| Phase 21 P04 | 36 min | 3 tasks | 16 files |
| Phase 21 P05 | 29 min | 3 tasks | 19 files |
| Phase 21 P06 | 24 min | 3 tasks | 5 files |
| Phase 22 P01 | 42 min | 3 tasks | 18 files |
| Phase 22 P02 | 75min | 3 tasks | 11 files |
| Phase 22 P03 | 60min | 3 tasks | 10 files |
| Phase 22 P04 | 39 min | 3 tasks | 5 files |
| Phase 22 P05 | 40 min | 3 tasks | 12 files |
| Phase 22 P06 | 69 min | 3 tasks | 9 files |
| Phase 23 P01 | 12 min | 2 tasks | 8 files |
| Phase 23 P02 | 13 min | 3 tasks | 9 files |
| Phase 23 P03 | 38 min | 3 tasks | 8 files |
| Phase 23 P04 | 30 min | 3 tasks | 9 files |
| Phase 23 P05 | 10min | 3 tasks | 8 files |
| Phase 23.1 P01 | 21 min | 3 tasks | 4 files |
| Phase 23.1 P02 | 26 min | 3 tasks | 3 files |
| Phase 23.1 P03 | 46 min | 2 tasks | 3 files |

## Accumulated Context

### Roadmap Evolution

- 2026-12-10: v2.3 roadmap created — Phase 19 (Admin Identity & Audit), 20 (Sanction Enforcement), 21 (Admin Actions & User Notices), 22 (Reports Triage), 23 (Photo Review Queue). All 24 v2.3 requirements mapped. MFA (ADM-10) folded into Phase 19 so the login contract is stable before any operator panel is built; enforcement (20) deliberately precedes the first suspend endpoint (21).
- 2026-10-03: Phase 18 added — Address tech debt: post-block redelivery + waitlist review warnings
- 2026-09-24: v2.2 roadmap created — Phases 13-17, 20 requirements mapped
- 2026-08-07: v2.1 roadmap completed — Phases 10-12, 19 requirements mapped
- Phase 23.1 inserted after Phase 23: Address tech debt: email-change vs sanction race (URGENT)

### Decisions

- v2.2 and earlier decisions are recorded in PROJECT.md Key Decisions and in archived phase SUMMARYs.
- v2.3 research resolutions (see `.planning/research/SUMMARY.md`): migrations start at V26; single admin role (role column defaulting to `ADMIN`); sanctions live only in `user_sanctions` (suspension `ends_at` NOT NULL, indefinite means ban); device tokens kept on sanction (notice push needs them), match/message pushes gated instead; audit `details` is TEXT, not jsonb.
- [Phase 19]: [19-01] AdminAuditLogRepository extends the bare Repository marker (save/findById/count only); GENERATED ALWAYS AS IDENTITY audit id and dollar-quoted trigger body both validated under Flyway; row-lock and @Modifying admin repository methods require a caller-provided read-write transaction
- [Phase 19]: [19-02] TOTP hand-rolled on javax.crypto.Mac; TOTP secret at rest via AesBytesEncryptor GCM (no AesGcmBytesEncryptor, no AAD residual accepted); AdminPasswordService keeps a private BCryptPasswordEncoder(12), not a PasswordEncoder bean
- [Phase 19]: [19-03] Admin throttle is two per-IP families (ADMIN_AUTH for /api/admin/auth/* via admin-capacity, ADMIN_API for the rest via admin-api-capacity default 120); OPTIONS on /api/admin exempt; bare /api/admin/auth belongs to API family; ClientIpResolver bean shared with audit metadata
- [Phase 19]: [19-04] AdminJwtService: separate HS512 key (app.admin.jwt-secret, must differ from jwt.secret), issuer catspell-admin, audiences catspell-admin-api/-challenge; strict now<exp enforced by the service; exp = min(iat+15m, session expiry) truncated down; startup fails with fixed value-free messages
- [Phase 19]: [19-05] Admin chain order 1 with inline non-bean AdminJwtAuthenticationFilter and per-request live admin/session lookup; user chain order 2 denies /api/admin/**; blank admin CORS allowlist registers an empty deny-all CorsConfiguration so preflights answer 403 (Spring otherwise answers 200 with no headers)
- [Phase 19]: 19-08: Env recovery covers TOTP only; password recovery needs another admin's reset (D-04)
- [Phase 19]: 19-08: Bootstrap skips hashing when admins is non-empty; atomic insert still guards the race
- [Phase 19]: 19-06: audited-mutation facade (AdminOperatorActions) wraps unchanged services plus MANDATORY audit write in one transaction; business rejections write no audit row (A8)
- [Phase 19]: 19-09: Locked accounts return the identical generic 401; lock visible only in audit details. Correct password alone never resets counters (only completed second step does)
- [Phase 19]: 19-09: Login failures return a sealed LoginResult; the controller throws the 401 after commit so counters and audit rows persist
- [Phase 19]: [19-13] Audit list: keyset on identity id desc with v1:<id> canonical cursor; from/to parsed from raw strings (empty is 400); date bounds rounded up to the microsecond; any live admin may read, reads not audited
- [Phase 19]: 19-10: TOTP challenge state is re-derived from the admin row; state mismatches (disabled, locked, must-change, enrolled vs enrolling) are audited as ADMIN_TOTP_FAILED without touching counters, wrong or replayed codes share the password counter
- [Phase 19]: 19-10: unparseable, expired or wrong-purpose challenges and unknown admin ids write no audit row because no account can be named
- [Phase 19]: 19-11: Blank challengeToken selects self-service mode (needs access-token principal); non-blank selects forced mode. Anonymous, unparseable and wrong-purpose challenges write no audit row; disabled, locked and cleared-flag accounts write a FAILURE row without touching counters
- [Phase 19]: 19-11: Refresh rejection after a password change relies on session revoked_at (rows are not deleted); plan 19-14 refresh must refuse tokens of revoked sessions
- [Phase 19]: [19-12] Admin management: disable locks every enabled admin in id order before the last-active guard, then checks the actor is still active; business rejections roll back and write no audit row; self-action refused for all five target actions
- [Phase 19]: [19-12] Create trims, lowercases and shape-checks the email in the service (no @Email on the DTO); the mutual-disable loser is 409 LAST_ACTIVE_ADMIN or 401 when the winner committed before its filter check
- [Phase 19]: Kept the invite and waitlist deny-by-default test classes, repurposed to prove the retired X-Admin-Token header (or no header) is 401 since no config switch remains
- [Phase 19]: Credential-less admin 401 carries detail 'Authentication required' while a garbage bearer carries 'Not authorized'; tests assert each real body and compare unknown vs existing route bodies for enumeration safety
- [Phase 19]: [19-14] Refresh claims the token atomically before any row read; reuse revokes only its session (REFRESH_REUSE) with one audit row written only when the revoke changed a row; refusals are a sealed value and the controller throws the 401 after commit
- [Phase 19]: [19-14] Successful refreshes are not audited (RESEARCH question 4); a claimed token stays consumed even when its session turns out not live, so a later replay is a no-op rather than a spurious reuse row
- [Phase 19]: 19-15: sweeps derive routes from RequestMappingHandlerMapping; mutating admin routes must appear in the audit coverage table (equality enforced); signature tamper alters first signature char
- [Phase 19]: [19-16] Docs consistency test compares the documented admin route set to the expected 16 by equality; OpenAPI 3.1 uses type arrays for nullable; the two admin secrets documented as required in every environment (no default)
- [Phase 20]: [20-01] banned_emails stores only SHA-256 hex of the WaitlistEmailNormalizer-normalized email; user_sanctions.user_id has no cascade; reason_code is enum-only (no CHECK); active boundary is strict ends_at > :now supplied by the Clock
- [Phase 20]: 20-02: gate expiry decided at read time from the Clock; strongest-row order is BAN, latest ends_at, newest starts_at, larger id
- [Phase 20]: 20-02: ban is idempotent (returns existing open BAN); lift clears all open rows and releases the denylist row (A3); InteractionPolicy depends on BlockRepository to avoid a MatchService cycle
- [Phase 20]: 20-03: 403 body keys title/status/detail/code/reasonCode/suspendedUntil are the client contract; ban omits suspendedUntil; no free-text reason ever exposed
- [Phase 20]: 20-03: SANCTION_EXEMPT_PATH_PREFIXES is an empty named constant (no user logout endpoint, A4); DELETE /api/devices/{deviceId} is gated
- [Phase 20]: 20-03: confirm-email-change under an active BAN denies the new address under the same sanction id; suspensions deny nothing
- [Phase 20]: A8 confirmed: raw WebSocketSession.close from the committing thread ends the STOMP session; restricted STOMP frames are dropped by returning null from preSend, never by throwing
- [Phase 20]: 20-05: feed filters sanctioned candidates in SQL in both UNION branches with Clock-fed :now (strict ends_at > now); requester not filtered in SQL
- [Phase 20]: [20-06] ChatService swaps BlockService for InteractionPolicy keeping 404 texts; lists filter restricted peers via one restrictedAmong call preserving order; redelivery returns 0 for restricted recipient and marks restricted senders' messages delivered (A1)
- [Phase 20]: [20-07] PushNotificationService gates on AccountAccessGate: notifyMessage skips for restricted recipient or sender, notifyMatch skips if any participant restricted; device tokens never mutated, gate errors fail closed via the listener try/catch
- [Phase 20]: [20-08] Hidden history is compared to the blocked/ended-conversation 404, not a random conversation id (non-participant id answers 400 in existing code)
- [Phase 20]: [20-08] Denylist survival proven via TRUNCATE users CASCADE (no cascade on user_sanctions); lift-then-register lifts before truncating
- [Phase 20]: [20-09] Docs state plan defaults as current behavior (empty logout exemption A4, login check before unverified-email, refresh 403 not 401, single-instance gate A11); no apply or lift endpoint documented; SanctionDocsConsistencyTest guards placeholders, codes and reason codes
- [Phase 20]: WR-01: change-email denylist guard placed before existsByEmail so 403 ACCOUNT_BANNED is never masked by 409; denied confirm leaves the token unconsumed
- [Phase 20]: 20-11: banned_emails rows owned per sanction (key = email_hash + source_sanction_id, isDenied by hash existence); V28 also ships uq_user_sanctions_open_ban
- [Phase 20]: 20-12: ban() serialized per user by users-row FOR NO KEY UPDATE lock plus V28 index backstop (not catch-the-violation); suspend and lift unlocked
- [Phase 20]: 20-13: register docs and 403 untouched (D-06, WR-04 accepted); API.md gets one email-change bullet instead of new route sections
- [Phase 21]: V29 carries the whole Phase 21 schema (warnings plus photo removal columns and partial PENDING indexes) so the phase needs one migration
- [Phase 21]: Warnings are append-only history and never change access or escalate (D-06, D-07)
- [Phase 21]: 21-02: notice delivery is best effort (@Async AFTER_COMMIT, no outbox or retry); push carries reason label and appeal address only, email carries the escaped free text; notifyModerationNotice is the single exemption from the restricted-account push gate
- [Phase 21]: Plan 21-03: sanction actions take the per-user row lock first; no-op ban/lift and rejected actions return or throw before the audit write and notice publish (D-04, A2, A3)
- [Phase 21]: Photo removal rules live in one transition(): REMOVED is a 200 no-op, non-ACTIVE is 409 PHOTO_NOT_ACTIVE, ACTIVE is soft-removed with quarantine PENDING; audit and notice only from the wrapper
- [Phase 21]: Photo status and quarantine values are PhotoStatus and QuarantineState constants next to UserPhoto; removal never renumbers display_order or touches storage
- [Phase 21]: Quarantine copies every key before deleting any public key and tolerates only a NoSuchKey source answer; a missing quarantine bucket keeps public objects and the row PENDING
- [Phase 21]: Sweeper takes the oldest 50 PENDING rows per photo type per run after a 120 s grace; permanently failing rows are retried first (documented limit)
- [Phase 21]: Retention and illegal-content handling of quarantined originals is an open owner decision, documented in CONFIGURATION.md
- [Phase 21]: 21-06: owner delete of a REMOVED photo answers 404 before any storage or row change and renumbering skips REMOVED rows; no read path needed a fix, the hidden-everywhere matrix with positive controls guards them
- [Phase 22]: [22-01] Claim requires a mandatory reason; report state machine enforced by DB CHECKs (status, state, photo ref); reporter_id nullable ON DELETE SET NULL; all six report audit actions added up front so later plans never edit AdminAuditAction or the docs table
- [Phase 22]: [22-01] Group queue sort sentinel is the fixed instant 9999-12-31T00:00:00Z (not infinity); four constant native SQL variants avoid untyped NULL parameters
- [Phase 22]: 22-02: takeover stale cutoff comes from the injected Clock (claimed_at <= now - TTL); TTL app.report.claim-ttl-minutes default 240, fail-fast when not positive
- [Phase 22]: 22-02: holder may take over its own stale claim (refreshes claimed_at, audited); release/takeover audit details name only the reported user id
- [Phase 22]: 22-03: photo report reported user is the ACTIVE photo owner; hidden-pair check uses InteractionPolicy.isHidden literally so a suspended or banned owner's photos are 404 (D-12)
- [Phase 22]: 22-03: user and photo reports share one per-reporter rate-limit bucket; every rejecting guard runs before the token is consumed
- [Phase 22]: [22-04] Group cursor carries the exact sort key incl. the far-future sentinel; epoch micros computed from epochSecond/nano because ChronoUnit.MICROS.between overflows for year 9999
- [Phase 22]: [22-04] Queue status/cursor validated before DB access with fixed-message 400s; group aggregates always cover all statuses, detail filter applies per report; display names, category counts and restricted set fetched once per page
- [Phase 22]: [22-05] Resolve, dismiss and bulk share one locked path (ascending-id FOR UPDATE, validate every row and reference before the first write); unknown ids in bulk are the same 409 REPORT_NOT_RESOLVABLE, a single unknown id is 404
- [Phase 22]: [22-05] Outcome references must belong to the reported user (WARNED need not carry the report id; PHOTO_REMOVED must be a REMOVED photo and for a photo report the report's own photo); warn, suspend and ban accept an optional validated reportId, a ban on an already banned user links nothing
- [Phase 22]: Reporter reveal allowed for any signed-in admin on a report in any status without a claim; mandatory reason plus one identity-free audit row per call attribute every reveal
- [Phase 22]: Reveal audit details carry only reporterDeleted=true|false; a deleted reporter still writes the row and answers 200 with reporter null
- [Phase 23]: [23-01] Metrics actuator endpoint exposed (include health,metrics) and claimed by the admin JWT chain; no /actuator/** deny-all on the user chain
- [Phase 23]: [23-01] A2 resolved: MeterRegistry present in @SpringBootTest, no @AutoConfigureMetrics or new test dependency needed
- [Phase 23]: 23-02: column DEFAULT 'APPROVED' is the V31 backfill (no UPDATE); entities repeat it via @ColumnDefault for the create-drop test schema
- [Phase 23]: [Phase 23-03] Queue rows return rendition storage keys (s3Key, thumbnailS3Key, mediumS3Key), not URLs; no URL builder or config key (D-07 amended 2026-12-16) — Locked user decision; matches existing photo DTOs
- [Phase 23]: [Phase 23-03] photoType selects one of six constant SQL statements (3 scopes x cursor) and is never a bind parameter — Avoids untyped NULL parameters and keeps request text out of SQL
- [Phase 23]: [23-04] Approve reason is optional (D-08 over the ADM-12 mandatory-reason rule) via an explicit, stale-checked optionalReasonRoutes exemption; an applied approval always writes one PHOTO_APPROVED audit row — Locked product decision; the audit-coverage guard stays strict for every other route
- [Phase 23]: [23-04] Approving a REMOVED photo is 409 PHOTO_REMOVED (not a no-op); an already APPROVED photo is a 200 no-op keeping the first reviewer; PhotoReviewService has no report, notice or storage dependency — Approve must never resurrect a removed photo or touch reports (D-10)
- [Phase 23.1]: confirmEmailChange locks the users row first and reads the open BAN from user_sanctions inside the lock, never from the 60 s AccountAccessGate cache (CR-01)
- [Phase 23.1]: 23.1-02: SanctionService.lift takes the users-row lock itself (research Option A); lift of an unknown user throws ResourceNotFoundException like ban; suspend stays unlocked
- [Phase 23.1]: 23.1-03: users-row lock contract documented on lockById and ban Javadoc; CR-01 and WR-01 recorded fixed in 20-REVIEW-DISPOSITION.md

### Pending Todos

None yet.

### Blockers/Concerns

- ⚠️ [Phase 17] Before launch: confirm the production reverse-proxy shape (connect address, `X-Forwarded-For` append vs overwrite, bare-IP hops) and set `RATE_LIMIT_TRUSTED_PROXIES` + `WAITLIST_ALLOWED_ORIGINS` to match exactly (deferred UAT test 3)
- [Phase 19] PROJECT.md says Flyway runs through V24 but source shows V25 is the last migration; new migrations start at V26. Correct PROJECT.md at the next transition.
- [Phase 19] Spike before planning: JJWT `requireAudience`, TOTP library vs hand-rolled, `AesGcmBytesEncryptor` for the secret at rest. Decide whether invite/waitlist mutations need a reason or only moderation actions (ADM-12). Operator panel origin for admin CORS is still unknown.
- [Phase 20] Research needed: forced STOMP session close (spring-framework#23039; SEND/SUBSCRIBE gating is the floor), gate cache invalidation, native feed SQL query plan.
- [Phase 21] Research needed: S3 quarantine bucket and retry design, quarantine retention window, CSAM/illegal-content escalation duty (raise with owner), and what a removed last photo does to discovery eligibility. Jurisdiction decides whether appeals (deferred) become required.

### Quick Tasks Completed

| # | Description | Date | Commit | Directory |
|---|-------------|------|--------|-----------|
| 261123-j8f | Add 800px card rendition (catPhotoMedium/userPhotoMedium) to discovery feed with upload-time generation and backfill | 2026-11-23 | 33ace48 | [261123-j8f-add-800px-card-rendition-catphotomedium-](./quick/261123-j8f-add-800px-card-rendition-catphotomedium-/) |
| 261127-i7a | Fix Android push bugs (aps, channel/tag) | 2026-11-27 | 5d4c639 | [261127-i7a-fix-android-push-bugs-apns-aps-and-chann](./quick/261127-i7a-fix-android-push-bugs-apns-aps-and-chann/) |

## Deferred Items

Items acknowledged and deferred at milestone close, most recent first:

| Category | Item | Status | Deferred At | Milestone |
|----------|------|--------|-------------|-----------|
| deferred_items | 08/deferred-items.md: Pre-existing flaky DiscoveryIntegrationTest failures (shared-DB test pollution) — already RESOLVED 2026-07-30 | acknowledged | 2026-10-05 | v2.2 |
| verification_override | 17-waitlist-landing-page-api/17-VERIFICATION.md: stale (Phase 18 intentionally changed Phase 17 files; Phase 18 verified 75/75), accepted by user | acknowledged | 2026-10-05 | v2.2 |

## Session Continuity

Last session: 2026-12-18T12:38:34.444Z
Stopped at: Completed 23.1-03-PLAN.md
Resume file: None

---
*Last updated: 2026-12-10 after v2.3 roadmap creation*
