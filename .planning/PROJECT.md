# Cat Spell Backend

## What This Is

The backend API for Cat Spell — a dating app for cat lovers and cat owners. It powers a "see the cat before the owner" experience where users browse cat profiles in the swipe screen and can optionally tap through to the owner's profile. The backend serves a mobile app (built in a separate repo) via REST and WebSocket APIs, handling user/cat profiles, swipe-based discovery with geolocation filtering, mutual match detection, real-time chat, push notifications, account recovery, and launch-readiness controls: user safety tools (block, unmatch, report), an 18+ signup gate, invite-only signup, a waitlist API for the landing page, and operator moderation through separate admin accounts (sanctions, reports triage, photo review).

## Core Value

Cat-preferred discovery — users with cats show cat-first (fall for the cat, then meet the person). Users without cats appear as human cards. The app is for all cat lovers, not just cat owners. The reveal mechanic works for cat cards; human cards show the person directly.

## Current State

**Shipped:** v2.3 Admin Moderation (2026-12-18). Operators now sign in with separate admin accounts (password + TOTP, 15-minute access tokens with rotating refresh capped at 8 hours, append-only audit log) and the shared `X-Admin-Token` is gone. Suspended and banned users are locked out of login, live STOMP sessions, discovery, matches, chat and push. Admins suspend, ban, lift, warn and remove photos with a mandatory reason and the user is notified after commit. Reports are a claimable, filterable triage queue (including photo reports), and photos are reviewed after upload through a review queue ranked by open reports. Phase 23.1 closed the audit's email-change vs sanction race (CR-01, WR-01). Closed with accepted tech debt: see `milestones/v2.3-MILESTONE-AUDIT.md`.

**Previously shipped:** v2.2 Safety, Moderation & Gated Access (2026-10-05), v2.1 Account Recovery & Email Verification (2026-08-24), v2.0 Push Notifications (2026-07-30), v1.1 Mixed Discovery (2026-06-23), v1.0 MVP Backend (2026-06-16).

## Next Milestone Goals

Not yet defined. Start it with `/gsd-new-milestone`, which continues phase numbering from Phase 24. Candidates from Active:

- Launch prerequisites: confirm the production reverse-proxy shape and set `RATE_LIMIT_TRUSTED_PROXIES` and `WAITLIST_ALLOWED_ORIGINS`; give DOB-less legacy accounts a path back into discovery.
- Member referral invites (invite quotas), building on the shipped referral attribution.
- Cat compatibility and lifestyle scoring, plus a primary/featured cat.
- Chat typing indicators and read receipts; notification toggles and quiet hours; direct APNs.
- v2.3 tech debt: audit-log role split (REVOKE), remaining Phase 19 advisory warnings, controller-level rendition read-path tests.

## Requirements

### Validated

