# Pitfalls Research

**Domain:** Admin moderation (admin accounts, report triage, post-moderation photo review, remove-photo / suspend / ban) added to an existing Kotlin/Spring Boot dating-app backend (v2.3)
**Researched:** 2026-12-10
**Confidence:** HIGH for codebase-specific findings (read from source: `JwtAuthenticationFilter`, `JwtService`, `WebSocketAuthInterceptor`, `SecurityConfig`, `AdminTokenFilter`, `PhotoService`, `StorageService`, `AuthService`, `ReportService`, V21 reports migration). MEDIUM for GDPR/retention (general practice, not legal advice; confirm with counsel before launch).

## What the existing code means for this milestone

Facts that drive the pitfalls below (verified in source):

- Access JWT (HS512, 1 h TTL, `jwt.access-token-expiry=3600000`) carries only `sub` + `email`. `JwtAuthenticationFilter` builds an authentication with **no authorities and no DB lookup**, so nothing checks user status per request.
- Refresh tokens last 30 days; `AuthService.refreshToken` mints a new access token **without re-checking the user** (no status, no `emailVerifiedAt`). `login` checks password and `emailVerifiedAt` only.
- `WebSocketAuthInterceptor` validates the JWT **only on STOMP CONNECT** and only the SUBSCRIBE participant check afterwards. `SEND` is not re-authenticated. An established session outlives token expiry and any later suspension.
- `/api/admin/**` is `permitAll()` in Spring Security and guarded by the servlet-level `AdminTokenFilter` (one shared secret, no identity). `JwtAuthenticationFilter.shouldNotFilter` skips `/api/admin/**` entirely.
- `/ws/**` is `permitAll()`. `anyRequest().authenticated()` accepts any validly signed JWT.
- `PhotoService.deletePhoto` **hard-deletes** the S3 object, thumbnail and medium rendition, then the row. There is no soft state, no evidence copy.
- `StorageService.setPublicReadPolicy()` sets a **public `s3:GetObject` on `bucket/*`**. Anyone with a key URL can read the object. Keys are `photos/{userId}/{uuid}.{ext}`, `thumbnails/{userId}/{photoId}.jpg`, plus a medium key, and cat photos have their own set.
- `reports.reporter_id` / `reported_id` are `ON DELETE CASCADE` against `users`. Report evidence disappears when either user row is deleted.
- Report has `category` + `details` only. No status, no photo reference, no resolution fields.
- One bidirectional block predicate is reused by discovery (4 call sites in `DiscoveryService`), swipes, chat (2), block service. Suspension/ban visibility must hook into the same places or it will leak.
- Migrations are at V25. Next free number is V26.

---

## Critical Pitfalls

### Pitfall 1: Admin and app JWTs are interchangeable (privilege escalation / confused deputy)

**What goes wrong:**
Admin login mints a JWT with the same secret, issuer, algorithm and claim shape as app tokens, and admin endpoints are gated by "has a valid JWT" or by a `role` claim. Two failures follow. (a) An admin token is accepted on app endpoints (`/api/profile`, `/ws`) because `JwtService.validateToken` verifies only the signature, and the admin subject is treated as a user id. (b) An app token whose `sub` happens to be (or is crafted to be) an admin id, or any app token, is accepted on `/api/admin/**` because `anyRequest().authenticated()` is satisfied.

**Why it happens:**
The shortest path is reusing `JwtService` and `JwtAuthenticationFilter`. Today the filter deliberately skips `/api/admin/**`; when the shared-token filter is replaced, the temptation is to delete the skip and let one filter serve both. `permitAll()` on `/api/admin/**` means a handler that forgets its own check is open to the world once the servlet-level `AdminTokenFilter` is gone.

**How to avoid:**
- Separate token type, not just a role claim: distinct signing key (`admin.jwt.secret`), distinct `iss`/`aud` (`catspell-admin`), and a mandatory `typ`/`scope` check. `JwtService.validateToken` for the app must reject anything whose `aud` is admin, and the admin validator must reject app tokens. Prefer a second `AdminJwtService` bean so neither can be called with the other's key.
- Two `SecurityFilterChain` beans with `securityMatcher("/api/admin/**")` (admin chain, `@Order(1)`) and the existing chain for everything else. The admin chain has its own filter, its own `authorizeHttpRequests { anyRequest().hasAuthority("ADMIN") }`, and **no `permitAll`**. Remove the `/api/admin/**` permitAll from the app chain so an admin path that falls into the app chain is rejected by default.
- Short admin access TTL (10-15 min), no long-lived admin refresh unless rotated with theft detection like the app's.
- Do not put admins in `users`. Separate `admin_accounts` table (already the decision); app `UserRepository.findById(adminSubject)` must not be able to resolve an admin.
- Keep the shared `X-Admin-Token` working only for the existing invite/waitlist endpoints during migration, and decide explicitly when it is retired. Never let `X-Admin-Token` satisfy the new admin chain (it has no identity, so audit attribution breaks).

**Warning signs:**
- A test where an admin JWT calls `GET /api/profile` returns 200.
- A test where an app JWT calls `GET /api/admin/reports` returns anything but 401/403.
- `shouldNotFilter` still lists `/api/admin` in the app filter after the new chain exists (harmless only if the admin chain is truly separate; verify).
- New admin controller without a security integration test for "no token", "app token", "admin token wrong key".

**Phase to address:** Admin accounts and authentication (first phase). Must be done before any admin endpoint exists.

---

### Pitfall 2: Suspended/banned users keep access through unexpired access JWTs and refresh tokens

**What goes wrong:**
The admin suspends or bans a user, but the user keeps using the API for up to an hour (valid access JWT) and can refresh indefinitely (30-day refresh token), because neither `JwtAuthenticationFilter` nor `refreshToken()` consults user status. A banned user can also log in again because `login` only checks password and email verification.

**Why it happens:**
Stateless JWT design: status lives in the DB, the filter never reads it. The existing session-revocation pattern (`revokeAllUserTokens`) only kills refresh tokens, and was designed for password changes, not for status.

