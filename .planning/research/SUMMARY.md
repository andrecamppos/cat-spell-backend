# Project Research Summary

**Project:** Cat Spell backend, v2.3 Admin Moderation | **Researched:** 2026-12-10 | **Confidence:** MEDIUM-HIGH

## Executive Summary

v2.3 adds operator moderation to a mature Kotlin/Spring Boot 4.0.6 monolith.

- **Admin identity:** operators get their own table, signing key, issuer and audience, and a second `@Order(1)` `SecurityFilterChain` on `/api/admin/**`.
- **Admin mutations:** all of them go through one `@Transactional` `AdminActionService`, which writes the effect, the audit row and the notice event together.
- **New dependencies:** at most `java-otp` and `commons-codec`, and only if MFA is in scope. Everything else is built from what is already on the classpath.
- **The hard part:** enforcing suspend/ban on the existing user side.
  - User access JWTs last 1 hour.
  - `JwtAuthenticationFilter` never reads the database.
  - Refresh doesn't re-check the user.
  - STOMP authenticates only at CONNECT.
- **Recommended enforcement design:**
  - Append-only `user_sanctions` with lazy expiry.
  - A Caffeine-cached `AccountAccessGate`.
  - A single `InteractionPolicy` that extends the v2.2 block predicate across the 6 Kotlin call sites and both native feed SQL branches.
  - All of it must ship before any admin suspend endpoint.
- **Top risks:** token confusion between admin and app JWTs; sanctions leaking through tokens/WebSocket/push/read paths; photo removal that destroys evidence or leaves content public (the bucket is public-read on `bucket/*`); audit gaps; reporter-identity leaks.

## Researcher conflicts and corrections (need owner decision or a stated resolution)

