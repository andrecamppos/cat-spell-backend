# Architecture Research

**Domain:** Admin moderation (separate admin accounts, report triage, photo review, suspend/ban/remove-photo) added to the existing Cat Spell Kotlin/Spring Boot 4.0.6 monolith
**Milestone:** v2.3 (phase numbering continues from Phase 19)
**Researched:** 2026-12-10
**Confidence:** HIGH for integration points (read from source), MEDIUM for Spring Security 7 chain wiring and forced WebSocket close (verify in the phase that builds them)

> Scope: integration of NEW features only. Everything below was derived from reading `src/main`, not from generic patterns. Note one correction to PROJECT.md: the last Flyway migration is **V25** (`add_medium_s3_key_to_photos`), not V24. New migrations start at **V26**.

---

## Standard Architecture

### System Overview (what v2.3 adds, marked NEW / MOD)

```
                       Servlet filters (before Spring Security)
┌────────────────────────────────────────────────────────────────────────────┐
│ RateLimitFilter (MOD: split ADMIN family; exempt OPTIONS)                    │
│ AdminTokenFilter (DELETE in Phase 19)                                        │
│ JwtAuthenticationFilter (MOD: restriction gate; STILL skips /api/admin/**)   │
└───────────────┬──────────────────────────────────────────┬─────────────────┘
                │                                          │
   SecurityFilterChain @Order(1) NEW            SecurityFilterChain @Order(2) (existing, MOD)
   securityMatcher("/api/admin/**")             user JWT chain, everything else
   AdminJwtAuthenticationFilter NEW             JwtAuthenticationFilter + AccountAccessGate
   anyRequest -> ROLE_ADMIN (login permitAll)
                │                                          │
┌───────────────▼──────────────────┐        ┌──────────────▼───────────────────────────┐
│ ADMIN API (NEW package `admin`)   │        │ USER API (existing controllers)           │
│ AdminAuthController  (login, me)  │        │ Auth / Discovery / Chat / Match / Push    │
│ AdminReportController (triage)    │        │ Report (MOD: photo target)                │
│ AdminPhotoReviewController        │        │ Photo / CatPhoto (MOD: tombstone, admin rm)│
│ AdminUserController (sanctions)   │        └──────────────┬───────────────────────────┘
│ AdminAuditController (read)       │                       │
│ InviteAdmin / WaitlistAdmin (MOD) │                       │ every read/send path asks
└───────────────┬──────────────────┘                       │
                │                                           ▼
┌───────────────▼─────────────────────────────────────────────────────────────┐
│ AdminActionService (NEW)  one @Transactional method per admin mutation:      │
│   effect (sanction / photo removal / report resolve) + audit row +           │
│   revoke refresh tokens + publish ModerationNoticeEvent                      │
└───────┬──────────────────────┬─────────────────────────┬────────────────────┘
        │                      │                         │ AFTER_COMMIT, @Async
        ▼                      ▼                         ▼
 SanctionService (NEW)   PhotoModerationService (NEW)   ModerationNoticeListener (NEW)
 AccountAccessGate (NEW) -> PhotoService/CatPhotoService  -> EmailSender (sendLogged)
 InteractionPolicy (NEW)    (MOD: removeAsAdmin)            -> PushSendService (bypass gate)
        │
┌───────▼─────────────────────────────────────────────────────────────────────┐
│ PostgreSQL: admin_accounts, admin_audit_log, user_sanctions, photo_reviews   │
│ (all NEW, V26-V28); reports (MOD: triage + photo columns)                    │
│ user_photos / cat_photos (status gains value REMOVED, no schema change)      │
└─────────────────────────────────────────────────────────────────────────────┘
```

### Component Responsibilities

| Component | New/Mod | Responsibility |
|-----------|---------|----------------|
| `admin_accounts` + `AdminAccount` entity/repo | NEW | Operator identities: email, BCrypt hash, `disabled_at`, `token_version`, `last_login_at`. Completely separate from `users`. |
| `AdminJwtService` | NEW | Signs/validates admin tokens with its OWN secret (`jwt.admin.secret`), `iss=catspell-admin`, `aud=catspell-admin-api`, short TTL. Never reuses `JwtService`. |
| `AdminJwtAuthenticationFilter` | NEW (not a `@Component`) | Validates admin Bearer, loads `AdminAccount` by id, rejects disabled or stale `token_version`, sets an `AdminPrincipal` with `ROLE_ADMIN`. |
| `AdminSecurityConfig` | NEW | The `@Order(1)` `SecurityFilterChain` scoped to `/api/admin/**`; admin CORS source; entry point writing the same RFC 7807 401 as today. |
| `AdminAuthService` / `AdminAuthController` | NEW | `POST /api/admin/auth/login`, `GET /api/admin/auth/me`, `POST /api/admin/accounts` (create admin). Login is enumeration-safe with a dummy BCrypt compare for unknown emails. |
| `AdminBootstrapRunner` | NEW | Idempotent `CommandLineRunner`: creates the first admin from `ADMIN_BOOTSTRAP_EMAIL` + `ADMIN_BOOTSTRAP_PASSWORD` when no admin exists (pattern: `PhotoMediumBackfillRunner`). |
| `AdminAuditService` + `admin_audit_log` | NEW | Append-only record of every admin mutation and successful login. Written inside the action's transaction. |
| `AdminActionService` | NEW | The only entry point for admin mutations. Orchestrates effect + audit + report resolution + notice event atomically. |
| `user_sanctions` + `SanctionService` | NEW | History and source of truth for SUSPENSION / BAN. No denormalized status on `users`. |
| `AccountAccessGate` | NEW | Cached unary check "is this user currently restricted, and how". Consumed by login, refresh, JWT filter, STOMP interceptor, push, visibility policy. |
| `InteractionPolicy` | NEW | `isHidden(viewer, target) = blockService.isBlockedEitherWay(viewer, target) || gate.isRestricted(target)`. Replaces the 6 existing `isBlockedEitherWay` call sites that guard reads and sends. |
| `PhotoModerationService` | NEW | Review queue (derived anti-join over both photo tables), approve, remove. Delegates deletion to `PhotoService` / `CatPhotoService`. |
| `photo_reviews` | NEW | One row per reviewed photo `(photo_kind, photo_id, decision APPROVED/REMOVED, reason, admin_id, decided_at)`. Presence of a row means "reviewed". |
| `ModerationNoticeEvent` + listener + renderer | NEW | Mirrors `ReportCreatedEvent` / `ReportNotificationListener`: IDs and strings only, `AFTER_COMMIT`, `@Async`, swallow-logged. Email via `EmailSender.sendLogged`; push via `PushSendService`. |
| `reports` triage columns | MOD | `status`, `resolved_at`, `resolved_by_admin_id`, `resolution_note`, `photo_kind`, `photo_id`. |
| `JwtAuthenticationFilter` | MOD | After token validation, ask the gate; restricted -> 403 with a stable `code`. Keep the `/api/admin` skip. |
| `WebSocketAuthInterceptor` | MOD | Gate on CONNECT, and on every inbound SEND/SUBSCRIBE. |
| `RateLimitFilter` | MOD | Replace the single strict ADMIN family (see Rate limiting below). |