**How to avoid:**
- Add `status` (`ACTIVE | SUSPENDED | BANNED`), `suspended_until`, `status_reason`, `status_changed_at` to `users` (V26). Treat suspension as time-bound with lazy expiry (compare `suspended_until` to `now()` at read time; do not depend on a scheduler to flip the flag).
- Enforce at **three** choke points, not one:
  1. `login`: after the password check (keep enumeration-safe ordering as done for `EMAIL_NOT_VERIFIED`), return a distinct `403 ACCOUNT_SUSPENDED` / `ACCOUNT_BANNED` with the reason code and `until`.
  2. `refreshToken`: load the user and reject non-active; on reject do not mint, and revoke the family.
  3. Per-request: either (a) a status check in the JWT filter backed by a small bounded cache (Caffeine, 30-60 s TTL, evicted on status change), or (b) shorten access TTL. Option (a) is recommended: a full DB hit per request is acceptable at this scale but the cache keeps it cheap; evict the key on suspend/ban so enforcement is immediate on a single instance.
- On suspend/ban in the same transaction: `revokeAllUserTokens(user)`, delete device tokens (so no push to a banned user), evict the status cache, and force-disconnect WebSocket sessions (Pitfall 3).
- Decide ban semantics up front (design note lists this as Open): recommended — ban is permanent and blocks login; email stays reserved (so re-register with the same email fails); suspend is time-bound and blocks login/API but profile is hidden. Decide whether a suspended user can still read data export or appeal (see UX pitfalls).

**Warning signs:**
- Test: suspend user, reuse previously issued access token, `GET /api/profile` still 200.
- Test: suspend user, `POST /api/auth/refresh` still returns tokens.
- `grep -rn "status" JwtAuthenticationFilter.kt` finds nothing.
- Suspension implemented only as "set a flag and hide from discovery."

**Phase to address:** Enforcement phase (suspend/ban actions). The status columns and the three enforcement points must land together; do not ship the admin "suspend" button before login/refresh/filter enforcement.

---

### Pitfall 3: WebSocket sessions and push survive suspension

**What goes wrong:**
`WebSocketAuthInterceptor` authenticates only at STOMP `CONNECT`. A suspended or banned user with an open session keeps sending chat messages (and receiving them) until they disconnect, regardless of JWT expiry. In-memory presence (`PresenceRegistry`) still counts them as online, so push suppression decisions are also stale. Device tokens left in place keep delivering push for matches/messages to a banned user (and the app deep-links them in).

**Why it happens:**
Spring STOMP only runs the channel interceptor's CONNECT branch once per session. `/ws/**` is `permitAll`, so there is no per-frame auth. The current design has the same flaw for token expiry, but nobody notices until an adversary (a banned harasser) is the one holding the session.

**How to avoid:**
- Re-check status on `SEND` (and `SUBSCRIBE`) in `WebSocketAuthInterceptor.preSend`, using the same cached status lookup as the HTTP filter. Throw `MessagingException` to close the frame. Cheap and closes the gap for sends.
- On suspend/ban, actively terminate sessions. Use `SimpUserRegistry` (already injected in `WebSocketHealthIndicator`) to find the user's sessions and disconnect them (send an ERROR/close via `SubProtocolWebSocketHandler`/a `WebSocketSession` registry keyed by user). Remember the registry is in-memory, single-instance (documented decision); if horizontal scale arrives this needs a pub/sub, record as known limit.
- Remove the user from `PresenceRegistry` on terminate; delete `device_tokens` rows for the user; make `PushNotificationService` skip non-active recipients as a defense in depth (covers the race where an event is already queued).
- Make `ChatService.sendMessage` reject when the sender's status is non-active (service-level guard, not only interceptor), and treat messages **to** a suspended user as undeliverable-but-retained (consistent with block semantics: history kept, conversation locked).

**Warning signs:**
- Integration test: open STOMP session, suspend user via admin API, `SEND` succeeds.
- `StompPresenceListener` still lists the user after ban.
- Push test shows `PushProvider.send` invoked for a banned recipient.

**Phase to address:** Enforcement phase, same as Pitfall 2. Needs a dedicated Testcontainers STOMP test (existing chat tests give the harness).

---

### Pitfall 4: Suspended/banned users still visible (discovery, profile, chat, matches, referrals)

**What goes wrong:**
Status is enforced for the actor but the target is still reachable: a banned user's cat card still appears in other people's swipe feed, `GET /api/users/{id}` returns the profile, existing matches/conversations show them, swipes on them create matches, and invited referrals keep attribution. Photos served from the public bucket remain loadable.

**Why it happens:**
v2.2 centralized only the **block** predicate. Discovery (4 sites), swipe lookup, chat (2) and profile detail each embed it in native SQL/JPQL. Adding "and target is active" means touching every one of those sites, and one forgotten site is a leak. Nothing in the type system guarantees coverage.

**How to avoid:**
- Extend the existing block predicate rather than adding a parallel one: define "hidden from viewer" = blocked either way OR target status != ACTIVE (with lazy `suspended_until` expiry). One SQL fragment/function, used by every call site found by `grep -rn "blocks" src/main` (10 hits across 5 files today). Add a coverage test per read/send path ("pretend-not-exist 404" for hidden targets, mirroring Phase 13).
- Matches/conversations: treat like unmatch/block soft state (history kept, conversation locked), reuse the Phase 18 reconnect-redelivery suppression so stale previews never push for hidden conversations. Do not delete matches or messages (evidence, reversibility on suspend expiry).
- On unsuspend, hidden conversations must reappear exactly as they were; test the round trip.
- Pretend-not-exist applies to the **moderated user's viewers** (they see 404), but the moderated user must get an explicit, honest status on their own login (Pitfall 2), not a silent shadow state. Do not invent shadow-banning unless it is a deliberate decision.

**Warning signs:**
- A new native query that joins `users` without referencing the shared hidden-predicate.
- Banned user's id still resolvable via `GET /api/users/{id}` from an unrelated user.
- Match created with a suspended user after suspension.

**Phase to address:** Enforcement phase. Add a "hidden-target matrix" test as the acceptance criterion.

---

### Pitfall 5: Audit log has gaps (written outside the transaction, mutable, or missing reads)