- ✓ Email/password authentication with JWT tokens — v1.0 (Phase 1)
- ✓ Refresh token rotation with theft detection — v1.0 (Phase 1)
- ✓ RFC 7807 error handling — v1.0 (Phase 1)
- ✓ User profiles (bio, photos, preferences) — v1.0 (Phase 2)
- ✓ GPS geolocation storage and distance-based filtering with configurable radius — v1.0 (Phase 2)
- ✓ S3-compatible photo upload and storage with presigned URLs — v1.0 (Phase 2)
- ✓ Cat profiles (name, age, breed, photos) with multi-cat support — v1.0 (Phase 3)
- ✓ Cat-first swipe feed (serves cat profiles, owner profile accessible from detail view) — v1.0 (Phase 4)
- ✓ Mutual match detection (both users like each other's cats) — v1.0 (Phase 4)
- ✓ Real-time WebSocket chat with STOMP for matched users — v1.0 (Phase 5)
- ✓ Conversation list with unread counts and mark-read — v1.0 (Phase 5)
- ✓ Offline message delivery on WebSocket reconnect — v1.0 (Phase 5)
- ✓ OpenAPI/Swagger documentation auto-generated — v1.0 (Phase 6)
- ✓ Rate limiting on authentication endpoints — v1.0 (Phase 6)
- ✓ Health indicators (S3, WebSocket, DB) — v1.0 (Phase 6)
- ✓ 163 integration tests across all domains — v1.0 (Phase 6)
- ✓ Mixed discovery feed — cat cards for users with cats, human cards for users without — v1.1 (Phase 7)
- ✓ Swipe supports both cat profiles and user profiles — v1.1 (Phase 7)
- ✓ 180 integration tests across all domains — v1.1 (Phase 7)
- ✓ Device token registration + lifecycle — authenticated endpoint, upsert by `(user_id, device_id)`, multi-device, prune on FCM `UNREGISTERED` — v2.0 (Phase 8)
- ✓ Push notification on new match with deep-link payload — v2.0 (Phase 9)
- ✓ Push notification on new chat message with sender + conversation deep-link and per-conversation collapse key — v2.0 (Phase 9)
- ✓ "Offline + inactive" send decision — suppress push when recipient is viewing that conversation (STOMP presence + active-conversation tracking) — v2.0 (Phase 9)
- ✓ FCM HTTP v1 delivery behind a `PushProvider` abstraction (APNs-ready) with fail-fast config + Firebase health indicator — v2.0 (Phase 8)
- ✓ Async off-thread FCM sends (`AFTER_COMMIT` domain events) that never block or roll back persistence — v2.0 (Phase 9)
- ✓ Backend-verifiable delivery — mocked-provider contract tests + `validate_only` dry-run smoke test — v2.0 (Phase 8)
- ✓ Transactional email infrastructure — provider-abstracted `EmailSender` seam with default no-op/logging provider (no network sends in dev/tests) — v2.1 (Phase 10)
- ✓ Password recovery — enumeration-safe forgot/reset via emailed link, hashed single-use token with short TTL, per-email/per-IP rate limiting, revokes all refresh tokens on reset — v2.1 (Phase 10)
- ✓ Email verification on signup — hard-gate login until verified (403 EMAIL_NOT_VERIFIED), enumeration-safe resend, migration grandfathers existing accounts — v2.1 (Phase 11)
- ✓ Change password while logged in — requires current password (403 INVALID_CURRENT_PASSWORD on mismatch), revokes all sessions, mints no tokens — v2.1 (Phase 12)
- ✓ Change email while logged in — requires current password, confirm the new address via emailed single-use token before it becomes active, 409 if already in use, revokes all sessions on confirm — v2.1 (Phase 12)
- ✓ Blocking & unmatch — bidirectional block (V19 `blocks`) enforced across the discovery feed (cat and human branches), profile detail, swipe match lookup and chat send/open, with pretend-not-exist 404s; existing conversation history retained but locked; block list + unblock re-enables rediscovery; unmatch ends the match (V20 soft-state) without banning rediscovery; self-block rejected (400) — v2.2 (Phase 13) [MOD-01, MOD-02, MOD-03, MOD-04, MOD-05]
- ✓ Report a user — fixed category enum + required details, persisted with no dedupe; operator notified out-of-band (async `AFTER_COMMIT`, survives email-send failure); self-report rejected and reporter identity never exposed; optional atomic "also block" via Phase 13 BlockService — v2.2 (Phase 14) [MOD-06, MOD-07, MOD-08]
- ✓ Age verification — self-attested DOB collected at signup, server-side hard-block under-18 (422 `UNDER_MINIMUM_AGE`) evaluated before the account row is created, behind a swappable `AgeVerifier` seam; DOB relocated to `users` (single source of truth, immutable after signup) via V22 with backfill + grandfathering of existing accounts; vendor age-check deferred — v2.2 (Phase 15) [AGE-01, AGE-02, AGE-03]
- ✓ Invite-only access — global on/off gate (`app.invite.enabled`, deny-by-default) enforcing invite-required signup: public mode ignores any code and consumes nothing; gated mode requires a valid unconsumed code or returns an enumeration-safe `403 INVITE_REQUIRED` (identical response for null/blank/unknown/consumed) and creates no orphan account. Operator-issued codes via `POST /api/admin/invites` (shared-secret `X-Admin-Token`, constant-time compare, deny-by-default on blank token); codes are high-entropy and hashed-at-rest (SHA-256, raw returned once). Single-use is atomic (conditional UPDATE); referral attribution recorded only for a real distinct referrer (bootstrap + self-referral write none). V23 adds `invites` + `referrals` — v2.2 (Phase 16) [INV-01, INV-02, INV-03, INV-04, INV-05]
- ✓ Waitlist / landing-page API — public `POST /api/waitlist` with an identical enumeration-safe `202` for every outcome; double opt-in via hashed single-use 7-day confirm token, `GET /api/waitlist/confirm` 302-redirects to configurable web success/error URLs; per-IP (Bucket4j `RateLimitFilter`, trusted-proxy-aware `X-Forwarded-For`) + per-email throttling on a normalized key (trim + lowercase + strip `+suffix`); narrow CORS for the landing origin only; operator lists confirmed entries and converts one into an emailed invite behind `X-Admin-Token` — v2.2 (Phase 17) [WAIT-01, WAIT-02, WAIT-03, WAIT-04]
- ✓ v2.2 audit tech-debt hardening (no new capability):
  - Reconnect redelivery never pushes previews for blocked or ended conversations, and a rematch sweeps the conversation's pre-block/pre-unmatch undelivered messages, so stale previews never resurface (G-18-1).
  - Every Phase 17 review warning plus the chosen info items is fixed:
    - bounded Caffeine-backed rate-limit buckets
    - canonicalized `X-Forwarded-For` hops
    - waitlist resend cooldown and pinned email
    - separate waitlist and admin per-IP throttles
    - bounded invite-send timeout
    - a single `AdminTokenFilter` operator boundary with a 32-character minimum token
    - the JWT filter skips admin and waitlist paths (stale-Bearer audit item)
  - Every finding has a recorded disposition.
  - v2.2 (Phase 18) [hardens MOD-02, MOD-03, INV-02, WAIT-01..WAIT-04]

- ✓ Separate admin accounts with password + TOTP login, rotating 8-hour sessions, lockout, and an append-only audit log; shared `X-Admin-Token` retired — v2.3 (Phase 19)
- ✓ Suspended and banned users locked out of login, sessions, discovery, matches, chat and push, with a banned-email denylist — v2.3 (Phase 20)
- ✓ Admin suspend, ban, lift, warn and photo removal with mandatory reason, quarantine and after-commit user notices — v2.3 (Phase 21)
- ✓ Reports triage queue (claim, filter, resolve with outcome, photo reports, audited reporter reveal) — v2.3 (Phase 22)
- ✓ Post-moderation photo review queue with approve flow and queue-depth metric — v2.3 (Phase 23)
- ✓ Email-change confirm and sanction lift serialized with admin ban via the users-row lock — v2.3 (Phase 23.1)

### Active
- [ ] Cat compatibility scoring (temperament, energy, indoor/outdoor)
- [ ] Lifestyle signal scoring from cat ownership patterns
- [ ] Primary/featured cat designation for swipe feed
- [ ] Typing indicators and read receipts in chat
- [ ] Member referral invites — let members issue their own invites under a quota (operator issuance, the waitlist and referral attribution shipped in v2.2)
- [ ] Self-service DOB for legacy accounts — pre-V22 accounts with no DOB can log in but stay out of discovery, and no endpoint lets them set a DOB (v2.2 audit W2)
- [ ] Production reverse-proxy check before launch — confirm proxy connect address, `X-Forwarded-For` append/overwrite behavior and bare-IP hops, then set `RATE_LIMIT_TRUSTED_PROXIES` and `WAITLIST_ALLOWED_ORIGINS` (deferred Phase 17 UAT test 3)
- [ ] Per-type notification toggles + quiet hours (deferred from v2.0)
- [ ] Direct APNs integration for iOS delivery reliability (deferred from v2.0)

### Out of Scope

- Mobile app — separate project/repo
- OAuth/social login — v2 (email+password sufficient for MVP)
- Chat media sharing — v2 (text-only proven sufficient)
- Payment/subscription features — v2 (premature before community)
- Video profiles — high storage/bandwidth cost, moderation burden
- AI-generated cat descriptions — removes personal touch

## Context

- **Current state:** v2.3 shipped (2026-12-18). Flyway migrations through V31, 1,000+ integration tests (Testcontainers). Six milestones complete (v1.0, v1.1, v2.0, v2.1, v2.2, v2.3).
- **Tech stack:** Kotlin + Spring Boot 4.0, PostgreSQL + PostGIS, S3 (MinIO local), WebSocket STOMP, Flyway, Testcontainers
- **Domain:** Niche dating app targeting cat lovers/owners
- **Architecture:** Backend-only REST + WebSocket API. Mobile app is a separate project.
- **Reveal mechanic:** Cat cards: Two stages — Stage 1: Cat profile shown in swipe screen. Stage 2: Owner profile accessible by tapping into cat detail view. Human cards: User profile shown directly.
- **Multi-cat:** Users can register up to 5 cats. Cat owners appear as cat cards in discovery (one card per owner, first-created cat). Users without cats appear as human cards.
- **Chat:** WebSocket STOMP messaging with lazy conversation creation, offline delivery, and unread tracking. Unlocked after mutual match.
- **Push:** FCM push for matches and messages behind a `PushProvider` abstraction (APNs-ready), "offline + inactive" send decision via STOMP presence, async `AFTER_COMMIT` dispatch, dead-token pruning.
- **Account/email:** Provider-abstracted `EmailSender` seam (no-op logging default, no network sends in dev/CI). Password recovery, email verification (hard-gate login), and self-service change-password/change-email all use hashed single-use expiring tokens, enumeration-safe responses, Bucket4j rate limiting, and session revocation.
- **Safety & gated access:** One bidirectional block predicate is checked on every read and send path, and reconnect or rematch never resurfaces previews from hidden conversations. Reports email the operator after commit. Signup composes the age gate and then the invite gate. The public waitlist (identical 202, double opt-in) feeds operator invites. Operator routes go through the order-1 admin JWT chain (user chain denies `/api/admin/**`) with a strict per-IP throttle. All per-key rate-limit stores are bounded (Caffeine), and `X-Forwarded-For` is trusted only from configured proxies, with hops canonicalized.
- **Testing:** Full Testcontainers-based integration tests (PostgreSQL + PostGIS + MinIO). No H2.
- **Admin moderation:** Separate admin identity tables, TOTP, audited mutations (same transaction, mandatory reason), `user_sanctions` enforced through one `AccountAccessGate` and `InteractionPolicy`, soft-removed photos quarantined in a private bucket, reports as a DB-enforced status queue, photos reviewed post-upload.
- **Next focus:** Launch prerequisites (production proxy config), member referral invites, compatibility scoring, or mobile app integration.

## Constraints

- **Tech stack:** Kotlin + Spring Boot — non-negotiable
- **Database:** PostgreSQL + PostGIS — non-negotiable
- **Photo storage:** S3-compatible (AWS S3 or MinIO for local dev)
- **Scope:** Backend API only — no frontend, no mobile app code in this repo
- **Auth:** Email + password with JWT for v1 (no OAuth)

## Key Decisions

| Decision | Rationale | Outcome |
|----------|-----------|---------|
| Kotlin + Spring Boot 4.0 | Owner preference, strong ecosystem for backend APIs | ✓ Good — productive, mature ecosystem |
| PostgreSQL + PostGIS | Relational model fits user/cat/match; PostGIS for geolocation | ✓ Good — native distance queries performant |
| Cat-first swipe (two-stage reveal) | Core differentiator — playful and curiosity-driven | ✓ Good — clean API separation enforced |
| 5-cat limit per user | Prevents abuse while supporting multi-cat households | ✓ Good — reasonable constraint |
| WebSocket STOMP over polling | Real-time feel expected in modern dating apps | ✓ Good — Spring Boot native support |
| Lazy conversation creation | Conversation created on first message, not on match | ✓ Good — avoids empty conversation clutter |
| S3 presigned URLs | Client uploads directly to S3, backend never handles file bytes | ✓ Good — scalable, MinIO local dev parity |
| Testcontainers over H2 | Real PostgreSQL + PostGIS in tests, no dialect mismatches | ✓ Good — caught real bugs H2 would miss |
| Bucket4j rate limiting | Lightweight, no Redis dependency for MVP | ✓ Good — still no Redis; v2.2 (Phase 18) replaced the unbounded ConcurrentHashMap stores with bounded Caffeine-backed `RateLimitBuckets` |
| Optional cat ownership | App is for all cat lovers, not just owners — widens user base | ✓ Good — v1.1 (Phase 7) |
| Mixed discovery feed | Cat cards for cat owners, human cards for catless users | ✓ Good — v1.1 (Phase 7) |
| Defer moderation to v2 | Focus v1 on core matching/chat loop | ✓ Good — block, unmatch and report shipped in v2.2 (Phases 13-14) before public launch |
| Push notifications: FCM-only + "offline+inactive" send | Fastest path (one integration, relays to iOS+APNs); abstraction leaves room for direct APNs; suppress push when user is in the conversation | ✓ Good — shipped v2.0 (Phases 8-9); `PushProvider` abstraction kept call sites APNs-agnostic |
| Push preferences: all-on, no toggle in v1 | OS-level permission is the off switch; avoids premature preferences model | ✓ Good — v2.0; per-type toggles + quiet hours deferred to a later milestone |
| Async AFTER_COMMIT push dispatch | Domain-event listeners run off-thread after commit so a slow/failing FCM call never blocks or rolls back message persistence | ✓ Good — v2.0 (Phase 9), verified persistence is never blocked |
| In-memory single-instance presence registry | ConcurrentHashMap-backed STOMP presence/active-conversation is sufficient for single-instance; Redis-backed shared store deferred until horizontal scaling | ✓ Good — v2.0 (Phase 9); scaling caveat documented as future work |
| iOS client uses the FCM SDK (client-owned FCM token) | Backend delivers only via FCM (`FirebaseMessaging.send(setToken(...))`), which requires an FCM registration token, not a raw APNs token; iOS app adds Firebase Messaging SDK and registers its FCM token via `POST /api/devices`. Keeps the shipped contract unchanged; direct APNs stays deferred | — Decided 2026-07-30 (cross-repo); FCM payload shapes documented in `docs/openapi.yaml` (`x-push-notifications`) |
| Provider-abstracted `EmailSender` seam (no-op logging default) | Mirrors the proven `PushProvider` pattern; concrete provider swappable, no real network sends in dev/CI | ✓ Good — v2.1 (Phase 10); reused unchanged across recovery, verification, and email-change |
| Hashed single-use expiring tokens for all email flows | SHA-256 at rest, atomic single-use claim, short TTL (reset 30 min, verify 24 h); reused/expired tokens rejected | ✓ Good — v2.1 (Phases 10-12); consistent, low-risk token model |
| Enumeration-safe responses + reuse of Bucket4j rate limiting | Generic responses on forgot/resend, per-email + per-IP throttling on existing infra (no new dependency) | ✓ Good — v2.1 (Phases 10-11) |
| Hard-gate login until email verified + grandfather migration | Unverified users get `403 EMAIL_NOT_VERIFIED`; V17 backfill marks existing accounts verified so no current user is locked out on rollout | ✓ Good — v2.1 (Phase 11) |
| Confirm-before-swap for email changes (separate `email_change_requests` table) | New address is verified via emailed single-use token before it becomes active; 409 if already in use; revoke all sessions on confirm | ✓ Good — v2.1 (Phase 12) |
| Block as one bidirectional predicate with pretend-not-exist 404s; unmatch as soft-state teardown (history kept, conversation locked) | One check reused by every read/send path and by report's `alsoBlock`; a blocked user can't tell they were blocked; unmatch stays reversible by rediscovery | ✓ Good — v2.2 (Phase 13); reconnect-redelivery gap found by the audit, closed in Phase 18 |
| DOB moved to `users` and checked by an `AgeVerifier` seam at register | Single source of truth that is immutable after signup; the hard gate runs before any row is written; a vendor check can drop in without call-site changes | ✓ Good — v2.2 (Phase 15); DOB-less legacy accounts stay out of discovery (W2) |
| Invite gate as a global on/off switch (`app.invite.enabled`, deny-by-default) rather than per-feature | Lets launch flip between public and invite-only without code changes; public mode never rejects a missing code | ✓ Good — v2.2 (Phase 16) |
| Invite codes hashed-at-rest + single generic `403 INVITE_REQUIRED` for all failures | Mirrors the email-token model (SHA-256, atomic single-use claim); indistinguishable failures prevent code enumeration | ✓ Good — v2.2 (Phase 16) |
| Admin issuance behind a shared-secret `X-Admin-Token` (no admin UI/role) | No admin panel yet; a constant-time header check on a permitAll route is the entire access boundary, deny-by-default on blank token | ✓ Good — v2.2 (Phase 16); revisit when an operator panel lands — ⚠️ Superseded in v2.3 (Phase 19): separate admin JWT accounts |
| Waitlist confirm link 302-redirects to web landing-page URLs (not JSON, not `catspell://`) | Waitlist clicks happen in a browser before the user has the app; success and error URLs come only from config (open-redirect guard) | ✓ Good — v2.2 (Phase 17) |
| Waitlist double opt-in with one identical `202` for new / pending / confirmed / throttled joins | Response is not a membership oracle; bots that can't confirm never count; 7-day TTL maximizes launch-list confirmation | ✓ Good — v2.2 (Phase 17); disposable-domain filtering and optional join fields deferred |
| Per-IP limiter keys on `X-Forwarded-For` only from configured trusted proxies | Untrusted peers can never borrow another IP's bucket by forging the header; preflights and confirm links are never throttled | ✓ Good — v2.2 (Phase 17); production proxy shape still to confirm at deployment |
| Rematch (`createMatch` reactivation) sweeps the match's undelivered messages with one set-based UPDATE before `MatchCreatedEvent` (D-05 amended) | The reconnect-path suppression alone could not stop stale previews when the pair rematched before the recipient reconnected; one bulk UPDATE on the rare ended→active transition closes it without touching teardown | ✓ Good — v2.2 (Phase 18, G-18-1); residual reconnect-vs-rematch read-order race recorded as review WR-02 |
| One servlet-level operator boundary (`AdminTokenFilter` on `/api/admin/*`) plus a strict per-IP admin throttle; non-blank admin tokens under 32 chars fail startup | Unmapped or malformed admin paths answer 401 before MVC, and short shared secrets cannot ship | ✓ Good — v2.2 (Phase 18) — ⚠️ Superseded in v2.3 (Phase 19): order-1 admin JWT chain |
| Email-change confirm and `SanctionService.lift` take the users-row lock first and read open sanctions from the database, never the 60 s `AccountAccessGate` cache | The cache is a read-path optimisation and can be stale; a write decision (denylist the new mailbox) made from it could orphan or miss a `banned_emails` row. One lock on every sanction writer keeps ban, suspend, lift and confirm serialized | ✓ Good — v2.3 (Phase 23.1); forced-interleaving tests prove it; unbounded lock wait left as a known follow-up |
| Admin identity as separate tables with password + TOTP, 15-minute access and 8-hour-capped rotating refresh, plus an append-only trigger-enforced audit log | Admin is not a role flag on app users; credential isolation in both directions; every mutation audited in the same transaction with a mandatory reason | ✓ Good — v2.3 (Phase 19); REVOKE role split deferred (D-10) |
| Sanctions enforced through one cached `AccountAccessGate` plus `InteractionPolicy` pretend-not-exist 404s; suspension dormant, ban ends matches | One predicate on every read/send path, same as blocking | ✓ Good — v2.3 (Phase 20); single-instance cache caveat documented |
| Photos post-moderated: visible on upload, reviewed afterward; removal quarantines originals in a private bucket | Keeps upload friction low while still allowing takedown | ✓ Good — v2.3 (Phases 21, 23) |

## Evolution

This document evolves at phase transitions and milestone boundaries.

**After each phase transition** (via `/gsd-transition`):
1. Requirements invalidated? → Move to Out of Scope with reason
2. Requirements validated? → Move to Validated with phase reference
3. New requirements emerged? → Add to Active
4. Decisions to log? → Add to Key Decisions
5. "What This Is" still accurate? → Update if drifted

**After each milestone** (via `/gsd-complete-milestone`):
1. Full review of all sections
2. Core Value check — still the right priority?
3. Audit Out of Scope — reasons still valid?
4. Update Context with current state

---
*Last updated: 2026-12-18 after v2.3 milestone*