---

## Decision 1: Admin accounts and auth

**Recommendation: separate `admin_accounts` table, a second `SecurityFilterChain`, a separate-key admin JWT with a per-request account check. Replace `X-Admin-Token` entirely in the first phase.**

### Why a second chain, not a role claim or a filter hack

- Today `SecurityConfig` has one chain; `/api/admin/**` is `permitAll` and protected only by the servlet-level `AdminTokenFilter`. A request-scoped `ROLE_ADMIN` inside the user chain would put operator authority in the same filter pipeline that parses user JWTs. A second chain keeps the two identity systems from ever sharing a filter, a key, a principal type or an entry point.
- Spring Security 7.1.0 (pinned in `build.gradle.kts`) supports multiple `SecurityFilterChain` beans: lower `@Order` is tried first, each scopes itself with `securityMatcher`, and a rule `requestMatchers` inside a chain only fires for paths that also match that chain's `securityMatcher` (docs linked in Sources). Make the admin chain `@Order(1)` with `securityMatcher("/api/admin/**")`; the existing chain becomes `@Order(2)` with no matcher (the catch-all).
- Admin chain: `csrf` disabled, `STATELESS`, `POST /api/admin/auth/login` `permitAll`, `anyRequest().hasRole("ADMIN")`. Unmapped admin paths still answer 401 before MVC, which preserves the WR-08 "deny-by-default, even for routes with no handler" and IN-09 "auth before parameter conversion" properties that `AdminTokenFilter` provides today (Security runs before `DispatcherServlet`).
- Remove the `it.requestMatchers("/api/admin/**").permitAll()` line from the user chain; any admin path that somehow reaches it must be denied.

### Token design

| Item | Value | Reason |
|------|-------|--------|
| Signing key | `jwt.admin.secret` (new config, required) | A user token can never validate as an admin token. Startup check: non-blank, decodes, at least 64 bytes for HS512, and **not equal** to `jwt.secret` (same fail-fast style as the 32-char `AdminTokenGuard` check). |
| Claims | `sub=adminId`, `iss=catspell-admin`, `aud=catspell-admin-api`, `ver=token_version` | `requireIssuer` / `requireAudience` on parse (jjwt 0.12.6). Existing user tokens carry no iss/aud; do NOT retrofit them (would log everyone out). |
| TTL | 60 min access token, **no refresh token in v2.3** | Operator panel re-logs in hourly. Revocation does not depend on TTL (see next row). Add a rotating admin refresh token only if the panel author asks; it would be a copy of the `refresh_tokens` pattern in a separate table. |
| Revocation | Filter loads `admin_accounts` by PK on every admin request and checks `disabled_at IS NULL` and `ver == token_version` | Admin traffic is tiny, so an uncached PK lookup is fine and gives immediate disable / password-change revocation. |
| Principal | `AdminPrincipal(adminId, email)` with `ROLE_ADMIN` | Existing controllers do `authentication.principal as String`; an `AdminPrincipal` makes that cast fail loudly if an admin token ever reached a user endpoint. |
| Passwords | BCrypt via the existing `PasswordEncoder` bean, min length 12 | Reuse. Dummy compare when the email is unknown to flatten timing (the user login does not do this today). |
| MFA | Deferred | Compensate with login throttling (below). Record as accepted risk. |