1. **Migration number:** source shows V25 is the last migration (`add_medium_s3_key_to_photos`); PROJECT.md says V24 (stale). **Start at V26** and fix PROJECT.md.
2. **Admin access token lifetime:** STACK 15 min (+ 5 min MFA challenge token); ARCHITECTURE 60 min; PITFALLS 10-15 min. Recommend 15 min.
3. **Admin refresh tokens:** STACK designs rotating hashed refresh (8 h absolute cap, reuse detection); ARCHITECTURE has none in v2.3 (hourly re-login); PITFALLS avoids long-lived refresh unless rotated. Coupled to #2. Decide with whoever builds the panel; prefer STACK's design for a browser SPA.
4. **MFA/TOTP:** STACK mandatory; ARCHITECTURE defers with accepted risk; FEATURES P2; PITFALLS implement or document deferral plus network allow-list. Recommend a separable phase; if deferred, record a dated follow-up and compensating controls (per-account lockout, stricter throttle, proxy allow-list).
5. **Roles:** single role in v2.3, with a role column defaulting to `ADMIN` (STACK's MODERATOR/ADMIN split deferred).
6. **Sanction storage:** `user_sanctions` only (no status columns on `users`; no two writers). PITFALLS' enforcement-point list still applies.
7. **Suspension duration:** `ends_at` NOT NULL for suspensions; indefinite means ban.
8. **Device tokens on sanction:** keep them (the moderation notice push needs them) and gate match/message pushes instead. On ban, delete tokens only after the notice goes out.
9. **Photo removal and evidence (real conflict):** ARCHITECTURE tombstones the row and deletes all 3 S3 objects; PITFALLS copies to a private quarantine first, then deletes public keys; FEATURES keeps the object. Leaving an object in the public-read bucket defeats removal. Recommend copy to private quarantine then delete public keys if appeal/legal evidence matters, otherwise delete. Either way: flip status in the transaction, do S3 work after commit with retries, never swallow failures. **Needs an owner and legal decision.**
10. **Presigned GET URLs:** only needed if a private quarantine bucket exists; the main bucket is public-read.
11. **Photo queue mechanism:** derived anti-join (ACTIVE rows with no `photo_reviews` row) over user and cat photos; add queue-depth metric; decide how to handle the first-deploy backlog.
12. **Audit `details` column:** TEXT, not jsonb (Jackson 2 vs 3 risk).
13. **X-Admin-Token retirement:** delete in the first phase (the `/api/admin/*` filter collides with every new endpoint). Requires updating 7 test files and `AdminTokenGuardStartupTest`.
14. **Audit scope:** mutations plus login success/failure/lockout in v2.3; failed logins via `REQUIRES_NEW`. Read-audit later, except reporter-identity reveals.
15. **Reporter identity:** visible to admins only, ideally revealed as an audited action; never in any user-facing notice (canary-string test).

## Key Findings

### Stack (detail in STACK.md)

- Second `SecurityFilterChain`; the user chain gets `denyAll()` for `/api/admin/**`.
- `AdminJwtService` on JJWT 0.12.6: own `ADMIN_JWT_SECRET` (no committed default, differs from `jwt.secret`), `iss=catspell-admin`, `aud=catspell-admin-api`; filter constructed inside the chain config, never a `@Component`.
- BCrypt strength 12, dummy compare for unknown emails, minimum password length 12.
- Bucket4j/Caffeine: split the admin rate-limit family, exempt OPTIONS, extract a shared `ClientIpResolver`.
- Flyway V26+, append-only audit table enforced by a trigger.
- Avoid: Spring Security built-in MFA, Keycloak/Authorization Server, Envers, Redis, a QR library, jsonb through Hibernate.
- Optional: `java-otp:1.0.0` plus BOM-managed `commons-codec` (alternatives: `otp-java 2.2.0`, hand-rolled TOTP).

### Features (detail in FEATURES.md)

- **Must have:** admin accounts, login and audit log (A1, A3, A4) plus migrating invite/waitlist off the shared token (A2); report triage and user lookup (R1-R5, U1); photo queue with approve/remove and hide-everywhere (P1-P3); suspend, ban and lift with enforcement across tokens, visibility, signup denylist and push (S1-S7); structured notices with mandatory reason, appeal contact and a warn action (N1-N4).
- **Should have (v2.3.x):** reporter feedback (D2), photo-level reports (D3, promoted into v2.3 by ARCHITECTURE), MFA (D5), read-audit (D7), prior-action context (D8).
- **Defer (v2.4+):** appeals workflow (D1; promote if EU users are served), conversation evidence (D4), role split (D6), photo screener seam (D9).
- **Anti-features:** auto-ban on N reports, pre-approval photo gate, shadowban, hard-delete of banned users, AI auto-removal, impersonation, device/IP bans, exposing reporter identity.

### Architecture (detail in ARCHITECTURE.md)

- `admin.*` package is operator-only and depends on everything else; `moderation.*` holds the enforcement kernel so user-facing packages depend on it, not on `admin`.
- Components: admin identity; `AdminActionService` plus audit service; `user_sanctions`, `AccountAccessGate`, `InteractionPolicy`; `PhotoModerationService` plus `photo_reviews`; `ModerationNoticeEvent` with listener and renderer (IDs and strings only, HTML-escaped).
- 14 enforcement surfaces: login, refresh, JWT filter, STOMP, feed SQL, profile, swipe, chat, match lists, redelivery, push and others.
- Refresh must check the restriction before the revoked-token branch, otherwise sanctioned users look like token theft.
- Gate invalidation, WebSocket close and S3 deletes all run AFTER_COMMIT.

### Critical pitfalls (detail in PITFALLS.md)

1. Admin/app JWT confusion: separate key, `iss`/`aud`, chain and principal; non-`@Component` filter; cross-token tests both directions; route-sweep test.
2. Sanctioned users keep access via tokens, refresh, WebSocket and push: ship layered enforcement together with the first suspend endpoint.
3. Hidden-target leaks: one `InteractionPolicy` plus its SQL twin; matrix test with an unsuspend round-trip.
4. Photo removal destroys evidence or leaves content public: cover all three keys, include cat photos, S3 after commit with retries, never `runCatching`-and-forget.
5. Audit gaps and reporter leaks: audit in the same transaction, append-only trigger, mandatory reason, notices only from reason codes, canary test.
6. Also: claim races (atomic conditional UPDATE + concurrency test), `reports` FK CASCADE vs evidence retention, OpenAPI exposing admin routes.

## Implications for Roadmap

Keep ARCHITECTURE's numbering: 19-23, plus an optional 24.

- **Phase 19, Admin identity and boundary.** First because the `/api/admin/*` filter collision and the audit writer block everything else. Delivers V26 (admin tables, audit trigger), admin JWT/chain/login, bootstrap runner, rate-limit split and `ClientIpResolver`, optional admin CORS, invite/waitlist migration and deletion of `AdminToken*`, test helper, separate OpenAPI group, audit read endpoint. Covers A1-A4. Research: skip; spike JJWT `requireAudience`.
- **Phase 20, Sanction model and enforcement kernel.** Riskiest, widest blast radius; testable by seeding sanctions through the repository. Delivers V27 `user_sanctions`, `SanctionService`, gate and `InteractionPolicy`, all 14 enforcement surfaces, ban ends matches, email denylist at register, 403 `ACCOUNT_SUSPENDED`/`ACCOUNT_BANNED` bodies, session-revocation extraction. Covers S1/S2 model, S4-S7. Research: **needed** (forced STOMP close spring-framework#23039, gate cache invalidation, feed query plan).
- **Phase 21, Admin user actions, photo removal and notices.** Delivers `AdminActionService` for suspend, ban, lift, warn, remove-photo; `removeAsAdmin` for user and cat photos; tombstone (plus quarantine if chosen); notice event/listener/renderer; WS terminator; user lookup and prior-action context. Covers S1-S3 endpoints, P2/P3, N1-N4, U1. Research: **needed** (evidence retention/quarantine, S3 retry design, legal escalation duties).
- **Phase 22, Reports triage and photo-level reports.** Delivers V28 report columns (legacy rows become OPEN), queue grouped by target with keyset pagination, detail, atomic claim, review, dismiss, resolve, bulk-resolve, optional photo target on `ReportRequest`, operator email kept. Covers R1-R5, D3, D10. Research: skip; add a real concurrency test.
- **Phase 23, Photo review queue.** Delivers `photo_reviews`, derived anti-join queue over both photo tables, approve/remove, report-priority ordering, partial indexes, queue-depth metric, legacy-backlog decision (seed approved or accept the flood). Covers P1/P2. Research: skip.
- **Phase 24 (optional, separable), MFA, hardening and retention.** TOTP (two-step login, `amr` claim, replay and lockout), possibly admin refresh tokens, retention job, report anonymization, FK `SET NULL` on `reports`, read-audit, reporter feedback. Research: **needed** (legal decision, TOTP API spike).

**Ordering rationale:** dependencies run 19 -> 20 -> 21 -> 22 -> 23. Enforcement (20) precedes the suspend endpoint (21). V26/V27 set FK and cascade policy that retention later depends on. 19 and 20 can overlap in a team after the V26 FK decision; with one developer, run 19 first.

## Confidence

| Area | Level | Notes |
|---|---|---|
| Stack | MEDIUM-HIGH | "No new framework" and chain/JWT design HIGH. java-otp API, `AesGcmBytesEncryptor` builder, JJWT `requireAudience` unverified; Context7 unavailable. |
| Features | MEDIUM | Codebase dependencies HIGH. Industry behavior from help-center pages only. DSA applicability LOW. |
| Architecture | HIGH / MEDIUM | HIGH for integration points. MEDIUM for Security 7 wiring and forced WS close. |
| Pitfalls | HIGH / MEDIUM | HIGH for code-derived findings. MEDIUM for GDPR/retention (needs counsel). |

**Overall: MEDIUM-HIGH.**

## Gaps to Address

- Admin token lifetime and refresh (#2, #3): decide with the panel author before Phase 19 planning.
- MFA in or out of v2.3 (#4).
- Photo evidence handling (#9): delete vs private quarantine; needs product and legal input.
- Jurisdiction and appeals: if EU users are served, promote D1 and treat N2/N3 as required.
- Legacy photo backlog treatment.
- Whether a photo is required for discovery, and what happens when removal drops a user's last photo.
- Mandatory reporting duty for CSAM/illegal content (out of scope here; raise with the owner).
- Retention windows. No account-deletion endpoint exists, a GDPR gap this milestone makes more consequential.
- Forced STOMP close: inbound SEND/SUBSCRIBE gating is the floor until spiked.
- PROJECT.md accuracy: the V24 vs V25 error suggests other facts may be stale.
- Operator panel origin (admin CORS).

## Sources

- **Primary:** repository source and migrations V1-V25; Spring Security reference (multiple chains, MFA, cryptography); Maven Central metadata; Apple App Review Guideline 1.2.
- **Secondary:** Tinder, Hinge and Bumble help centers; European Commission DSA FAQ and PwC note; Spring STOMP docs and Google Play UGC policy; OWASP and GDPR articles (counsel confirmation required).
- **Tertiary (needs validation):** spring-framework#23039; Stylist and Jezebel articles; java-otp README (signatures unverified).