**What goes wrong:**
(a) The action commits but the audit row is written in a separate transaction/`AFTER_COMMIT` listener that fails or is skipped, leaving an unlogged suspension. (b) The audit row is written, then the action rolls back, leaving a log of something that never happened. (c) Log rows have no actor (because of the shared token), or the actor is just a free-text name. (d) The admin can UPDATE/DELETE audit rows, or `ON DELETE CASCADE` on an admin or target FK removes history. (e) Reads of sensitive data (viewing a reporter's identity, viewing a photo under review) are not logged. (f) Failed/denied attempts are not logged. (g) Reason text is optional so the log says "suspended" with no why.

**Why it happens:**
The project's established idiom for side effects is `AFTER_COMMIT` async events (push, operator email). That is right for notifications and wrong for audit, where the log must be atomic with the action. Copying the pattern gives at-most-once audit.

**How to avoid:**
- Write the audit row **in the same transaction** as the state change, from one `ModerationActionService` that every admin mutation goes through (single choke point; no controller writes to repositories directly). Rolling back the action rolls back the log, and vice versa.
- Append-only: `moderation_audit_log` with `admin_id` FK `ON DELETE RESTRICT` (deactivate admins, never delete), `target_user_id` stored **without** cascade (plain UUID, no FK, or `ON DELETE SET NULL` plus a copied identifier), `action`, `reason_code`, `reason_text`, `before`/`after` status, `report_id`, `photo_id`, `ip`, `created_at`. Revoke UPDATE/DELETE from the app DB role if feasible, or at least no repository `delete`/`save`-update methods and a DB trigger rejecting UPDATE/DELETE.
- Require `reason_code` (enum) for every destructive action; validation error otherwise. This same reason is what is sent to the user (Pitfall 10).
- Log denied attempts and sensitive reads (view report with reporter identity, view photo-review item) at lower detail; these are cheap and are what an investigation of insider abuse needs.
- Never log secrets or full message content; reference ids.

**Warning signs:**
- Audit written by an `@TransactionalEventListener(AFTER_COMMIT)` or `@Async` method.
- `AuditLog` entity has a Spring Data `delete` available, or `setX` mutators.
- An admin mutation endpoint whose test does not assert an audit row exists, and that a failed action leaves none.

**Phase to address:** Admin accounts phase (create the table and `ModerationActionService`/audit port) so every later action phase is forced through it. Verify in each action phase.

---

### Pitfall 6: IDOR and mass-exposure on admin queue endpoints

**What goes wrong:**
(a) Admin endpoints take `{userId}`/`{photoId}`/`{reportId}` and act on whatever is passed, with no check the object is in a state the action applies to (remove a photo that is not under review, close a report already resolved). (b) Admin list endpoints return raw entities (reporter email, password hash, DOB, device tokens) because the DTO was lazily the entity. (c) The **app-side** endpoints gain new fields (e.g. photo `moderationStatus`, user `status`) that leak moderation state to other users. (d) Admin-only lookups like "get reports about user X" expose the **reporter identity** to anyone with any admin role. (e) Predictable pagination/sort params allow full enumeration of all users.

**Why it happens:**
Admin APIs are treated as trusted, so object-level authorization and field-level minimization are skipped. In this codebase, app endpoints use `findByIdAndUserId`; the admin side has no equivalent ownership anchor, so every lookup is by raw id.

**How to avoid:**
- Explicit admin DTOs only. Never serialize `User`, `Report`, `UserPhoto` entities. Define exactly which fields an admin sees; do not include `passwordHash`, tokens, device tokens, exact GPS (coarse location if needed).
- State-machine guards on each action: remove-photo only if photo ACTIVE; report transitions `OPEN → IN_REVIEW → RESOLVED|DISMISSED` enforced in one service; conditional UPDATE for transitions (see Pitfall 7).
- Pagination: max page size cap (e.g. 50), keyset or capped offset, whitelist of sortable columns.
- Permission tiers if more than one admin role is wanted: at minimum `MODERATOR` (triage, remove photo, suspend) vs `ADMIN` (ban, manage admins). Ban and admin management should require the higher authority. Keep this small; one extra role, enforced via `hasAuthority`.
- Response shape never reveals whether a hidden app-side resource exists to a non-admin (admin chain is separate, so this is only a concern for new fields on app DTOs; keep `status`/`moderation_*` out of every app response).
- Add an automated test that walks every admin route and asserts 401 for no token and 401/403 for an app token (reflection over `RequestMappingHandlerMapping`), so a new route cannot ship unprotected.

**Warning signs:**
- Controller returns `ResponseEntity<User>` or `List<Report>`.
- Report detail DTO includes `reporter.email` by default.
- `@PathVariable id: UUID` handler with no state check.
- App `PhotoResponse` gains a `moderationStatus` field.

**Phase to address:** Reports triage phase and photo review phase (DTO and state-machine design), with the route-sweep test created in the admin accounts phase.

---

### Pitfall 7: Race conditions in queue claiming and state transitions

**What goes wrong:**
Two moderators open the same report or photo review item and both act: duplicate suspensions, double notifications to the user, conflicting resolutions (one dismisses, one bans), or a report resolved while another admin is mid-edit. A naive "list OPEN, then update" claim lets both succeed. Also, a photo removed by the owner (self-delete) while an admin reviews it produces a 404 or an orphaned review row.

**Why it happens:**
Read-check-write without atomicity. The project already learned this lesson for tokens (`markUsed` conditional UPDATE, invite single-use), but queue items are a new domain where the habit is easy to forget.

**How to avoid:**
- Claim with an atomic conditional UPDATE, same idiom as `passwordResetTokenRepository.markUsed`:
  `UPDATE reports SET status='IN_REVIEW', assigned_admin_id=:admin, claimed_at=now() WHERE id=:id AND (status='OPEN' OR (status='IN_REVIEW' AND claimed_at < now() - interval '15 minutes'))` and branch on rows-affected (0 means 409 Conflict). Alternatively `SELECT ... FOR UPDATE SKIP LOCKED` for "give me the next item." Use one or the other consistently.
- Claims expire (lease with `claimed_at`) so an abandoned item returns to the queue; no permanent lock from a moderator who closed the tab.
- Resolving requires the resolver to hold the claim, or uses optimistic locking (`@Version` on `Report`/photo review) with 409 on mismatch.
- Idempotent actions: suspending an already-suspended user is a no-op that still records who tried (or extends only on explicit request); notification is sent only when the transition actually happened (rows-affected = 1), not on every call. This prevents double-notification.
- Photo review: lock the photo row (`FOR UPDATE`) in the remove-photo transaction and handle "already deleted by owner" as a successful no-op with a logged outcome.
- Test with real concurrency (two threads / `CountDownLatch`) against Testcontainers Postgres. H2 would hide this; the project's no-H2 rule already helps.

**Warning signs:**
- `findById` then `save` in a claim method; no `@Version`, no conditional UPDATE.
- Notification sent from the controller before the transition is confirmed.
- No concurrency test in the phase's test plan.

**Phase to address:** Reports triage phase (claim/resolve) and photo review phase. Establish the claim helper once and reuse.

---

### Pitfall 8: Removing a photo destroys the evidence (and leaves content live)

**What goes wrong:**
Reusing `PhotoService.deletePhoto` for admin removal hard-deletes the S3 object, thumbnail and medium rendition and the row. Consequences: (a) no evidence for an appeal, a repeat-offender case, or a legal/law-enforcement request (CSAM or threats require preservation, not destruction, in many jurisdictions; escalation and reporting duties vary by country, get counsel input); (b) the audit row references a photo that no longer exists; (c) the report that triggered it points at nothing. Conversely, if you only soft-delete the row but leave the object, the content stays **publicly readable** because the bucket policy grants anonymous `GetObject` on `*` and the URLs are in matches' cached feeds.

**Why it happens:**
Two goals conflict: take it down now vs keep it for evidence. The code's only existing path is hard delete, and user-delete semantic ("I don't want this photo") differs from moderation-removal semantic ("this is evidence").

**How to avoid:**
- Moderation removal is a different operation: **move, don't delete.** In one flow: (1) mark row `status='REMOVED'` with `removed_by_admin_id`, `removed_reason`, `removed_at`, (2) `copyObject` each key (original, thumbnail, medium) to a private quarantine prefix or separate bucket (`quarantine/{photoId}/...`) that has **no public-read policy** and restricted IAM, (3) then delete the public keys. Copy-then-delete order, never the reverse.
- Scope the public-read policy: today it is `bucket/*`. Either put quarantine in a second private bucket, or change the policy to explicit prefixes (`photos/*`, `thumbnails/*`, plus cat/medium prefixes) so `quarantine/*` is never public. Verify with an unauthenticated GET in a test against MinIO.
- Removal must also cover the **renditions** (`thumbnail_s3_key`, `medium_s3_key`) and the equivalent `cat_photos` path (`CatPhotoService`, `CatProfileService` have their own delete code). A review queue that covers only `user_photos` lets cat photos (the product's core content) bypass moderation. Decide explicitly that cat photos are in scope and share one removal service.
- Restoring after a wrongful removal (appeal) = copy back and flip status; keep the capability in the data model even if there is no UI in v2.3.
- Keep the row, FKs and audit reference intact; exclude `REMOVED`/`PENDING` from `listPhotos`, feed, profile detail and rendition responses (they currently filter `status == "ACTIVE"` in places; audit all of them, plus `PhotoRenditionBackfillService`, which iterates photos and could re-create renditions for a removed one).
- Photo-level report: the design notes say reports are user-level only. A "photo reported" context (photo id on the report) is what makes removal traceable; either add nullable `photo_id` on reports or snapshot photo keys into the audit entry at action time.
- Do not rely on CDN/cache invalidation as the takedown. The bucket serves objects directly via public URL; if a CDN is added later, removal needs an invalidation step. Record as a launch note.

**Warning signs:**
- Admin remove endpoint calls `photoService.deletePhoto(...)`.
- No `REMOVED` status; `listPhotos` filter is the only thing hiding it.
- Unauthenticated GET to a removed key still returns the image (copy was made but original not deleted, or bucket policy covers quarantine).
- Cat photo moderation not planned.

**Phase to address:** Photo review / remove-photo phase. The quarantine and bucket-policy change is the first task in that phase.

---

### Pitfall 9: S3 deletion is not transactional with the database

**What goes wrong:**
`deletePhoto` calls S3 delete inside the `@Transactional` method, then deletes the row. If the S3 delete succeeds and the DB commit fails, the row exists pointing at a missing object (broken image in the app). If the DB commit succeeds and S3 fails (network, 5xx), the object lives on publicly as an orphan, which for moderation is the worst failure: content you "removed" is still reachable. `PhotoService.expire` swallows S3 failures with `runCatching`; copying that pattern to moderation silently leaves removed content online. AWS `deleteObject` on a missing key returns success, so retries are idempotent (good), but a failed copy before delete (Pitfall 8) must abort the removal.

**Why it happens:**
There is no two-phase pattern here; ordering is the only control. Failures during S3 calls are logged and forgotten.

**How to avoid:**
- Outbox-style deferred deletion: in the DB transaction, set status `REMOVED` (content now hidden from every API path) and insert a `storage_cleanup` job row (keys to delete/copy, attempts, next_attempt_at). A scheduled job (the project already has `PendingPhotoCleanupJob` as a model) performs copy/delete idempotently and retries with backoff; alert (log + health indicator) when attempts exceed N. Because the API hides `REMOVED` immediately, a delayed S3 delete does not expose content through the app, only through a direct URL; keep the delay short and monitor.
- Do not catch-and-ignore S3 errors in the moderation path; surface them to the job state.
- Consider S3 versioning on the bucket for an extra safety net, and a lifecycle rule for the quarantine prefix (Pitfall 12).
- Treat "photo not found in S3" as success (idempotent).
- Test with the MinIO container: fail the delete (stop container or stub client) and assert the job row remains and the API already hides the photo.

**Warning signs:**
- `runCatching { storageService.deleteObject(...) }` in moderation code.
- Removal handler returns 200 while only logging a warning on S3 failure.
- No metric/health signal for pending cleanup jobs.

**Phase to address:** Photo review / remove-photo phase (design the cleanup job there; reuse for ban-time asset cleanup if ever needed).

---

### Pitfall 10: Notification leaks the reporter's identity (or moderation internals)

**What goes wrong:**
The "you were suspended / photo removed, reason: ..." message to the affected user includes or implies who reported: the report `details` text copied verbatim ("my ex, Sarah, ..."), "you were reported by someone you matched with," a timing correlation (report submitted, action in the same minute), the category plus a specific conversation reference, or the reason free text typed by an admin pasting the reporter's words. The Phase 14 design promise is "reporter identity never exposed"; this milestone is where that promise is most likely to be broken. Also: an `ON DELETE` or API change that adds `reporter` to a user-visible DTO.

**Why it happens:**
The notification template is built from the report row for convenience; admins paste details into the reason field; "also block" plus a visible block event gives the target a strong hint.

**How to avoid:**
- The user-facing notice is built **only** from an admin-chosen `reason_code` (enum) mapped to an approved, templated message, plus an optional short admin note reviewed as policy text, never from `reports.details`. No report ids, no reporter ids, no counts ("reported 3 times"), no reporter timestamps in the payload or the push.
- Notification content for a removed photo references the photo and the policy category, not the report.
- Admin UI/API: the reporter's identity is not returned by default in the triage list (show a stable anonymous handle or "reporter #123" only when needed for abuse investigation, and log that access per Pitfall 5).
- Consider batching/delay is not a defense against correlation; the stronger defense is that **any** admin action is not stated to be caused by a report.
- Retaliation protection: if the actioned user blocked or re-reports the reporter, rate-limit and flag; at minimum make sure the actioned user cannot learn reporter identity through the blocks/matches list (a vanished match or a sudden unmatch is already a hint; accept and document the residual).
- Delivery: send via existing `AFTER_COMMIT` event (correct for notifications, unlike audit). Push/email failure must not roll back the moderation action. But because a suspended user can no longer log in (Pitfall 2), the **email** path (`EmailSender`) is the reliable channel; push alone is not enough. Store the notice in a table (`user_moderation_notices`) so it is also returned by the login `403` and a `GET /api/me/moderation-notices`.
- Test: serialize every user-facing payload for a fixture where `details` contains a unique canary string and the reporter's email; assert neither appears.

**Warning signs:**
- Notification builder takes a `Report` argument.
- Admin free-text reason is rendered unreviewed to the user with no length/pattern guard.
- Payload contains `reportId` or counts.

**Phase to address:** Admin actions + notification phase (templates and the canary test), with the reporter-identity masking decided in the Reports triage phase.

---

### Pitfall 11: Admin credential and session security treated as an afterthought

**What goes wrong:**
Admin accounts get weaker protection than app users: no lockout, no throttling distinct from the app, weak/default bootstrap password committed in a migration or `application.yml`, no MFA, shared accounts, no way to revoke a compromised admin quickly, admin login endpoints enumerating accounts, admin token in query strings or logs. An admin compromise is a full-platform compromise (can suspend anyone, see reporter identities, read evidence).

**Why it happens:**
"Internal tool" mindset. Reusing the app's bcrypt + rate limiter is fine, but the specifics (bootstrap, lockout, MFA, revocation) get skipped.

**How to avoid:**
- Bootstrap the first admin through a one-off mechanism (CLI/env-driven seed that fails startup if the password is blank/weak, or an `admin create` operator script), never a hard-coded credential in a Flyway migration. The existing `AdminTokenGuard` fail-fast on short secrets (32-char minimum) is the right model to copy.
- Reuse BCrypt but add per-account and per-IP throttling with a stricter bucket than the app's (the Phase 18 admin per-IP throttle already exists; add per-account lockout/backoff). Generic 401 for unknown admin vs wrong password; constant-time-ish via a dummy hash compare for unknown emails.
- Plan for TOTP MFA as a decision point: either implement in this milestone or document the deferral with a reason. Minimum alternative: admin API reachable only from an allow-listed network/VPN at the proxy (the production proxy shape is already an open launch item).
- Admin accounts: `active` flag, `last_login_at`, ability to deactivate and revoke all admin refresh tokens immediately; deactivated admin must fail on the very next request (status check in the admin filter, not only at login).
- Never accept the admin token via query string; strip `Authorization` and `X-Admin-Token` from request logging.
- Retire or hard-isolate the legacy `X-Admin-Token`: it identifies nobody, so any action performed with it is unattributable. Keep it only for existing invite/waitlist routes, log those calls as actor `legacy-token`, and put a removal date in the roadmap.

**Warning signs:**
- Admin password in a SQL migration or committed env example.
- No test for lockout/throttle on `/api/admin/auth/login`.
- Deactivated admin's old token still works.

**Phase to address:** Admin accounts and authentication phase.

---

### Pitfall 12: GDPR / retention: evidence, reports and logs kept forever or erased unlawfully

**What goes wrong:**
(a) `reports` has `ON DELETE CASCADE` on both user FKs, so if account deletion is added (or a ban cleanup job), the evidence and the audit trail for a banned user disappear and a banned person can erase their record by deleting the account, then re-register. (b) The opposite: quarantined photos, report details, reporter ids and audit logs are kept indefinitely with no retention period, no stated lawful basis, no way to honor access/erasure requests. (c) Moderation notes about people (a special-category risk if notes mention health, sexual orientation, etc. in a dating app) stored free-form. (d) Banned users' identifiers (email hash) retained for ban evasion without disclosure.

**Why it happens:**
Retention is a legal/product decision no one owns, and schema defaults (CASCADE) silently decide it. Note: this is engineering guidance, not legal advice; confirm the position (legitimate interest for safety/fraud, retention window, jurisdiction) with counsel. There is currently no account-deletion endpoint in the code (none found), which is itself a GDPR gap (right to erasure) that this milestone makes more consequential.

**How to avoid:**
- Decide and document a retention policy before shipping: e.g. reports and audit rows 12-24 months after resolution; quarantined photos 90 days for dismissed/restored cases, longer (legal hold flag) when escalated; ban records retained as long as needed to prevent re-registration (store a keyed hash of email, not the raw email, once the account is erased).
- Change FKs on moderation tables (V26): `reports` already cascades, so for new tables use `ON DELETE SET NULL`/no FK with denormalized ids. For `reports`, a migration to `SET NULL` (or restrict deletion of users with open/actioned reports) plus an anonymization step on erasure (strip free-text `details` and reporter linkage, keep category/outcome/audit).
- Scheduled retention job (model on `PendingPhotoCleanupJob`) that purges expired quarantine objects and anonymizes old reports; legal-hold column to exempt.
- Data minimization: admin notes limited length, structured reason codes preferred over free text; no photos in the audit table, only references.
- When an erasure request arrives for a banned user: keep the minimum needed for ban enforcement and the legal-claims exception; log the decision.
- Data subject access: the actioned user's own moderation notices (Pitfall 10) are returnable; reporter's identity and other people's report text are not.
- Add the policy to PROJECT.md decisions and the privacy policy text owner (mobile/web repo) as a cross-repo dependency.

**Warning signs:**
- New moderation tables copy the `ON DELETE CASCADE` habit from V21.
- No retention job or `legal_hold` concept; quarantine prefix has no lifecycle rule.
- Free-text `notes` column with no length cap.

**Phase to address:** Design in the first phase (schema choices in V26), implement purge/anonymization in a final hardening phase. Flag for a legal-review gate before launch.

---

## Moderate Pitfalls

### Pitfall 13: Report triage model bolted onto the existing `reports` table breaks old rows and the operator email flow

**What goes wrong:**
Adding `status`, `resolution`, `assigned_admin_id` to `reports` without defaults leaves legacy rows `NULL` and breaks `NOT NULL`; duplicate reports on the same target (no dedupe by design, D-04) flood the queue so one abusive user generates 40 queue items; the triage list is unordered and starves old items; "resolved" has no required outcome.

**Prevention:**
- V26: `ALTER TABLE reports ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'OPEN'` with a CHECK constraint, `resolution`, `resolved_at`, `resolved_by`. Backfill legacy rows as `OPEN` (or `LEGACY_EMAILED` if the operator already handled them by email; decide).
- Group by reported user in the queue (one case per target with N reports, count visible to admins only), sort by oldest-first with a severity weight on category, index `(status, created_at)`.
- Resolving a case should close all open reports on that target atomically with the action, recording the shared outcome.
- Keep the operator email as a notification only until triage is trusted; do not remove it in the same phase.

**Phase to address:** Reports triage phase.

### Pitfall 14: "Post-moderation" photo queue floods or silently never reviews

**What goes wrong:**
Every upload enqueues a review item, so volume grows linearly with users and the queue becomes unreviewable (items marked reviewed in bulk without looking). Re-uploads and photo reorders re-enqueue. Items stay forever if nobody triages, and nothing alerts. Photos in `PENDING` that never confirm get queued.

**Prevention:**
- Enqueue at the `PENDING -> ACTIVE` transition in `confirmUpload` (inside the same transaction), not at presign time; skip `PENDING`.
- Risk-prioritize: new accounts, users with prior reports, reported users, first photo first. Optional random sampling later. Expose queue depth and oldest-item age as a metric/health signal.
- Add a `photo_reviews` table (photo id, status `UNREVIEWED|APPROVED|REMOVED`, reviewed_by, reviewed_at) instead of a boolean on the photo, so approval history is kept and an approved photo that is later reported can be re-queued.
- Backfill: existing photos either start `APPROVED_LEGACY` or are queued in a throttled batch. Do not enqueue thousands at once.
- Include cat photos (see Pitfall 8).

**Phase to address:** Photo review phase.

### Pitfall 15: Suspend timing and unsuspend

**What goes wrong:**
Suspension never ends because expiry depends on a job; clocks/timezones compare incorrectly; unsuspend does not restore visibility (matches stay locked, device tokens stay deleted, the feed cache keeps the old exclusion); a suspended user's ban evasion by re-registering with a `+suffix` email (the waitlist code normalizes `+suffix`, the register path may not).

**Prevention:**
- Lazy expiry on read (`suspended_until <= now()` means active) plus the status cache TTL honoring `suspended_until`. Store `TIMESTAMPTZ`, compare in UTC in SQL.
- Define explicit unsuspend behavior (matches restored, device registration re-requested by the app on next login), covered by a round-trip test.
- Ban evasion: block register with the same normalized email as a banned account; email hash retained after erasure (Pitfall 12). Accept that device/IP-level evasion defense is out of scope for v2.3.

**Phase to address:** Enforcement phase.

### Pitfall 16: Rate limiting and CORS rules still shaped for the shared token

**What goes wrong:**
`RateLimitFilter`'s admin throttle and `AdminTokenFilterConfig` registration (`/api/admin/*`) are tied to the old filter. The new admin login route and routes under a different prefix escape the throttle; or the new admin chain inherits the app's CORS source and the admin API becomes browser-callable cross-origin. `shouldNotFilter` in the JWT filter and `RequestPaths.normalized` path logic duplicated in several places (JWT filter, rate limiter, admin filter) diverge for a new prefix.

**Prevention:**
- Keep one prefix (`/api/admin/**`) for the new admin API. If the admin UI is a separate web origin, add an explicit narrow CORS config for it only (mirror `WaitlistCorsPolicy`), never a wildcard.
- Extend the existing admin per-IP throttle to cover `/api/admin/auth/login` with a stricter login-specific bucket.
- Add tests in the style of the Phase 18 path-normalization tests (trailing slash, double slash, `/api/admin/../`).

**Phase to address:** Admin accounts phase.

### Pitfall 17: Admin writes bypass existing service invariants

**What goes wrong:**
Admin "ban" implemented as a raw repository update skips what the app flows do: refresh revocation, device token cleanup, unmatching/locking conversations, presence cleanup, event publication. Admin "remove photo" skips display-order compaction (`deletePhoto` renumbers remaining photos) so the profile has a gap or a user ends up with no primary photo with no notification.

**Prevention:**
- Admin actions call the same domain services (e.g. a `PhotoService.removeForModeration`) rather than reimplementing. Add a user-with-no-photos rule: a user whose only photo is removed is marked as needing a photo (and excluded from discovery if discovery requires one; check what discovery requires today).
- One orchestrating `ModerationActionService` composes: status change, token revocation, device cleanup, session termination, audit, notice. Test each composite.

**Phase to address:** Enforcement and photo phases.

## Minor Pitfalls

### Pitfall 18: Moderation errors leak existence/state on the admin API itself

**What goes wrong:** Distinct errors for "report not found" vs "report not yours to resolve" are fine for admins, but verbose stack traces or entity-state messages in RFC 7807 bodies reveal internals. **Prevention:** reuse the existing ProblemDetail handler; no entity dumps; generic 500s.

### Pitfall 19: OpenAPI exposes the admin surface publicly

**What goes wrong:** `/v3/api-docs/**` is `permitAll`, and the generated spec will list admin routes and DTO shapes (including reason enums) to the internet. **Prevention:** put admin endpoints in a separate OpenAPI group excluded from the public docs, or serve admin docs only behind the admin chain; update `docs/openapi.yaml` consciously.

### Pitfall 20: Test gaps specific to moderation

**What goes wrong:** Integration tests cover happy paths but not cross-token confusion, concurrent claims, ban-vs-open-websocket, S3 failure, or hidden-target matrix. 511 existing tests give a false sense of coverage. **Prevention:** each pitfall above names one test; add them to phase acceptance criteria.

### Pitfall 21: Time-boxing the legacy `X-Admin-Token`

**What goes wrong:** Both mechanisms live forever; the shared secret stays the weakest link. **Prevention:** log usage, set a removal milestone, and migrate invite/waitlist routes to admin accounts once triage ships (or explicitly record "kept" in PROJECT.md decisions).

---

## Technical Debt Patterns

| Shortcut | Immediate Benefit | Long-term Cost | When Acceptable |
|----------|-------------------|----------------|-----------------|
| Add `role` column to `users` instead of separate admin accounts | No new table/auth | Privilege escalation surface, contradicts the stated decision, mixes admin data into app queries | Never |
| Reuse app `JwtService`/secret for admin tokens | Little code | Token confusion (Pitfall 1) | Never |
| Status check only at login | One-line change | Banned users active for up to 1 h (access) or 30 days (refresh/WS) | Never |
| Hard-delete photo on admin removal | Reuse `deletePhoto` | Evidence destroyed, no appeal, broken audit | Never for reported/policy removals |
| Audit via `AFTER_COMMIT` listener | Matches existing pattern | Gaps in the log | Never (notifications yes, audit no) |
| Free-text reason sent to user as-is | No template work | Reporter identity / policy leaks | Only behind reviewed templates + length cap |
| Single `status` boolean `is_banned` | Simple | Cannot express suspend duration, reason, history | Only if suspend is cut from scope |
| Skip claim leases (permanent assignment) | Simple queue | Items stuck behind absent moderators | MVP with one admin only |
| No retention job at launch | Faster ship | Unbounded sensitive data, GDPR exposure | Only with a dated follow-up and legal sign-off |
| In-memory status cache | Cheap | Stale on multi-instance (consistent with existing in-memory presence limitation) | Acceptable single-instance; record in PROJECT.md |

## Integration Gotchas

| Integration | Common Mistake | Correct Approach |
|-------------|----------------|------------------|
| S3 / MinIO | Delete original only, forget thumbnail and medium rendition (3 keys per user photo, same for cat photos) | Operate on all keys in one removal service; verify with unauthenticated GET per key |
| S3 bucket policy | Public-read on `bucket/*` also exposes a quarantine prefix | Separate private bucket, or prefix-scoped policy; test anonymous access |
| S3 delete | Swallow failure with `runCatching` | Outbox/retry job, health signal on pending cleanups |
| Spring Security | Add admin JWT filter into the same chain and rely on `permitAll` + handler checks | Dedicated `SecurityFilterChain` with `securityMatcher`, `anyRequest().hasAuthority` |
| STOMP | Auth only on CONNECT | Re-check status on SEND/SUBSCRIBE, terminate sessions on ban via `SimpUserRegistry` |
| FCM push | Push still delivered to suspended user's device tokens | Delete tokens on suspend/ban; recipient status guard in `PushNotificationService` |
| `EmailSender` | Assume push reaches a suspended user | Email is the guaranteed channel; persist notices so login 403 can show them |
| Flyway | Backfill and NOT NULL in one step on populated tables | Add column with DEFAULT, backfill, then constrain; next migration is V26 |
| Existing `reports` | Reuse FK CASCADE | Change to SET NULL/anonymize before any deletion path exists |
| Bucket4j rate limiting | New admin routes outside throttle | Extend existing per-IP admin bucket, add per-account lockout |

## Performance Traps

| Trap | Symptoms | Prevention | When It Breaks |
|------|----------|------------|----------------|
| Per-request DB hit for user status | Added query latency on every API call and STOMP frame | Caffeine cache with short TTL, evict on status change | ~hundreds of rps on one DB instance; cache anyway |
| Hidden-target predicate without an index | Discovery slows (it already joins blocks) | Index `users(status)`/partial index on non-active; keep predicate sargable | Tens of thousands of users |
| Report queue grouped on the fly | Slow admin list | Index `(status, created_at)`, `(reported_id, status)`; maintain a per-target open count | ~100k reports |
| Photo review enqueue storm on backfill | Queue and DB spike | Throttled batch, `LEGACY` default | Day of migration |
| Audit table unbounded | Slow admin audit search | Index `(target_user_id, created_at)`, `(admin_id, created_at)`, partition/retention later | Millions of rows (far off) |
| Loading photos into memory for quarantine copy | Heap spikes (`getObject` returns `ByteArray`, used for renditions) | Use S3 server-side `copyObject`, not get-then-put | Many/large concurrent removals |
| `SKIP LOCKED` queue without ordering | Starvation of old items | Order by `created_at` inside the claim query | Any backlog |

## Security Mistakes

| Mistake | Risk | Prevention |
|---------|------|------------|
| Admin token accepted on app routes and vice versa | Full privilege escalation | Separate keys, `aud`, separate chains (Pitfall 1) |
| Admin list returns entities | PII/password hash/token leakage | Explicit admin DTOs, test serialization |
| Reporter identity visible to all admins by default | Retaliation, insider abuse | Mask by default, log access (Pitfall 10, 5) |
| Bootstrap admin password in repo | Instant takeover | Env-seeded, fail-fast on weak value |
| No admin lockout / MFA | Credential stuffing of the highest-value accounts | Per-account lockout, stricter throttle, MFA or network allow-list |
| Bearer/admin tokens in logs | Credential exposure | Scrub headers in request logging |
| Admin action without reason | Unaccountable insider action | Required `reason_code`, audited |
| Public bucket serving quarantined content | Removed content stays reachable | Private quarantine, prefix-scoped policy |
| Swagger exposes admin API | Recon | Exclude admin group from public docs |
| Mass-assignment on admin DTOs binding `status`, `role` | Self-promotion | Explicit command DTOs, no entity binding |

## UX Pitfalls

| Pitfall | User Impact | Better Approach |
|---------|-------------|-----------------|
| Suspended user sees generic 401/"invalid credentials" | Confusion, support load, repeated logins | Distinct `403 ACCOUNT_SUSPENDED` with reason code, `until`, appeal contact |
| No appeal path | Wrongful action is final; reputational and legal risk | At minimum an appeal email/contact in the notice and a `restore` capability in the data model; full appeal flow can be deferred explicitly |
| Banned user shadow-hidden with no notice | Loss of trust, GDPR transparency issue | Always notify with a reason category |
| Photo removed with no replacement guidance | User with zero photos, app breaks or profile invisible | Notice says which photo and why, app can prompt re-upload; define the zero-photo behavior |
| Notification includes harsh free-text | Escalation, retaliation | Templated policy language |
| Moderator sees stale queue | Duplicate work, 409s with no explanation | Show claimed-by, auto-refresh hints, clear 409 message |
| Matches vanish silently on suspension | Other users confused | Reuse existing "ended match" semantics; no explanation that reveals the cause |

## "Looks Done But Isn't" Checklist

- [ ] **Admin auth:** Often missing token-type separation. Verify admin JWT rejected on `/api/**` app routes and app JWT rejected on `/api/admin/**`, both by tests.
- [ ] **Admin routes:** Often missing a default-deny. Verify a new unmapped `/api/admin/xyz` returns 401 without a valid admin token, and a route-sweep test fails if any admin route lacks a security rule.
- [ ] **Suspend:** Often missing enforcement at refresh and login. Verify old access token, refresh token and fresh login are all rejected, and an open STOMP `SEND` fails.
- [ ] **Suspend expiry:** Often missing restore. Verify after `suspended_until` passes: login works, matches reappear, no job needed.
- [ ] **Ban:** Often missing re-registration block. Verify same and `+suffix` email cannot register.
- [ ] **Hidden target:** Often missing one read path. Verify discovery (cat and human branches), profile detail, swipe, chat send/open, match list all 404/hide a suspended user.
- [ ] **Remove photo:** Often missing renditions and cat photos. Verify all three keys gone from public URL, quarantine copy exists and is not anonymously readable.
- [ ] **Remove photo:** Often missing display-order compaction and zero-photo handling. Verify remaining photos renumbered and discovery behavior defined.
- [ ] **S3 failure:** Verify a failed delete leaves a retryable job and the API already hides the photo.
- [ ] **Audit:** Verify every admin mutation (and denial) writes a row in the same transaction; verify rollback removes both; verify no UPDATE/DELETE path.
- [ ] **Notice:** Verify a canary string in report details and the reporter's email never appear in any user-facing payload, push, or email.
- [ ] **Claim race:** Verify two concurrent claims yield exactly one 200 and one 409, and one notification.
- [ ] **Triage migration:** Verify legacy reports got a valid status and the operator email still fires.
- [ ] **Retention:** Verify FKs on new tables do not cascade-delete audit/evidence and a retention job exists or is a dated follow-up.
- [ ] **Docs:** Verify admin endpoints are excluded from the public OpenAPI.

## Recovery Strategies

| Pitfall | Recovery Cost | Recovery Steps |
|---------|---------------|----------------|
| Token confusion shipped | HIGH | Rotate both signing keys (invalidates all sessions), add `aud` check, force re-login, review audit/access logs for admin routes hit with app tokens |
| Suspended users active | MEDIUM | Ship status check in filter + refresh; run a one-off script revoking all refresh tokens of non-active users; evict cache |
| Evidence destroyed by hard delete | HIGH (unrecoverable unless S3 versioning) | Enable bucket versioning now; restore from version history if within retention; add quarantine going forward |
| Removed content still public | MEDIUM | Run cleanup job sweep over `REMOVED` rows; fix bucket policy; CDN invalidation if added |
| Audit gap discovered | MEDIUM | Reconstruct from application logs and DB `status_changed_at`; mark reconstructed rows `source=backfill`; move audit into the transaction |
| Reporter identity leaked | HIGH | Disclose per policy, rotate the template, purge copies from push/email logs, review similar payloads, consider legal notification obligations |
| Double action from race | LOW | Idempotent corrective action, correction notice to the user, add conditional UPDATE claim |
| Over-retention found | MEDIUM | Run anonymization/purge job, document the decision, update the privacy policy |
| Wrong ban/suspension | LOW-MEDIUM | `restore` operation (status reset, copy photos back), apologetic notice, audit the correction |

## Pitfall-to-Phase Mapping

Assuming a roadmap of roughly: (A) Admin accounts + auth + audit foundation, (B) Reports triage queue, (C) Enforcement (suspend/ban + visibility + sessions), (D) Photo review queue + remove photo (+ quarantine), (E) User notifications + hardening/retention.

| Pitfall | Prevention Phase | Verification |
|---------|------------------|--------------|
| 1. Admin/app JWT confusion | A | Cross-token tests both directions; route-sweep test |
| 2. Suspended access via JWT/refresh/login | C | Old access token, refresh and login rejected after suspend |
| 3. WebSocket and push survive suspension | C | STOMP SEND fails post-suspend; no push to banned device |
| 4. Hidden-target leaks | C | Hidden-target matrix across all read/send paths; unsuspend round trip |
| 5. Audit gaps | A (infrastructure), verified in B, C, D | Row-per-mutation in same tx; rollback test; no update/delete path |
| 6. IDOR / entity exposure | A (route sweep), B and D (DTOs, state machine) | Admin DTO tests, state-guard tests, page-size cap |
| 7. Claim race conditions | B, D | Concurrent claim test, single notification |
| 8. Evidence destroyed / content still public | D | Quarantine copy exists, anonymous GET fails on all keys |
| 9. S3 not transactional | D | Fail-delete test, retry job, API hides photo immediately |
| 10. Reporter identity leak | E (templates), B (masking) | Canary-string payload test |
| 11. Admin credential security | A | Bootstrap fail-fast, lockout test, deactivated admin rejected next request |
| 12. GDPR / retention | A (schema/FKs), E (jobs) | No cascade on audit/evidence; retention job; legal review gate |
| 13. Triage migration | B | Legacy rows valid, operator email intact |
| 14. Photo queue flood | D | Enqueue at ACTIVE transition only; backfill throttled |
| 15. Suspend expiry/evasion | C | Time-travel test; `+suffix` registration blocked |
| 16. Rate limit/CORS for admin | A | Throttle test on admin login; no wildcard CORS |
| 17. Admin bypassing invariants | C, D | Composite action tests (tokens, devices, sessions, ordering) |
| 19. OpenAPI exposure | A | Public docs exclude admin group |

**Research flags for roadmap:**
- Phase D (quarantine bucket/policy, copy semantics, cat-photo scope): needs deeper research and a MinIO-vs-AWS policy check.
- Phase C (WebSocket session termination on a single instance, status cache design): needs a short spike.
- Phase E (retention/GDPR, legal hold, ban-evasion identifiers): needs a legal/product decision before implementation, not just engineering research.
- Phase A and B: standard patterns, unlikely to need further research.

## Sources

- Codebase inspection (2026-12-10): `JwtAuthenticationFilter.kt`, `JwtService.kt`, `WebSocketAuthInterceptor.kt`, `SecurityConfig.kt`, `AdminTokenFilter.kt`, `AuthService.kt` (login/refresh), `PhotoService.kt`, `StorageService.kt` (public-read policy), `ReportService.kt`, `V21__create_reports_table.sql`, `application.yml` (token TTLs). Confidence HIGH.
- `.planning/PROJECT.md` and `.planning/notes/admin-moderation-design.md` (scope, decisions, open questions).
- Established practice (not fetched this session, from general knowledge): OWASP ASVS/Cheat Sheets on authorization, session management and logging; Spring Security multiple-`SecurityFilterChain` guidance; PostgreSQL `FOR UPDATE SKIP LOCKED` queue pattern; S3 `DeleteObject` idempotency and versioning; GDPR Arts. 5(1)(c)(e), 6(1)(f), 17(3)(e) (data minimization, storage limitation, legitimate interest, erasure exceptions for legal claims). Confidence MEDIUM; legal points require counsel confirmation.

---
*Pitfalls research for: admin moderation added to the Cat Spell dating-app backend (v2.3)*
*Researched: 2026-12-10*