The existing `JwtAuthenticationFilter` is a `@Component` `OncePerRequestFilter`, so Spring Boot also registers it as a global servlet filter; its `shouldNotFilter` skip of `/api/admin/**` is what stops a user-filter 401 on an admin Bearer. **Keep that skip.** The new `AdminJwtAuthenticationFilter` must NOT be a `@Component` (same trap `AdminTokenFilter`'s KDoc documents): construct it inside `AdminSecurityConfig` and add it with `addFilterBefore(..., UsernamePasswordAuthenticationFilter::class.java)` on the admin chain only.

### Provisioning

No self-signup. First admin comes from `AdminBootstrapRunner` (env-driven, idempotent, no-op once any admin exists; log the creation, never the password). Further admins via `POST /api/admin/accounts` behind the admin chain. Single role in v2.3 (no RBAC); any admin can create admins. Disable = set `disabled_at`.

---

## Decision 2: What happens to `AdminTokenFilter` / `X-Admin-Token`

**Replace, in Phase 19, all at once. Keep nothing of the shared-secret mechanism except two ideas.**

| Piece | Decision | Detail |
|-------|----------|--------|
| `AdminTokenFilter` + `AdminTokenFilterConfig` | **Delete** | Registered on `/api/admin/*`, so it would intercept every new admin endpoint (and the JWT login). It cannot coexist on that pattern. |
| `AdminTokenGuard` + `app.invite.admin-token` / `INVITE_ADMIN_TOKEN` | **Delete** | Remove from `application.yml`, `docs/CONFIGURATION.md`, `AdminTokenGuardStartupTest`. |
| `InviteAdminController`, `WaitlistAdminController` | **Modify** | Same URLs (`/api/admin/invites`, `/api/admin/waitlist/**`). Drop the `X-Admin-Token` `@RequestHeader` and `adminTokenGuard.require(...)`. They are now protected by the admin chain. Write an audit row for invite issuance and waitlist conversion. |
| `TEST_ADMIN_TOKEN` / `TestAdminToken.kt` | **Replace** | 7 test files reference it. Replace with a test helper that creates an admin and mints an admin JWT. |
| Kept ideas | **Keep** | (a) deny-by-default for unmapped admin paths; (b) fail-fast startup validation of secrets. |
| Dual regime (token for legacy routes, JWT for new) | **Rejected** | Two boundaries on one prefix, and the token filter's URL pattern is the whole prefix. A transition window costs more than the one-time update of two controllers and seven test files. PROJECT.md already says "revisit when an operator panel lands". |

Why in Phase 19 and not last: the filter pattern collision is immediate, and every later phase writes `AdminPrincipal`-aware code and audit rows.

### Rate limiting (must change in Phase 19)

`RateLimitFilter` puts **every** `/api/admin/**` request, any method, successes included, into one bucket of 5 per minute per IP (`rate-limit.admin-capacity`). That was right for a shared-secret endpoint and is unusable for a panel (a queue page load plus a few actions exhausts it; browser CORS preflights `OPTIONS` also count).

- `POST /api/admin/auth/login` -> new `ADMIN_LOGIN` family, strict (keep 5/min/IP), plus a per-normalized-email bucket in the service (copy `ReportService`'s `RateLimitBuckets` use) so a distributed guess at one account is throttled.
- Everything else under `/api/admin/**` -> `ADMIN_API` family, generous per-IP (for example 120/min, configurable).
- Exempt `OPTIONS` (the join CORS comment in the file already says preflights must never be throttled for waitlist; apply the same to admin).
- Update `RateLimit*IntegrationTest` expectations that assert the admin 429.

### CORS

If the panel is a browser app on another origin, the admin chain needs its own `CorsConfigurationSource` (mirror `WaitlistCorsPolicy`: explicit origins from `ADMIN_ALLOWED_ORIGINS`, no wildcard, no credentials, allow `Authorization` and `Content-Type`). Blank = no CORS. The existing `corsConfigurationSource()` bean only maps `/api/waitlist`; do not widen it.

---

## Decision 3: Suspend / ban model

**Recommendation: `user_sanctions` table as the single source of truth; no status column on `users`.**

```sql
-- V27
CREATE TABLE user_sanctions (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id          UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  type             VARCHAR(12) NOT NULL,            -- SUSPENSION | BAN
  reason_code      VARCHAR(32) NOT NULL,            -- fixed enum (reuse ReportCategory values + TERMS_VIOLATION)
  reason_text      VARCHAR(1000) NOT NULL,          -- user-visible
  starts_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  ends_at          TIMESTAMPTZ,                     -- NULL only for BAN
  lifted_at        TIMESTAMPTZ,
  lifted_by_admin_id UUID REFERENCES admin_accounts(id),
  created_by_admin_id UUID NOT NULL REFERENCES admin_accounts(id),
  report_id        UUID REFERENCES reports(id),
  CONSTRAINT chk_sanction_type CHECK (type IN ('SUSPENSION','BAN')),
  CONSTRAINT chk_sanction_ends CHECK ((type='BAN' AND ends_at IS NULL) OR (type='SUSPENSION' AND ends_at IS NOT NULL))
);
CREATE INDEX idx_user_sanctions_active ON user_sanctions(user_id) WHERE lifted_at IS NULL;
```

- **Active** = `lifted_at IS NULL AND (ends_at IS NULL OR ends_at > now())`. Suspension expiry is evaluated lazily by that predicate, so there is no scheduler, no sweeper, and no way for a status column to drift from history.
- Suspensions must be finite (`ends_at` required). Indefinite is a ban. This settles the open "suspend duration" question in the design note.
- Ban supersedes suspension; ban-on-banned and suspend-on-banned return 409; `lift` sets `lifted_at` on all active rows. A lift endpoint is required in v2.3 (an admin mistake needs an undo, and it is the only appeal mechanism available without building appeals).
- Do not add a unique partial index on active rows (expired-but-unlifted suspensions would block new ones). Service logic handles stacking.

### `AccountAccessGate`

Caffeine is already a dependency (`RateLimitBuckets`). The gate is a `LoadingCache<UUID, Optional<ActiveRestriction>>`: `expireAfterWrite` 30 s, bounded size, loader = indexed query on `user_sanctions`. Cache the restriction's `ends_at` and compare to `now()` at read time, so an expiring suspension never depends on TTL. Invalidate the key **after commit** (registered `TransactionSynchronization` or an `AFTER_COMMIT` listener), never inside the transaction, otherwise a concurrent reader can reload the pre-commit state and cache it. The 30 s TTL is the multi-instance staleness bound; with the current single instance (in-memory `PresenceRegistry` already assumes one) invalidation makes it immediate.

Alternative considered: uncached per-request DB read in the JWT filter. Correct and simpler, but adds a connection checkout to every authenticated request (`open-in-view: false`). Use the cache.

---

## Decision 4: Where suspend/ban must be enforced

Access tokens last 1 hour (`jwt.access-token-expiry: 3600000`) and the JWT filter never touches the database, so login-time enforcement alone leaves a one-hour hole. The WebSocket path authenticates once at CONNECT and never again. Enforcement must be layered:

| # | Surface | Today | Change | Response |
|---|---------|-------|--------|----------|
| 1 | `AuthService.login` | password check, then `EMAIL_NOT_VERIFIED` gate | After the password check and verified check, `gate.restrictionOf(user.id)`; restricted -> throw. Order matters: unknown email and wrong password stay a generic 401 (no oracle). | `403 ACCOUNT_SUSPENDED` (body: `suspendedUntil`, `reasonCode`, `reasonText`) or `403 ACCOUNT_BANNED`. New exceptions + `GlobalExceptionHandler` entries modeled on `EmailNotVerifiedException`. |
| 2 | `AuthService.refreshToken` | finds token, reuse-detection, expiry, rotate | Check restriction of `storedToken.user` **before** the `revoked` branch. Otherwise a sanction's token revocation makes the client's next refresh look like theft ("Token reuse detected"). | Same 403 codes. The method is `@Transactional(noRollbackFor = InvalidTokenException)`; the new exceptions need no writes. |
| 3 | Sanction time | n/a | `revokeAllUserTokens` (currently `private` in `AuthService`) must become reusable: extract a `SessionRevocationService` or a bulk `UPDATE refresh_tokens SET revoked=true WHERE user_id=? AND revoked=false`, called from `AdminActionService` in the same transaction. | n/a |
| 4 | `JwtAuthenticationFilter` | validates JWT, sets principal, no DB | After validation, `gate.restrictionOf(userId)`; restricted -> write 403 problem JSON with the same `code` and return. Needs a `writeForbidden(response, code, ...)` next to `writeUnauthorized`. Public auth paths are already skipped, so login/refresh (rows 1-2) own those. | `403` so the app does not enter a refresh loop; a 401 would. |
| 5 | WebSocket CONNECT | `WebSocketAuthInterceptor.handleConnect` validates JWT only | Reject restricted users with `MessagingException("Authentication failed")` (do not reveal why; the REST 403 already told the client). | STOMP ERROR frame. |
| 6 | WebSocket live sessions | none; a connected user keeps receiving `/topic/chat/*` and `/user/queue/notifications` | (a) Gate every inbound SEND and SUBSCRIBE in `preSend` (cheap, cached). An exception from the inbound interceptor is returned to the client as a STOMP ERROR frame. (b) Proactively close sessions at sanction time: a `WebSocketSessionTerminator` that, after commit, looks up the user's session ids in `PresenceRegistry` and closes them through a registered `WebSocketHandlerDecorator` that keeps `sessionId -> WebSocketSession`. | (a) is MEDIUM-HIGH confidence, (b) is MEDIUM: Spring does not expose a first-class "close this STOMP session" API and an ERROR frame alone has been reported not to always close the socket (spring-framework #23039). **Flag for phase-level research.** (a) alone is an acceptable floor. |
| 7 | Discovery feed (`SwipeRepository.findDiscoveryFeed`) | two native SELECT branches, both already `JOIN users u` | Add to BOTH branches: `AND NOT EXISTS (SELECT 1 FROM user_sanctions sx WHERE sx.user_id = rc.user_id AND sx.lifted_at IS NULL AND (sx.ends_at IS NULL OR sx.ends_at > now()))` (use `up.user_id` in the human branch). | Restricted users vanish from every feed. |
| 8 | `DiscoveryService.getOwnerProfile`, `getUserProfile`, `swipe` (cat branch and user branch) | `blockService.isBlockedEitherWay` -> pretend-not-exist 404 | Replace with `interactionPolicy.isHidden(...)`. Keeps the same 404 messages. | 404, indistinguishable from absent. |
| 9 | `ChatService.sendMessage`, `getMessages` | `isBlockedEitherWay` -> 404 | Replace with `interactionPolicy.isHidden(...)`. | 404 "Conversation not found". |
| 10 | `MatchService.getMatches` and `ChatService.getConversations` | filter only on `endedAt IS NULL` | Filter out entries whose other user is restricted (post-filter via the cached gate, no new join; both methods already do per-row lookups). | Hidden from lists, reappear on lift/expiry. |
| 11 | `ChatService.deliverUnreadMessages` (reconnect redelivery) | hidden set = ended match or block (`findHiddenConversationIdsForUser`) | Add conversations whose other participant is restricted to the hidden set in Kotlin, **after** the hidden query and before reading undelivered rows, preserving the load-bearing read order documented in the method KDoc (G-18-1). Suppressed rows are marked delivered like today. | No stale previews from a banned sender. |
| 12 | Push: `PushNotificationService.notifyMatch` / `notifyMessage` / `pushToAllDevices` | online/presence decision only | Skip restricted recipients (check at send time; the listener is already async after commit). Do NOT deactivate the user's device tokens at sanction time: the moderation notice itself needs them. | No pushes to sanctioned users for matches/messages. |
| 13 | Ban only: matches | n/a | On BAN also call `matchService.endMatch(bannedId, otherId, "BANNED")` for each active match (`findByUser1IdOrUser2Id` returns active ones). `ended_reason` is `VARCHAR(20)`, fits. Suspension does NOT end matches (reversible; predicates hide them). | Data matches reality for a permanent action. |
| 14 | Existing block predicate | keep | Unchanged. `InteractionPolicy` composes it; `ReportService alsoBlock` keeps calling `BlockService.block` directly. | n/a |

**Not needing change:** profile/photo/cat endpoints for the restricted user themself (rows 1-4 already deny them), `ChatController` (rows 6a/9 cover it), `BlockService.getBlockList` (listing a banned user the viewer blocked is harmless), `ReportService` (reporting a sanctioned user stays allowed and useful as evidence).

**Known residual (document, do not fix in v2.3):** ban evasion by registering a new email. Detecting it needs device/IP signals and is out of scope.

---

## Decision 5: Reports triage and photo-level reports

`reports` (V21) is append-only today, with `reported_id NOT NULL` and a category CHECK. Extend in place (V28):

```sql
ALTER TABLE reports
  ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  ADD COLUMN resolved_at TIMESTAMPTZ,
  ADD COLUMN resolved_by_admin_id UUID REFERENCES admin_accounts(id),
  ADD COLUMN resolution_note VARCHAR(1000),
  ADD COLUMN photo_kind VARCHAR(8),        -- USER | CAT, NULL for user-level reports
  ADD COLUMN photo_id UUID,                -- no FK: polymorphic across two tables
  ADD CONSTRAINT chk_reports_status CHECK (status IN ('OPEN','REVIEWED','ACTIONED','DISMISSED')),
  ADD CONSTRAINT chk_reports_photo CHECK ((photo_kind IS NULL) = (photo_id IS NULL));
CREATE INDEX idx_reports_status_created ON reports(status, created_at);
```

- Existing rows become `OPEN`. The user-facing `POST /api/reports` response and request stay backward compatible (`ReportRequest` gains optional `photoKind` + `photoId`; `ReportResponse` still returns only the id; reporter identity is still never returned to users).
- `ReportService.report` adds, in the existing guard order, a photo check: photo exists, status ACTIVE, belongs to `reportedUserId`, reporter is not the owner. A photo-level report still produces a `ReportCreatedEvent` (operator email unchanged, keep it).
- Triage transitions are atomic conditional updates, the same style as the repo's `markUsed` token claims: `UPDATE reports SET status=:to, resolved_at=..., resolved_by_admin_id=... WHERE id=:id AND status IN ('OPEN','REVIEWED')` and 409 when 0 rows. Two admins resolving the same report cannot both win.
- Admin endpoints: `GET /api/admin/reports?status=&category=&cursor=` (keyset by `(created_at, id)`; the 20-per-page cursor style of discovery is the precedent), `GET /api/admin/reports/{id}` (adds reporter id, prior report count via the existing `countByReportedId`, the target's active sanction, photo thumbnail key), `POST .../{id}/review`, `POST .../{id}/dismiss`. "Actioned" is set by `AdminActionService` when an action carries `reportId`.
- When a sanction is created, offer `resolveOpenReports=true` to mark that user's other OPEN reports ACTIONED in the same transaction.

---

## Decision 6: Photo review queue and photo removal

Photos are visible immediately (`confirmUpload` sets `ACTIVE`); review is after the fact.

### Queue = derived anti-join, not a hook in the upload path

```sql
-- both tables, UNION ALL with a photo_kind discriminator
SELECT 'USER' AS kind, p.id, p.user_id AS owner_id, p.thumbnail_s3_key, p.medium_s3_key, p.created_at
FROM user_photos p
WHERE p.status = 'ACTIVE'
  AND NOT EXISTS (SELECT 1 FROM photo_reviews r WHERE r.photo_kind='USER' AND r.photo_id = p.id)
UNION ALL
SELECT 'CAT', c.id, cp.user_id, c.thumbnail_s3_key, c.medium_s3_key, c.created_at
FROM cat_photos c JOIN cat_profiles cp ON cp.id = c.cat_profile_id
WHERE c.status = 'ACTIVE'
  AND NOT EXISTS (SELECT 1 FROM photo_reviews r WHERE r.photo_kind='CAT' AND r.photo_id = c.id)
ORDER BY created_at ASC, id ASC LIMIT :n
```

- Zero changes to `PhotoService.confirmUpload` / `CatPhotoService.confirmUpload` and no transactional coupling between upload and review. `photo_reviews` has `UNIQUE (photo_kind, photo_id)` so approve is idempotent.
- Add partial indexes `ON user_photos(created_at) WHERE status='ACTIVE'` and the same for `cat_photos`.
- **Backlog decision for Phase 23:** every pre-existing ACTIVE photo appears in the queue on first deploy. Either accept (pre-launch, mostly test data) or seed `photo_reviews` with `APPROVED` + a `LEGACY` marker in the migration. Decide with the operator before migrating.
- Photos with an open photo-level report should sort first: `ORDER BY has_open_report DESC, created_at`. Cheap once ADM-07 exists, so build the queue after photo reports.
- The queue exposes `thumbnailS3Key` / `mediumS3Key` like every other DTO. The bucket is public-read (`StorageService.setPublicReadPolicy`), so no presigning is needed for the panel.

### Removal = tombstone, not row delete

- Set photo `status = 'REMOVED'` (the column is `VARCHAR(20)` with no CHECK, so this needs no schema change) and delete the three S3 objects (`s3Key`, `thumbnailS3Key`, `mediumS3Key`). Every read path already filters `status = 'ACTIVE'` (feed SQL, owner profile, matches, conversations, `listPhotos`), so a REMOVED photo disappears everywhere with no further edits.
- The bucket policy is `Principal: *` read on `bucket/*`: any object left in place is publicly fetchable by key, which clients have already seen. Keeping the original "as evidence" in this bucket would defeat the removal. If evidence retention is required, it needs a private quarantine bucket or prefix with a restricted policy; that is a Phase 21 product decision, default is delete.
- Record who/why in `photo_reviews` (`decision='REMOVED'`, `reason_code`, `reason_text`, `admin_id`). Keep `admin_audit_log.target_id` a plain UUID (no FK) so the audit survives later row cleanup.
- Add `PhotoService.removeAsAdmin(photoId)` and `CatPhotoService.removeAsAdmin(photoId)`. Do not reuse the owner-scoped `deletePhoto(userId, photoId)` (it resolves by `findByIdAndUserId`) and do not call it with the owner's id. Factor the shared "delete the three objects, set status" part out. Re-index `displayOrder` over ACTIVE photos only (the current owner `deletePhoto` re-indexes every row including PENDING; do not copy that).
- Owner-side behavior to define: `deletePhoto` on a REMOVED photo should 404 (it is no longer the owner's photo to manage) so the tombstone survives.
- If removal drops a user's last ACTIVE photo, discovery already excludes them (`EXISTS ... status='ACTIVE'` in both feed branches). No extra code.

---

## Recommended Project Structure

```
src/main/kotlin/com/catspell/api/
├── admin/                              # NEW package: operator-facing only
│   ├── auth/
│   │   ├── AdminAccount.kt, AdminAccountRepository.kt
│   │   ├── AdminJwtService.kt, AdminJwtAuthenticationFilter.kt (plain class)
│   │   ├── AdminSecurityConfig.kt       # @Order(1) chain + admin CORS
│   │   ├── AdminAuthService.kt, AdminAuthController.kt
│   │   ├── AdminBootstrapRunner.kt
│   │   └── AdminPrincipal.kt
│   ├── audit/
│   │   ├── AdminAuditEntry.kt, AdminAuditRepository.kt, AdminAuditService.kt
│   │   └── AdminAuditController.kt      # GET /api/admin/audit
│   ├── controller/                      # AdminReportController, AdminPhotoReviewController, AdminUserController
│   ├── service/                         # AdminActionService, AdminReportService, PhotoModerationService
│   ├── model/                           # DTOs, PhotoKind, PhotoReview(+Repository)
│   └── event/                           # ModerationNoticeEvent, ModerationNoticeListener
├── moderation/                          # EXISTING, shared enforcement kernel lives here
│   ├── model/UserSanction.kt, UserSanctionRepository.kt   # NEW
│   ├── service/SanctionService.kt, AccountAccessGate.kt, InteractionPolicy.kt   # NEW
│   └── (Report*, Block* MOD / unchanged)
├── email/service/ModerationNoticeEmailRenderer.kt          # NEW (escape HTML)
└── common/security/ ...                 # MOD per table above; AdminToken* DELETED
```

**Rationale:** `admin` holds things only an operator can reach and depends on everything else. `moderation` holds the enforcement kernel (`AccountAccessGate`, `InteractionPolicy`) because user-facing packages (`auth`, `discovery`, `chat`, `push`, `common.security`) call it; putting it under `admin` would invert the dependency direction. `auth` -> `moderation` is new but `moderation` -> `auth.model` already exists (`BlockService`), and `common.security` already imports `chat.model`, so there is precedent for the cross-package edges; avoid a Spring bean cycle by keeping the gate dependent only on its repository.

---

## Architectural Patterns

### Pattern 1: Single transactional orchestrator for admin mutations
**What:** `AdminActionService.suspend/ban/lift/removePhoto/dismissReport/...` each runs effect + audit + report resolution + `publishEvent(ModerationNoticeEvent)` in one `@Transactional`.
**When:** every admin mutation, no exceptions. Controllers never call `PhotoService` or `SanctionService` directly.
**Trade-off:** one more layer; in exchange "no action without an audit row" is structural, and the audit/notice cannot disagree with the effect.
```kotlin
@Transactional
fun suspend(adminId: UUID, userId: UUID, cmd: SuspendCommand) {
    val sanction = sanctionService.createSuspension(adminId, userId, cmd)   // inserts row, 409 if banned
    sessionRevocation.revokeAll(userId)                                      // refresh tokens, same txn
    cmd.reportId?.let { reportService.markActioned(it, adminId) }
    audit.record(adminId, "USER_SUSPENDED", "USER", userId, cmd.reasonCode, mapOf("until" to sanction.endsAt))
    publisher.publishEvent(ModerationNoticeEvent.suspended(userId, sanction.reasonText, sanction.endsAt)) // ids + strings only
    // gate invalidation + websocket close are AFTER_COMMIT listeners, not here
}
```

### Pattern 2: AFTER_COMMIT side effects, IDs-only events (reuse of Phases 9 and 14)
**What:** notices (email + push), gate invalidation and WS close run in `@Async @TransactionalEventListener(AFTER_COMMIT)` handlers that swallow and log.
**When:** anything that does I/O or touches in-memory state tied to the DB commit.
**Trade-off:** best-effort delivery. Mitigation: the 403 login body carries the reason for sanctions, and the audit row is the durable record.

### Pattern 3: One predicate seam for "can X see Y"
**What:** `InteractionPolicy.isHidden(viewer, target)` composes block + sanction; every pretend-not-exist 404 goes through it.
**When:** all read and send paths. The two native feed queries cannot call Kotlin, so they carry the SQL twin of the sanction predicate; keep the fragment identical (add a test that seeds a suspended and a banned user and asserts absence from both feed branches).

### Pattern 4: Derived queue (state by absence)
**What:** "needs review" = ACTIVE and no `photo_reviews` row; review = insert a row.
**Trade-off:** needs an anti-join and two indexes; avoids touching the upload path and backfill coordination.

---

## Data Flow

### Admin login and request

```
POST /api/admin/auth/login
  -> RateLimitFilter (ADMIN_LOGIN bucket, per IP) -> admin chain (permitAll)
  -> AdminAuthService: per-email bucket -> find by email -> BCrypt (dummy hash if unknown)
  -> disabled? -> mint admin JWT (iss/aud/ver) -> audit ADMIN_LOGIN -> 200
GET /api/admin/reports   (Authorization: Bearer <admin jwt>)
  -> RateLimitFilter (ADMIN_API) -> AdminJwtAuthenticationFilter: verify key/iss/aud,
     load admin by id, check disabled_at + ver -> ROLE_ADMIN -> controller
```

### Suspend a user (from a report)

```
POST /api/admin/users/{id}/suspend {reasonCode, reasonText, until, reportId}
  -> admin chain -> AdminActionService.suspend (one txn)
       insert user_sanctions, revoke refresh tokens, mark report ACTIONED, insert audit row
     COMMIT
  -> AFTER_COMMIT: AccountAccessGate.invalidate(userId)
                 : close the user's STOMP sessions (PresenceRegistry ids -> decorator map)
                 : ModerationNoticeListener -> email (sendLogged) + push (direct, bypasses restriction gate)
  Next requests by that user:
     REST access token  -> JwtAuthenticationFilter -> gate -> 403 ACCOUNT_SUSPENDED
     refresh            -> AuthService.refreshToken -> 403 ACCOUNT_SUSPENDED
     login              -> AuthService.login -> 403 ACCOUNT_SUSPENDED (after password check)
     others' feed/profile/swipe/chat/matches -> user absent (SQL predicate / InteractionPolicy / list filters)
```

### Remove a photo from the review queue

```
GET /api/admin/photos/review?cursor=   -> anti-join queue (both tables)
POST /api/admin/photos/{kind}/{id}/remove {reasonCode, reasonText, reportId?}
  -> AdminActionService.removePhoto (one txn): status=REMOVED, photo_reviews row,
     audit row, mark linked report ACTIONED
  -> after commit: delete 3 S3 objects (log failures, never roll back), notice to owner
```

Note the S3 deletes are I/O. Existing `deletePhoto` deletes S3 objects inside the transaction (a rollback after a successful delete loses the object). For removal, flip status inside the transaction and do the object deletes AFTER_COMMIT so a failed transaction never destroys an object; a failed delete leaves an orphan object that a later cleanup can retry (log the keys).

### Key data flows

1. **Report -> triage -> action:** user report (OPEN) -> admin list -> review/dismiss or action with `reportId` -> report ACTIONED, `resolved_by_admin_id`, audit row.
2. **Sanction enforcement:** sanction row -> gate (cache) -> eight enforcement surfaces (table above).
3. **Notice:** event with IDs and strings -> renderer -> email + push; the reported user never sees reporter identity, and admin free text is HTML-escaped in email.

---

## New vs Modified: Explicit Inventory

### NEW
- Migrations: **V26** `admin_accounts`, `admin_audit_log`; **V27** `user_sanctions` (+ partial index); **V28** `reports` triage/photo columns, `photo_reviews`, partial photo indexes.
- Package `admin.*` (files in the structure above), `moderation.model.UserSanction*`, `SanctionService`, `AccountAccessGate`, `InteractionPolicy`, `ModerationNoticeEmailRenderer`, `WebSocketSessionTerminator` (+ `WebSocketHandlerDecorator` registration in `WebSocketConfig`).
- Config: `jwt.admin.secret`, `jwt.admin.access-token-expiry`, `ADMIN_BOOTSTRAP_EMAIL/PASSWORD`, `ADMIN_ALLOWED_ORIGINS`, `rate-limit.admin-login-capacity`, `rate-limit.admin-api-capacity`, `app.moderation.gate-ttl-seconds`.
- New exceptions: `AccountSuspendedException`, `AccountBannedException`, `SanctionConflictException`, `ReportAlreadyResolvedException`.

### MODIFIED
| File | Change |
|------|--------|
| `common/config/SecurityConfig.kt` | Becomes `@Order(2)`; remove `/api/admin/**` permitAll. |
| `common/security/JwtAuthenticationFilter.kt` | Restriction gate + `writeForbidden`; keep admin skip. |
| `common/security/WebSocketAuthInterceptor.kt` | Gate on CONNECT / SEND / SUBSCRIBE. |
| `common/security/RateLimitFilter.kt` | New bucket families, OPTIONS exempt. |
| `chat/config/WebSocketConfig.kt` | Register session-tracking decorator. |
| `auth/service/AuthService.kt` | Login and refresh gates; session revocation extracted/exposed. |
| `discovery/model/SwipeRepository.kt` | Sanction predicate in both feed branches. |
| `discovery/service/DiscoveryService.kt` | 4 call sites -> `InteractionPolicy`. |
| `chat/service/ChatService.kt` | 2 call sites -> `InteractionPolicy`; conversation list filter; hidden-set addition in `deliverUnreadMessages`. |
| `match/service/MatchService.kt` | `getMatches` filter. |
| `push/service/PushNotificationService.kt` | Skip restricted recipients for match/message pushes. |
| `profile/service/PhotoService.kt`, `cat/service/CatPhotoService.kt` | `removeAsAdmin`; owner delete of REMOVED -> 404; ACTIVE-only re-index. |
| `moderation/model/Report.kt`, `ReportRepository.kt`, `ReportRequest.kt`, `service/ReportService.kt` | Triage fields, photo target, conditional-update resolution queries. |
| `invite/controller/InviteAdminController.kt`, `waitlist/controller/WaitlistAdminController.kt` | Remove token header/guard; add audit rows. |
| `common/exception/Exceptions.kt`, `GlobalExceptionHandler.kt` | New 403/409 handlers with `code` property. |
| `common/config/OpenApiConfig.kt`, `docs/openapi.yaml`, `docs/CONFIGURATION.md`, `application.yml` | Admin scheme/group, new config, drop `INVITE_ADMIN_TOKEN`. |
| Tests | 7 files using `TEST_ADMIN_TOKEN`, `AdminTokenGuardStartupTest`, rate-limit tests, `OpenApiIntegrationTest`. |

### DELETED
`AdminTokenFilter.kt` (incl. `AdminTokenFilterConfig`), `AdminTokenGuard.kt`, `AdminTokenGuardStartupTest.kt`, `TestAdminToken.kt`, `AdminAuthException` usages (the class can stay if the new entry point reuses the generic 401 body).

### UNCHANGED (verified)
`BlockService`/`BlockRepository` (composed, not edited), `EmailSender` seam, `PushProvider` seam, `PresenceRegistry` (read-only use), user `JwtService`, `RefreshToken` entity, the existing report operator email.

---

## Suggested Build Order (dependency-driven)

| Phase | Name | Contents | Depends on | Why here |
|-------|------|----------|------------|----------|
| 19 | Admin identity and boundary | V26; admin accounts, `AdminJwtService`, admin chain, login/me/create, bootstrap runner, rate-limit family split, admin CORS, migrate invites + waitlist controllers, delete `AdminToken*`, test helper, audit service + log. | none | The `/api/admin/*` filter collision forces this first; every later phase needs `AdminPrincipal` and the audit writer. Highest test-churn phase, but mechanical. |
| 20 | Sanction model and enforcement | V27; `UserSanction`, `SanctionService`, gate, `InteractionPolicy`; login/refresh/JWT filter/STOMP/feed SQL/profile/swipe/chat/lists/redelivery/push enforcement; tests seed sanctions directly through the repository (no admin endpoint needed). | none (parallelizable with 19 after V26 FK is decided; see note) | Riskiest, widest blast radius, and independently testable. Doing it before the admin endpoints means the endpoints are thin and the enforcement matrix is proven first. |
| 21 | Admin user actions and notices | `AdminActionService`; suspend / ban / lift endpoints; `removeAsAdmin` for both photo kinds + tombstone; session revocation extraction; `ModerationNoticeEvent` + email/push renderer and listener; WS session terminator; audit read endpoint. | 19, 20 | Needs admin principal/audit (19) and the sanction model (20). Photo removal lives here because both triage and the queue call it. |
| 22 | Reports triage and photo reports | V28 (reports columns); `ReportService` photo target (ADM-07); admin list/detail/review/dismiss; auto-ACTIONED on action with `reportId`; bulk-resolve option. | 19, 21 | Triage links to actions (21). ADM-07 must exist before the queue can prioritize reported photos. |
| 23 | Photo review queue | `photo_reviews`, derived queue, approve/remove, report-priority ordering, legacy-backlog decision, indexes. | 19, 21, 22 | Pure read model plus two existing actions; lowest risk, last. |

Note on 19 vs 20: `user_sanctions.created_by_admin_id` FKs `admin_accounts`, so V26 precedes V27; the Kotlin enforcement work in 20 does not depend on 19 and can overlap if two people are working. With one developer, keep 19 first.

---

## Scaling Considerations

| Concern | Now (single instance, pre-launch) | 10K users | 1M users |
|---------|-----------------------------------|-----------|----------|
| Gate lookups | Caffeine 30 s, one indexed query per user per 30 s | unchanged | Shared invalidation needed (Redis/pub-sub) alongside the presence registry; TTL bounds staleness meanwhile |
| Feed sanction predicate | `NOT EXISTS` on partial index, negligible | negligible | Consider a denormalized `restricted` flag if the feed query plan regresses |
| Review queue anti-join | Fine | Fine with partial indexes | Materialize a `needs_review` table |
| Admin audit table | Tiny | Tiny | Partition by month |
| WS force-close | Single-node map | Single-node map | Needs cross-node broadcast, same blocker as presence |

First bottleneck will be the feed query's extra subquery per branch, not the gate.

---

## Anti-Patterns

### Anti-Pattern 1: Role flag on `users` for admins
**Why wrong:** one stolen app JWT or signup path escalates to operator. Already rejected by the design note; the separate key, issuer, audience, table and principal type are what enforce it.

### Anti-Pattern 2: Enforcing only at login or only in the feed query
**Why wrong:** access tokens live 1 h and STOMP sessions never re-authenticate, so a suspended user keeps full access. Use the layered table above.

### Anti-Pattern 3: Making the admin filter a `@Component`
**Why wrong:** Spring Boot registers every `Filter` bean globally (this is why `AdminTokenFilter` is deliberately not a component). A global admin filter would run on user paths.

### Anti-Pattern 4: Denormalized `users.status` plus a sanctions history table
**Why wrong:** two writers, drift on expiry, and every lift must remember both. One table plus a lazily evaluated predicate has no sweeper and no drift.

### Anti-Pattern 5: Deactivating device tokens on sanction
**Why wrong:** the moderation notice needs them. Gate match/message pushes by restriction instead.

### Anti-Pattern 6: I/O inside the admin transaction
**Why wrong:** the codebase's own rule (Phases 9, 14): email, FCM and S3 deletes happen AFTER_COMMIT and never roll back the domain write. Cache invalidation and WS close also belong after commit.

### Anti-Pattern 7: Pre-approval gate or `PENDING_REVIEW` photo status
**Why wrong:** contradicts the decided post-moderation model and would break the ACTIVE-only query contract every read path relies on.

### Anti-Pattern 8: Hard-deleting the photo row on admin removal
**Why wrong:** loses the report -> action -> audit chain. Tombstone the row, delete the objects.

---

## Integration Points

### External services

| Service | Pattern | Notes |
|---------|---------|-------|
| Email (Resend / logging) | `EmailSender.sendLogged` from `ModerationNoticeListener` | HTML-escape admin text in the new renderer (the existing `ReportEmailRenderer` interpolates user text unescaped; do not copy that). Never include reporter identity. |
| FCM | `PushSendService.send` directly for notices | Bypasses the restriction gate that `notifyMatch/notifyMessage` apply. |
| S3 / MinIO | `StorageService.deleteObject` x3 per removed photo, AFTER_COMMIT | Public-read bucket; deletion is the only real removal. |

### Internal boundaries

| Boundary | Communication | Notes |
|----------|---------------|-------|
| `admin` -> `moderation`, `profile`, `cat`, `auth` | Direct service calls from `AdminActionService` only | Controllers never reach domain services directly. |
| `auth`, `discovery`, `chat`, `push`, `common.security` -> `moderation` | `AccountAccessGate`, `InteractionPolicy` | One-way; gate depends only on its repository to avoid bean cycles. |
| `admin` -> `push`/`email` | Domain event, AFTER_COMMIT | IDs and strings only. |
| `moderation.ReportService` <-> `admin` | `ReportService` owns user-facing creation; `AdminReportService` owns triage transitions | Same table, two services; keep transitions in the admin side. |

---

## Open Questions to Resolve in Phase Research

- **Forced STOMP session close** (Phase 21, MEDIUM): confirm a `WebSocketHandlerDecorator` that maps session id to `WebSocketSession` works with `PresenceRegistry` ids on Spring 7; fall back to inbound gating only.
- **Admin refresh tokens vs 60-minute re-login** (Phase 19): confirm with whoever builds the panel.
- **Evidence retention for removed photos** (Phase 21): delete (default) vs private quarantine bucket.
- **Legacy photo backlog in the review queue** (Phase 23): accept or seed as approved.
- **Appeals**: out of scope; the only path is a human lifting the sanction via the admin API after an out-of-band contact. State this in the user-facing 403 text.

## Sources

- Codebase (HIGH): `SecurityConfig`, `AdminTokenFilter`, `AdminTokenGuard`, `JwtAuthenticationFilter`, `JwtService`, `WebSocketAuthInterceptor`, `RateLimitFilter`, `AuthService`, `BlockService`, `ReportService`, `PhotoService`, `CatPhotoService`, `SwipeRepository`, `DiscoveryService`, `ChatService`, `MatchService`, `PushNotificationService`, `PresenceRegistry`, `StorageService`, migrations V1-V25, `build.gradle.kts` (Spring Security 7.1.0, jjwt 0.12.6, Caffeine).
- [Spring Security 7.0 Java configuration (multiple SecurityFilterChain, securityMatcher, ordering)](https://docs.spring.io/spring-security/reference/7.0/servlet/configuration/java.html) (MEDIUM: verify against 7.1 when implementing)
- [Spring Framework STOMP interceptors](https://docs.spring.io/spring-framework/reference/6.2/web/websocket/stomp/interceptors.html) (MEDIUM)
- [spring-framework#23039: server does not close the connection after an interceptor-sent ERROR frame](https://github.com/spring-projects/spring-framework/issues/23039) (LOW-MEDIUM: single issue report, behavior may have changed)

---
*Architecture research for: v2.3 Admin Moderation on Cat Spell backend*
*Researched: 2026-12-10*
