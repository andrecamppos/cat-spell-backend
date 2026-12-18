# Phase 20: Sanction Enforcement - Research

**Researched:** 2026-12-11
**Domain:** Account-level enforcement (suspend/ban) across JWT filter, auth services, STOMP, native SQL, push, in a Kotlin 2.4 / Spring Boot 4.0.6 (Spring Framework 7.0.7) monolith
**Confidence:** HIGH for codebase findings and the three research flags; MEDIUM for the end-to-end forced WebSocket close (source-verified, not yet run end to end; first plan task must prove it)

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

### Sanctioned user's own access
- **D-01:** With a still-valid access token, every user route returns `403 ACCOUNT_SUSPENDED` / `ACCOUNT_BANNED` (end date + reason code in body) except logout, which stays open. No read-only `/me`, no account deletion while sanctioned.

### Promptness
- **D-02:** Gate cache entry is explicitly evicted after commit when a sanction is applied, so the next request fails; a short TTL (~60s) is the backstop for other instances.
- **D-03:** STOMP: SEND/SUBSCRIBE gating is the guaranteed floor; additionally attempt a best-effort forced session close after commit. Researcher confirms feasibility (spring-framework#23039).

### Matches
- **D-04:** Ban marks the user's active matches ENDED permanently; lifting a ban restores access only, never matches. — **Reversibility:** costly — ended matches are not tracked for restore.
- **D-05:** Suspension keeps matches dormant: they vanish from the other party's match list and chat returns pretend-not-exist 404 (same as blocks), no hint of suspension; they reappear intact when the suspension ends.

### Banned email
- **D-06:** Register of a banned email returns `403 ACCOUNT_BANNED`. Emails are normalized (lowercase, trim, strip plus-tags) before matching; the denylist persists after account deletion.

### Carried from v2.3 research (locked)
- **D-07:** Sanctions live only in `user_sanctions` (append-only, lazy expiry; suspension `ends_at` NOT NULL, indefinite = ban); migrations start at V27 (V26 used by Phase 19).
- **D-08:** Caffeine-cached `AccountAccessGate` plus a single `InteractionPolicy` extending the v2.2 block predicate across the Kotlin call sites and both native feed SQL branches.
- **D-09:** Refresh checks the sanction before the revoked-token branch; refresh tokens are revoked when a sanction is applied, so a sanctioned refresh never looks like token theft.
- **D-10:** Device tokens are kept on sanction; match/message pushes to the sanctioned user are skipped instead.

### Claude's Discretion
Reason-code vocabulary, 403 body field names, cache sizing, denylist table design, and the matrix-test layout.

### Deferred Ideas (OUT OF SCOPE)
None — discussion stayed within phase scope
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| SANC-02 | Sanctioned user cannot log in or refresh; `403 ACCOUNT_SUSPENDED`/`ACCOUNT_BANNED` with end date and reason code; refresh tokens revoked at sanction time | Surfaces 1-4 below: login order, refresh order (D-09), bulk revoke repo method, shared 403 body builder used by handler and JWT filter |
| SANC-03 | Existing access token and live STOMP session stop working promptly via cached gate + SEND/SUBSCRIBE gating | Gate cache + AFTER_COMMIT eviction (flag 2 resolved), STOMP interceptor gating + decorator-based forced close (flag 1 resolved) |
| SANC-04 | Sanctioned user disappears from discovery, profile detail, swipes, chat, match lists, redelivery; pretend-not-exist 404; no match/message push | `InteractionPolicy` + SQL twin in both feed branches (flag 3 resolved), list filters, redelivery hidden set, push skip, unmatch guard (surface not in the v2.3 list) |
| SANC-05 | Ban ends active matches; suspension keeps them dormant and restores them | `SanctionService.ban` calls `MatchService.endMatch(..., "BAN")` per active match; suspension touches no match row, visibility is predicate-driven (lazy expiry) |
| SANC-06 | A banned email cannot re-register | `banned_emails` denylist (normalized, no FK to users), checked in `AuthService.register` after invite validation and before the duplicate check |
</phase_requirements>

## Summary

The v2.3 design (append-only `user_sanctions`, Caffeine gate, one `InteractionPolicy`, SQL twin in the feed) is sound and every locked decision is implementable on the current code. The three research flags resolve as follows, each with evidence gathered this session:

1. **Forced STOMP close is feasible, but the design assumption behind the "guaranteed floor" is wrong in this codebase.** `WebSocketConfig` sets `registry.setPreserveReceiveOrder(true)`. With that flag Spring wraps every session's inbound channel in `OrderedMessageChannelDecorator`, which catches and logs any exception thrown by a `ChannelInterceptor.preSend` and returns `true` to the caller. I ran a probe against spring-messaging 7.0.7: a throwing interceptor behind the decorator produced "ORDERED: returned true, no exception", while the same interceptor on the bare channel threw `MessagingException`. So `throw MessagingException(...)` from `preSend` silently drops the frame: **no STOMP ERROR frame, no socket close** (ARCHITECTURE.md row 6 and the existing CONNECT rejection both assume otherwise). spring-framework#23039 itself is closed (fixed in 5.1.8; `StompSubProtocolHandler.sendErrorMessage` does `session.close(CloseStatus.PROTOCOL_ERROR)`), but that code path is unreachable here because the exception never reaches the handler. The floor is therefore "drop the frame" (still a real enforcement: nothing is persisted or subscribed). The forced close needs its own mechanism: a `WebSocketHandlerDecoratorFactory` (documented in `WebSocketTransportRegistration` javadoc as the way "to forcibly close the WebSocket session") that records `sessionId -> WebSocketSession`, closed AFTER_COMMIT and also from the interceptor on the first rejected frame.
2. **Gate invalidation is safe with synchronous Caffeine 3.2.3.** I probed the exact race (reader loads pre-commit state, `invalidate` is called after commit while the load is in flight): `invalidate` blocks until the in-flight load finishes, then removes it, and the next `get` reloads the new state. Eviction must run AFTER_COMMIT, synchronously (no `@Async`), with `fallbackExecution = true`.
3. **The native feed query is not hurt by the sanction predicate.** Measured on a 40,000-user, 13,333-cat synthetic PostGIS dataset (200 active sanctions): the predicate plans as a `Nested Loop Anti Join` with an `Index Scan using idx_user_sanctions_active` (the partial index) in each branch, costing about 2 buffer hits per candidate row (about 24k of 7.6M total). Execution time baseline 24.4 to 27.1 s vs 23.5 to 26.3 s with the predicate: noise. The baseline itself is slow (all candidates evaluated and per-row SubPlans before `ORDER BY random()`), which is pre-existing, out of scope, and independent of this phase.

Two further facts shape the plan: the test profile builds its schema with Hibernate `create-drop` and `flyway.enabled: false`, so `UserSanction` and the denylist entity must be authoritative for the default suite and a separate Flyway migration test (private database, pattern of `AdminAuditMigrationTest`) must prove V27; and there is **no user-side logout endpoint** today, so the D-01 "logout stays open" exemption has nothing to exempt (see Open Questions).

**Primary recommendation:** Build in this order: V27 + entities + `AccountAccessGate` + `SanctionService`; then the auth surfaces (login, refresh, JWT filter, register denylist); then STOMP (interceptor drop-and-close + decorator registry + AFTER_COMMIT terminator, proven by a failing-first integration test); then the visibility surfaces (`InteractionPolicy`, feed SQL twin, list filters, redelivery, push, unmatch); finish with the matrix and route-sweep tests.

## Project Constraints (from CLAUDE.md / AGENTS.md)

No `CLAUDE.md` exists; project directives come from `AGENTS.md` and the user's global `CLAUDE.md`:

- Containers are **Podman**, not Docker (`podman compose ...`); local Postgres 16 + PostGIS 3.4 and MinIO are defined in `docker-compose.yml`. Integration tests start their own containers through Testcontainers (`./gradlew test`).
- Stack: Kotlin 2.4 / JVM 17, Spring Boot 4.0.6, PostgreSQL 16 + PostGIS 3.4, Flyway migrations.
- Custom config keys are bound with `@Value` / `@ConditionalOnProperty` only (no `@ConfigurationProperties`, no config-processor). IDE "Unknown property" warnings are cosmetic.
- Global: concise answers, targeted checks before full suites, no repeated scans.
- Treat these with the authority of locked decisions: new config keys (cache TTL, size) use `@Value("\${...:default}")`.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Sanction source of truth (`user_sanctions`, `banned_emails`) | Database / Storage | API / Backend | D-07: single table, lazy expiry via predicate; no status column on `users` |
| Per-request "is restricted" decision | API / Backend (in-process Caffeine) | Database (loader query) | D-02/D-08: cached gate, DB only on miss |
| Login / refresh / register rejection | API / Backend (`AuthService`, `GlobalExceptionHandler`) | — | 403 body is a ProblemDetail like `EMAIL_NOT_VERIFIED` |
| Existing access token rejection | API / Backend (servlet filter `JwtAuthenticationFilter`) | — | Filter is outside MVC, so it writes the 403 body itself |
| STOMP SEND/SUBSCRIBE gating and forced close | Real-time transport (channel interceptor + handler decorator) | API / Backend (`SanctionService` AFTER_COMMIT event) | Close needs the raw `WebSocketSession`, only reachable via a decorator |
| Hide sanctioned user from feed | Database (native SQL twin) | API / Backend (`InteractionPolicy` mirror) | Feed is native SQL and cannot call Kotlin |
| Hide from profile/swipe/chat/match lists/redelivery | API / Backend (`InteractionPolicy`, list filters) | — | Same layer that owns the existing block predicate |
| Ban ends matches | API / Backend (`SanctionService` -> `MatchService.endMatch`) | Database | Reuses the soft-state teardown (`ended_at`/`ended_reason`) |
| Push suppression | API / Backend (`PushNotificationService`) | — | Async AFTER_COMMIT listener already exists; check recipient at send time |

## Standard Stack

### Core

No new dependencies. Everything needed is already on the classpath.

| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| Caffeine | 3.2.3 (BOM-managed, `build.gradle.kts` `implementation("com.github.ben-manes.caffeine:caffeine")`) | `AccountAccessGate` LoadingCache | Already used by `RateLimitBuckets`; probed for invalidate-vs-load semantics this session |
| Spring Framework (messaging/websocket) | 7.0.7 | STOMP interceptor, `WebSocketHandlerDecoratorFactory` | Version resolved in the Gradle cache (`spring-messaging-7.0.7.jar`, `spring-websocket-7.0.7.jar`) |
| Spring Data JPA / Hibernate | Boot 4.0.6 managed | `UserSanction`, `BannedEmail` entities, bulk `@Modifying` revoke | Existing persistence stack |
| Flyway | Boot managed | V27 migration | Existing; V26 is last |
| Spring `@TransactionalEventListener` | 7.0.7 | AFTER_COMMIT eviction + session close | Same pattern as `PushNotificationListener` |

### Supporting

| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| Awaitility | via `spring-boot-starter-test` (jar present in Gradle cache; already used by 3 test classes) | Poll for "session closed" / "gate evicted" | Forced-close assertions instead of `Thread.sleep` |
| MockK 1.13.11 | `testImplementation` | Unit tests for gate, push service | Pattern of `PushNotificationServiceTest` |
| Testcontainers 1.20.6 (Postgres `imresamu/postgis:16-3.4-alpine`, MinIO) | existing | Integration + Flyway migration tests | `BaseIntegrationTest` |

### Alternatives Considered

| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| Caffeine gate | Uncached DB read per request | Correct but a connection checkout on every request with `open-in-view: false` (ARCHITECTURE.md); D-08 locks the cache |
| Kotlin filter for lists via the gate | JPQL `NOT EXISTS` on `UserSanction` in `findByUser1IdOrUser2Id` etc. | JPQL is exact across instances but duplicates the predicate in 3 more queries; the gate keeps one Kotlin truth plus one SQL twin (feed only) |
| `WebSocketHandlerDecoratorFactory` registry | `SimpUserRegistry` | `SimpUserRegistry` lists sessions but has no close API; the decorator is the only way to reach the `WebSocketSession` |

**Installation:** none (no new packages).

**Version verification:** Caffeine 3.2.3 and Spring 7.0.7 confirmed from the Gradle module cache paths on this machine (`caffeine-3.2.3.jar`, `spring-messaging-7.0.7.jar`). [VERIFIED: local Gradle cache]

## Package Legitimacy Audit

No external packages are installed by this phase. Caffeine is an existing `implementation` dependency (BOM-managed) and was not added or changed. Audit table omitted: nothing to gate.

**Packages removed due to [SLOP] verdict:** none
**Packages flagged as suspicious [SUS]:** none

## Architecture Patterns

### System Architecture Diagram

```
                       SANCTION WRITE PATH (Phase 20: service only; Phase 21 adds admin endpoint + audit)
 SanctionService.suspend/ban/lift  --(one @Transactional)-->  user_sanctions INSERT/UPDATE
        |                                                       banned_emails INSERT (ban only)
        |                                                       refresh_tokens bulk UPDATE revoked=true
        |                                                       MatchService.endMatch(..,"BAN") per active match (ban only)
        |                                                       publishEvent(SanctionChangedEvent(userId))
        v  COMMIT
   @TransactionalEventListener(AFTER_COMMIT, fallbackExecution=true, NOT @Async)
        |--> AccountAccessGate.invalidate(userId)           (next request sees new state)
        '--> StompSessionTerminator.closeSessionsOf(userId) (best effort; PresenceRegistry ids -> raw WebSocketSession.close)

                       READ / ENFORCEMENT PATH
 REST request --> RateLimitFilter --> JwtAuthenticationFilter --validate JWT--> gate.restrictionOf(sub)
                                                                    |  restricted -> 403 problem JSON (code, reasonCode, suspendedUntil), STOP
                                                                    '  active     -> SecurityContext -> controller -> service
 POST /api/auth/login   : email+password ok -> gate -> 403 ACCOUNT_*   (before EMAIL_NOT_VERIFIED)
 POST /api/auth/refresh : find token -> gate(token.user) -> [revoked branch] -> [expiry] -> rotate
 POST /api/auth/register: age gate -> invite validate -> banned_emails(normalized)? 403 ACCOUNT_BANNED -> duplicate check -> insert
 STOMP frame   --> WebSocketAuthInterceptor.preSend
                       CONNECT   : JWT ok -> gate -> restricted? close session + drop ; else set user
                       SEND/SUBSCRIBE: user restricted? close session + drop (return null) ; else existing checks
                       (throwing is SWALLOWED by OrderedMessageChannelDecorator: do not rely on exceptions)
 Other-user visibility: DiscoveryService / ChatService / MatchService --> InteractionPolicy.isHidden(viewer,target)
                                                   = gate(viewer) || gate(target) || blockService.isBlockedEitherWay
                        feed native SQL (both UNION branches) --> NOT EXISTS (user_sanctions active)   (SQL twin)
                        lists (matches, conversations, redelivery hidden set) --> gate.restrictedAmong(otherIds)
 Push: PushNotificationListener (async, after commit) --> PushNotificationService skips restricted recipient/sender/participants
```

### Recommended Project Structure

```
src/main/kotlin/com/catspell/api/
├── moderation/
│   ├── model/UserSanction.kt, SanctionType.kt, SanctionReasonCode.kt, UserSanctionRepository.kt,
│   │         BannedEmail.kt, BannedEmailRepository.kt
│   ├── service/AccountAccessGate.kt, ActiveRestriction.kt, InteractionPolicy.kt, SanctionService.kt,
│   │           BannedEmailService.kt
│   └── event/SanctionEvents.kt, SanctionEnforcementListener.kt
├── common/exception/Exceptions.kt            # + AccountRestrictedException (one class carrying ActiveRestriction)
├── common/exception/GlobalExceptionHandler.kt# + handler -> ProblemDetail
├── common/security/AccountRestrictionProblem.kt  # one body builder used by handler AND filter
├── common/security/JwtAuthenticationFilter.kt    # + gate check
├── common/security/WebSocketAuthInterceptor.kt   # + gate check, drop + close
├── chat/config/WebSocketConfig.kt            # + configureWebSocketTransport(decorator factory)
├── chat/session/StompSessionRegistry.kt, StompSessionTerminator.kt   # sessionId -> WebSocketSession
└── push/presence/PresenceRegistry.kt         # + sessionIdsOf(userId)
src/main/resources/db/migration/V27__create_user_sanctions.sql
```

### Pattern 1: AccountAccessGate (Caffeine, lazy expiry at read time)

**What:** `LoadingCache<UUID, Optional<ActiveRestriction>>`, `expireAfterWrite` 60 s (D-02), bounded size, bulk `loadAll`. The cache stores the restriction including `endsAt`; `restrictionOf` compares `endsAt` to `Clock` at read time, so an expiring suspension never depends on the TTL.
**When to use:** every surface that asks "is this user restricted?".
**Example:**
```kotlin
// Source: Caffeine 3.2.3 LoadingCache API; invalidate-vs-in-flight-load behavior verified by probe this session.
@Component
class AccountAccessGate(
    private val repository: UserSanctionRepository,
    private val clock: Clock,                                    // existing bean: AdminClockConfig.clock()
    @Value("\${app.sanction.gate-ttl-seconds:60}") ttlSeconds: Long,
    @Value("\${app.sanction.gate-max-size:100000}") maxSize: Long
) {
    private val cache: LoadingCache<UUID, Optional<ActiveRestriction>> = Caffeine.newBuilder()
        .maximumSize(maxSize)
        .expireAfterWrite(Duration.ofSeconds(ttlSeconds))
        .build(object : CacheLoader<UUID, Optional<ActiveRestriction>> {
            override fun load(key: UUID) = Optional.ofNullable(repository.findStrongestOpenRestriction(key, clock.instant()))
            override fun loadAll(keys: Set<UUID>): Map<UUID, Optional<ActiveRestriction>> {
                val found = repository.findStrongestOpenRestrictions(keys, clock.instant()).associateBy { it.userId }
                return keys.associateWith { Optional.ofNullable(found[it]) }
            }
        })

    fun restrictionOf(userId: UUID): ActiveRestriction? =
        cache.get(userId).orElse(null)?.takeIf { it.endsAt == null || it.endsAt.isAfter(clock.instant()) }

    fun isRestricted(userId: UUID) = restrictionOf(userId) != null
    fun restrictedAmong(ids: Collection<UUID>): Set<UUID> =
        cache.getAll(ids).filterValues { r -> r.map { it.endsAt == null || it.endsAt.isAfter(clock.instant()) }.orElse(false) }.keys
    fun invalidate(userId: UUID) = cache.invalidate(userId)
}
```
Loader query returns the strongest open row: BAN first, else the suspension with the latest `ends_at`, filtered `lifted_at IS NULL AND (ends_at IS NULL OR ends_at > :now)`. Pass `:now` from the `Clock` (see Pitfall 9) rather than SQL `now()`.

### Pattern 2: Eviction and close AFTER_COMMIT, synchronous

**What:** `SanctionService` publishes `SanctionChangedEvent(userId)` inside its transaction; one listener evicts the gate and then closes sessions.
**Example:**
```kotlin
// Same listener style as push/event/PushNotificationListener.kt, minus @Async (tests need determinism).
@Component
class SanctionEnforcementListener(private val gate: AccountAccessGate, private val terminator: StompSessionTerminator) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onChanged(event: SanctionChangedEvent) {
        gate.invalidate(event.userId)                       // first: next request must see the new state
        if (event.closeSessions) terminator.closeSessionsOf(event.userId)   // best effort, never throws
    }
}
```

### Pattern 3: STOMP drop-and-close (not throw)

**What:** the interceptor checks the restriction for CONNECT, SEND and SUBSCRIBE (not DISCONNECT/UNSUBSCRIBE/heartbeat), closes the session through the registry, and returns `null` (message dropped silently, `AbstractMessageChannel.send` returns false). Throwing would only produce an ERROR-level stack trace from `OrderedMessageChannelDecorator` and still no close.
**Example:**
```kotlin
// Source: Spring Framework 7.0.7 OrderedMessageChannelDecorator.sendNextMessage (catch Throwable -> log, removeMessage)
override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {   // nullable return: drop
    val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java) ?: return message
    when (accessor.command) {
        StompCommand.CONNECT -> handleConnect(accessor)?.let { return it }  // see below
        StompCommand.SEND, StompCommand.SUBSCRIBE -> {
            val userId = (accessor.user as? UsernamePasswordAuthenticationToken)?.name?.let(UUID::fromString)
            if (userId != null && gate.isRestricted(userId)) {
                sessions.close(accessor.sessionId)          // CloseStatus.POLICY_VIOLATION.withReason("ACCOUNT_RESTRICTED")
                return null
            }
            if (accessor.command == StompCommand.SUBSCRIBE) handleSubscribe(accessor)
        }
        else -> {}
    }
    return message
}
```
For CONNECT, after the JWT is validated, `gate.isRestricted(userId)` -> `sessions.close(accessor.sessionId)` and return null, so the client's connect fails fast instead of waiting for a CONNECTED frame that never comes.

### Pattern 4: Decorator registry for forced close

```kotlin
// Source: WebSocketTransportRegistration.addDecoratorFactory javadoc (7.0.7): "...to allow Spring Security to forcibly close
// the WebSocket session when the corresponding HTTP session expires."
@Component
class StompSessionRegistry : WebSocketHandlerDecoratorFactory {
    private val sessions = ConcurrentHashMap<String, WebSocketSession>()
    override fun decorate(handler: WebSocketHandler) = object : WebSocketHandlerDecorator(handler) {
        override fun afterConnectionEstablished(session: WebSocketSession) { sessions[session.id] = session; super.afterConnectionEstablished(session) }
        override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) { sessions.remove(session.id); super.afterConnectionClosed(session, status) }
    }
    fun close(sessionId: String?) { sessionId?.let { sessions[it] }?.runCatching { close(CloseStatus.POLICY_VIOLATION.withReason("ACCOUNT_RESTRICTED")) } }
}
// WebSocketConfig:
override fun configureWebSocketTransport(registration: WebSocketTransportRegistration) { registration.addDecoratorFactory(sessionRegistry) }
```
`WebSocketSession.getId()` equals the STOMP `simpSessionId` (`StompSubProtocolHandler` uses `session.getId()`; `SubProtocolWebSocketHandler` keys sessions by `session.getId()`), so `PresenceRegistry`'s session ids (set from `SessionConnectedEvent`) map straight onto this registry. Closing triggers `afterConnectionClosed` -> `SubProtocolWebSocketHandler.clearSession` -> `SessionDisconnectEvent`, so `PresenceRegistry`/`StompPresenceListener` cleanup runs unchanged.

### Pattern 5: InteractionPolicy + SQL twin

`InteractionPolicy.isHidden(viewer, target) = gate.isRestricted(target) || gate.isRestricted(viewer) || blockService.isBlockedEitherWay(viewer, target)` (cheap cache checks first, then the existing block query). Replace the 4 `DiscoveryService` call sites and 2 `ChatService` call sites; add `MatchService.unmatch` (see Pitfall 7). The feed gets the SQL twin in BOTH branches, with `:now` passed in:
```sql
AND NOT EXISTS (SELECT 1 FROM user_sanctions sx
                WHERE sx.user_id = rc.user_id          -- human branch: up.user_id
                  AND sx.lifted_at IS NULL AND (sx.ends_at IS NULL OR sx.ends_at > :now))
```
(Measured plan: Nested Loop Anti Join + Index Scan on `idx_user_sanctions_active`; see Flag 3 evidence.)

### Anti-Patterns to Avoid

- **Throwing from `preSend` to reject STOMP frames:** swallowed under `setPreserveReceiveOrder(true)`; use drop-and-close.
- **Evicting the gate inside the transaction:** a concurrent reader can reload pre-commit state and cache it. Evict AFTER_COMMIT only.
- **`@Async` on the eviction listener:** makes "next request fails" non-deterministic and tests flaky.
- **Mixing DB `now()` and JVM clock:** lazy expiry must use one time source (pass `:now`).
- **A `TRUNCATE`-blocking trigger on `user_sanctions` or `banned_emails`:** `BaseIntegrationTest.cleanDatabase` truncates every public table (the admin tests avoid the base class for this reason).
- **Deleting device tokens on sanction:** D-10 keeps them for the Phase 21 notice push.
- **Testing a sanction inside a `@Transactional` test:** AFTER_COMMIT never fires.

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| TTL/size-bounded cache with safe invalidation | `ConcurrentHashMap` + timestamps | Caffeine `LoadingCache` (already a dependency) | Verified: `invalidate` waits for an in-flight load and removes it; handles bulk load, size bound, expiry |
| Post-commit hooks | Manual `TransactionSynchronizationManager` plumbing everywhere | `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)` | Existing pattern in `PushNotificationListener` |
| Closing a STOMP session | Reflection into `SubProtocolWebSocketHandler.sessions` | `WebSocketHandlerDecoratorFactory` | Documented extension point |
| Email normalization | A second normalizer | `WaitlistEmailNormalizer.normalize` (trim, lowercase, strip `+suffix` on the last `@`) | Already specified exactly like D-06; move to `common` or call it directly |
| Soft match teardown for ban | Own UPDATE on `matches` | `MatchService.endMatch(userA, userB, reason)` | Also clears swipe history; `ended_reason` is `VARCHAR(20)` |
| Refresh revocation | Loading and saving each token | One `@Modifying` JPQL `UPDATE RefreshToken t SET t.revoked = true WHERE t.user.id = :id AND t.revoked = false` | `AuthService.revokeAllUserTokens` is private and loads entities; sanction needs a reusable bulk form |
| Route enumeration for the sweep test | Hand-written route list | `AdminRouteDiscovery.discover` (test code) filtered to non-admin | Follows the live handler mappings |

**Key insight:** every piece of this phase already has an in-repo precedent (block predicate, AFTER_COMMIT listener, Caffeine buckets, Flyway migration test, route sweep). The only genuinely new mechanism is the decorator-based session close.

## Runtime State Inventory

Not a rename/refactor/migration phase. The only stateful artifact introduced is new data (`user_sanctions`, `banned_emails`); no existing runtime state carries an old name. Skipped.

## Enforcement Surfaces (the planner's checklist)

The v2.3 research listed 14. Verified against current code, with corrections and one addition (#15).

| # | Surface | Current code (verified) | Change |
|---|---------|-------------------------|--------|
| 1 | `AuthService.login` | password check, then `EMAIL_NOT_VERIFIED` | After the password match, `gate.restrictionOf(user.id)`; throw `AccountRestrictedException`. Recommend before the verified check (see Open Questions) |
| 2 | `AuthService.refreshToken` | `findByToken` -> `revoked` branch (revokeAll + `InvalidTokenException("Token reuse detected")`) -> expiry | After `findByToken` succeeds, check `storedToken.user.id` BEFORE the `revoked` branch (D-09) |
| 3 | Sanction time | `revokeAllUserTokens` private | Bulk `@Modifying` revoke in `RefreshTokenRepository`, called by `SanctionService` in the same transaction |
| 4 | `JwtAuthenticationFilter` | validates JWT, sets principal, no DB | After validate, `gate.restrictionOf`; restricted -> clear nothing was set, write 403 body, return |
| 5 | STOMP CONNECT | `handleConnect` validates JWT only | Gate check; restricted -> close + drop |
| 6 | STOMP SEND/SUBSCRIBE | only SUBSCRIBE participant check | Gate check on both; close + drop (not throw) |
| 6b | STOMP forced close at sanction time | none | Decorator registry + AFTER_COMMIT terminator |
| 7 | Feed SQL (`SwipeRepository.findDiscoveryFeed`) | two UNION ALL branches, each with a `NOT EXISTS ... blocks` clause | Add sanction `NOT EXISTS` to both, plus a `:now` parameter threaded from `DiscoveryService` |
| 8 | `DiscoveryService.getOwnerProfile`, `getUserProfile`, `swipe` (cat + user branch) | `blockService.isBlockedEitherWay` -> 404 | Replace with `interactionPolicy.isHidden`; keep the existing 404 messages and positions (block guard precedes duplicate-swipe check) |
| 9 | `ChatService.sendMessage`, `getMessages` | `isBlockedEitherWay` -> `ResourceNotFoundException("Conversation not found")` | Replace with `isHidden` |
| 10 | `MatchService.getMatches`, `ChatService.getConversations` | filter only `endedAt IS NULL` (blocks work because a block ends the match) | Filter rows whose other user is in `gate.restrictedAmong(otherIds)` (suspension keeps `endedAt` null, so an explicit filter is mandatory) |
| 11 | `ChatService.deliverUnreadMessages` | hidden set = `findHiddenConversationIdsForUser` (ended or blocked) | Add conversations whose other participant is restricted to the hidden set AFTER the hidden query and BEFORE the undelivered read (G-18-1 ordering); also `return 0` if the reconnecting user is itself restricted |
| 12 | Push: `PushNotificationService.notifyMatch/notifyMessage` | presence decision only | Skip restricted recipients; skip the whole match push if either participant is restricted; skip message push if recipient or sender restricted. Do not touch device tokens |
| 13 | Ban only | n/a | `SanctionService.ban` ends every active match with reason `"BAN"` via `endMatch` |
| 14 | Existing block predicate | `BlockService.isBlockedEitherWay` | Unchanged; composed by `InteractionPolicy` |
| 15 (new) | `MatchService.unmatch` | returns 204 for an active match even if the other user is suspended | Guard with `isHidden` -> `ResourceNotFoundException("Match not found")`, else a direct call reveals the dormant match (pretend-not-exist leak) |
| 16 (new) | `WebSocketSessionListener.handleSessionConnected` | `deliverUnreadMessages` after `Thread.sleep(200)` | Covered by the `return 0` guard in #11 |

**Not needing change:** profile/photo/cat/device/block/report endpoints for the sanctioned user themself (the filter 403 covers them under D-01); `BlockService.getBlockList`; `ReportService` (reporting a sanctioned user stays allowed). Public auth routes skipped by the filter (`register`, `login`, `refresh`, `forgot-password`, `reset-password`, `verify-email`, `resend-verification`, `confirm-email-change`, `/api/waitlist*`) stay open by design; login/refresh/register own their own enforcement.

## Common Pitfalls

### Pitfall 1: Throwing from the inbound interceptor does nothing visible
**What goes wrong:** the plan says "throw MessagingException on SEND for a restricted user" and tests pass only because nothing is persisted; the client sees no error and the socket stays open.
**Why it happens:** `registry.setPreserveReceiveOrder(true)` wraps each session channel in `OrderedMessageChannelDecorator`, which catches `Throwable`, logs "Failed to send", removes the message and returns `true` (probe: "ORDERED: returned true, no exception"). The exception never reaches `StompSubProtocolHandler`'s catch, which is the only place that sends an ERROR frame and closes with `CloseStatus.PROTOCOL_ERROR`.
**How to avoid:** return `null` from `preSend` (drop) and close via the registry. Same applies to the existing CONNECT failure branch: a bad-token CONNECT today leaves the socket open with no CONNECTED frame; the existing test "WebSocket connection without JWT is rejected" asserts nothing (`assert(true)`). Do not copy that test style.
**Warning signs:** `Failed to send GenericMessage...` ERROR logs; `session.isConnected` still true after a rejected frame.

### Pitfall 2: Sanctioned refresh looks like token theft
**What goes wrong:** sanction revokes all refresh tokens; the app's next refresh hits the `revoked` branch, which calls `revokeAllUserTokens` and answers 401 "Token reuse detected".
**How to avoid:** D-09 ordering: sanction check right after `findByToken`, before `revoked`. Test: seed sanction through the service (tokens now revoked), refresh with the pre-sanction token -> 403 with `ACCOUNT_*`, not 401.
**Side effect to document:** after the sanction ends, the user's old (revoked) refresh token yields a 401 reuse-detected (harmless: all already revoked); the app must re-login.

### Pitfall 3: Cache poisoning window on eviction
**What goes wrong:** eviction inside the transaction, or on a different thread than commit, lets a concurrent reader re-cache the pre-commit "no restriction".
**How to avoid:** AFTER_COMMIT, synchronous. Verified safe against an in-flight load (probe). Residual: other instances stay stale for up to the 60 s TTL (accepted by D-02; the app is single-instance today, `PresenceRegistry` is in-memory single-instance by design).

### Pitfall 4: Feed twin drift
**What goes wrong:** the SQL predicate and the Kotlin predicate diverge (different expiry comparison, forgotten `lifted_at`), so feed and profile disagree.
**How to avoid:** both express "active = `lifted_at IS NULL AND (ends_at IS NULL OR ends_at > :now)`"; share one `const val` body if convenient; add a parity test over six states (none, active suspension, expired suspension, lifted suspension, ban, lifted ban).

### Pitfall 5: Test schema is Hibernate-built, not Flyway-built
**What goes wrong:** default `@SpringBootTest` runs use `ddl-auto: create-drop` and `flyway.enabled: false` (`src/test/resources/application.yml` lines 11-15), so a migration typo (partial index, CHECK, FK) is invisible, and a missing entity column is only caught by `validate` in the migration test.
**How to avoid:** a dedicated `UserSanctionMigrationTest` on a private database with Flyway on and `ddl-auto=validate` (copy `AdminAuditMigrationTest`'s `@DynamicPropertySource`), asserting the partial index, both CHECKs and the FK behavior; entity column lengths must match (`@Column(length = 12)` etc.).

### Pitfall 6: 403 body drift between the handler and the filter
**What goes wrong:** the MVC `ProblemDetail` flattening and a hand-written filter body differ in key names or instant formatting, so clients parse two shapes.
**How to avoid:** one `AccountRestrictionProblem` builder returning a plain map (`type`, `title`, `status`, `detail`, `code`, `reasonCode`, `suspendedUntil` as an ISO-8601 string via `DateTimeFormatter.ISO_INSTANT`) used for both; the handler returns it as `ProblemDetail` properties, the filter serializes it. A test compares the key sets of the login 403 and the filter 403.

### Pitfall 7: Pretend-not-exist leaks outside the listed surfaces
**What goes wrong:** `DELETE /api/matches/{targetUserId}` answers 204 for a dormant match with a suspended user, `markRead`, and `findOrCreateConversation` (called before the hidden check in `sendMessage`) touch a hidden pair.
**How to avoid:** add the `unmatch` guard (surface 15); keep the hidden check after conversation resolution as today (the 404 rolls the transaction back, so no conversation row survives); the route sweep plus the matrix test cover direct calls.

### Pitfall 8: Banned-email check order and existence oracles
**What goes wrong:** the check before invite validation lets anyone probe banned status without an invite; the check after the duplicate check returns 409 instead of D-06's 403 for a still-existing banned account.
**How to avoid:** order = age gate -> invite validate (does not consume) -> banned-email check -> duplicate check. The 409/403 distinction is an accepted oracle (D-06 locks the 403); note it in the Security Domain.

### Pitfall 9: Time source and lazy expiry
**What goes wrong:** the feed uses DB `now()`, the gate uses the JVM clock; tests with `MutableClock` cannot move the feed.
**How to avoid:** every predicate takes `:now` from the injected `Clock` (existing bean `clock()` in `AdminClockConfig`). Time-travel tests: either set `ends_at` into the past with `jdbcTemplate` or move a `MutableClock`; both work with a cache that compares `endsAt` at read time. Note: JWTs use `Date()`/`System.currentTimeMillis()`, not the `Clock`, so a far-future `MutableClock` does not expire access tokens.

### Pitfall 10: `confirm-email-change` can move a banned account to a new email
**What goes wrong:** that route is public (token-bearing) and unfiltered, so a banned user with a pending token swaps the account email; the denylist holds only the old email.
**How to avoid:** in `confirmEmailChange`, if the user has an active BAN, also deny the new normalized email (one call) or refuse. Low cost; planner decides (Open Question 5).

### Pitfall 11: Gate bean cycles
**What goes wrong:** `JwtAuthenticationFilter`, `AuthService`, `WebSocketAuthInterceptor`, `ChatService` all depend on the gate; a gate that depends on `BlockService`/`MatchService` creates a cycle.
**How to avoid:** the gate depends only on `UserSanctionRepository` and `Clock`. `InteractionPolicy` depends on gate + `BlockService`. `SanctionService` depends on repos + `MatchService` + publisher.

## Code Examples

### V27 migration (recommended shape)
```sql
-- Source: .planning/research/ARCHITECTURE.md Decision 3, adapted; admins table is from V26 (admins.id UUID).
CREATE TABLE user_sanctions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID         NOT NULL REFERENCES users(id),           -- no cascade: SANC-01 "never hard-deleted" [ASSUMED]
    type                VARCHAR(12)  NOT NULL,
    reason_code         VARCHAR(32)  NOT NULL,
    reason_text         VARCHAR(1000),
    starts_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ends_at             TIMESTAMPTZ,
    lifted_at           TIMESTAMPTZ,
    lifted_by_admin_id  UUID REFERENCES admins(id),
    created_by_admin_id UUID         NOT NULL REFERENCES admins(id),
    report_id           UUID REFERENCES reports(id) ON DELETE SET NULL,
    CONSTRAINT chk_user_sanctions_type CHECK (type IN ('SUSPENSION', 'BAN')),
    CONSTRAINT chk_user_sanctions_ends CHECK ((type = 'BAN' AND ends_at IS NULL) OR (type = 'SUSPENSION' AND ends_at IS NOT NULL))
);
CREATE INDEX idx_user_sanctions_active ON user_sanctions (user_id) WHERE lifted_at IS NULL;

-- Denylist: survives account deletion (D-06), so NO foreign key to users or user_sanctions.
CREATE TABLE banned_emails (
    email_hash          VARCHAR(64) PRIMARY KEY,           -- hex SHA-256 of the normalized email [ASSUMED: hash over plaintext]
    source_user_id      UUID,
    source_sanction_id  UUID,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
```
`created_by_admin_id` is a plain `UUID` column in the entity (precedent: `AdminAuditLog.actorAdminId`), so the default Hibernate test schema has no FK and tests can seed with any UUID; the migration test inserts a real admin row (helper `insertAdmin` exists in `AdminAuditMigrationTest`).

### 403 body (shared)
```kotlin
// Existing convention: ProblemDetail + setProperty("code", ...) (GlobalExceptionHandler.handleEmailNotVerified).
// Verified lines 67-71: val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ...); problem.title = "Forbidden"; problem.setProperty("code", "EMAIL_NOT_VERIFIED")
object AccountRestrictionProblem {
    fun properties(r: ActiveRestriction): Map<String, Any?> = linkedMapOf(
        "code" to if (r.type == SanctionType.BAN) "ACCOUNT_BANNED" else "ACCOUNT_SUSPENDED",
        "reasonCode" to r.reasonCode,
        "suspendedUntil" to r.endsAt?.let(DateTimeFormatter.ISO_INSTANT::format)     // omitted/null for a ban
    )
}
```
Do not put `reason_text` in the 403 in this phase (free text is a Phase 21 notice concern; keeps reporter-identity leaks out of scope).

### Filter integration
```kotlin
// JwtAuthenticationFilter.doFilterInternal, after jwtService.validateToken(token):
val userId = UUID.fromString(claims.subject)
gate.restrictionOf(userId)?.let { writeRestricted(response, it); return }
SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(userId.toString(), null, emptyList())
// writeRestricted: status 403, contentType application/problem+json, body = JSON of title "Forbidden", status 403, detail, AccountRestrictionProblem.properties(r)
```

### SanctionService.ban (outline)
```kotlin
@Transactional
fun ban(userId: UUID, adminId: UUID, reasonCode: SanctionReasonCode, reasonText: String? = null, reportId: UUID? = null): UserSanction {
    val sanction = repository.save(UserSanction(userId = userId, type = SanctionType.BAN, reasonCode = reasonCode, endsAt = null, createdByAdminId = adminId, ...))
    refreshTokenRepository.revokeAllForUser(userId)
    matchRepository.findByUser1IdOrUser2Id(userId).forEach { m ->                         // active matches only
        val other = if (m.user1.id == userId) m.user2.id!! else m.user1.id!!
        matchService.endMatch(userId, other, "BAN")                                       // existing reasons: "BLOCK", "UNMATCH"
    }
    bannedEmailService.deny(userRepository.getReferenceById(userId).email, userId, sanction.id!!)
    publisher.publishEvent(SanctionChangedEvent(userId, closeSessions = true))
    return sanction
}
```
`suspend(userId, endsAt, ...)` is the same minus match end and denylist; it requires `endsAt` in the future. `lift(userId, adminId)` sets `lifted_at`/`lifted_by_admin_id` on every open row, removes the denylist row for that sanction (Open Question 3), publishes the event with `closeSessions = false`. Phase 21 wraps these in `AdminActionService` with audit; Phase 20 adds no endpoint and no audit.

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| "STOMP ERROR frame does not close the socket" (#23039) | Fixed in 5.1.8: `StompSubProtocolHandler.sendErrorMessage` closes with `PROTOCOL_ERROR` | 2019 | Irrelevant here because `preserveReceiveOrder` swallows the exception first |
| Spring 7 / Jackson 3 | `tools.jackson.databind.ObjectMapper` in tests | Boot 4 | Filter body: hand-build a map rather than rely on `ProblemDetail` mixins |

**Deprecated/outdated claims in the v2.3 research:** SUMMARY.md/ARCHITECTURE.md row 6 ("an exception from the inbound interceptor is returned as a STOMP ERROR frame") is incorrect for this configuration; STATE.md's #23039 flag is stale (issue closed).

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | Messages suppressed during a suspension are marked delivered (as blocks do today), so their reconnect previews never resurface after the suspension ends; history, unread counts and `lastReadAt` are unaffected | Surfaces #11 | User may prefer undelivered rows be left intact for suspensions so previews return; low impact, preview-only |
| A2 | `user_sanctions.user_id` FK has no cascade (SANC-01 "never hard-deleted"); account deletion does not exist yet, so a future deletion feature must decide | V27 | If account deletion ships before a retention decision, deleting a sanctioned user fails loudly (intended) or evidence vanishes if switched to CASCADE |
| A3 | Lifting a BAN removes its denylist row (D-06 says the denylist persists after account deletion, not after a lift) | `SanctionService.lift` | If the owner wants permanent email bans even after lift, drop the removal |
| A4 | No user logout endpoint exists, so the D-01 exemption list is empty; `DELETE /api/devices/{deviceId}` stays gated (403) | Open Questions | App logout flow shows a 403 on device unregister for a sanctioned user |
| A5 | The sanction check runs right after the password match, before `EMAIL_NOT_VERIFIED` | Surface #1 | ARCHITECTURE.md placed it after the verified check; either is enumeration-safe |
| A6 | `banned_emails` stores a SHA-256 hex of the normalized email, not plaintext (no PII at rest; matching only) | V27 | If ops need to read the list, store plaintext; pitfall research (PITFALLS #12) leans to hashing |
| A7 | Gmail dot-aliasing and other provider rules are out of scope (D-06 lists lowercase, trim, strip plus only) | Normalization | A determined banned user re-registers with a dotted variant (known residual) |
| A8 | The forced close via `WebSocketHandlerDecoratorFactory` works end to end on Tomcat in the test and production configuration | Pattern 4 | Source/javadoc verified, not run; mitigated by making the first plan task a failing-first STOMP integration test |
| A9 | Synthetic feed dataset (40k users, 0.5% sanctioned, whole radius in range) is representative enough for the plan-shape conclusion | Flag 3 | Plan shape (anti join on partial index) is data-independent in kind; absolute times are not production numbers |
| A10 | Reason-code vocabulary: `HARASSMENT, SPAM, FAKE_PROFILE, INAPPROPRIATE_CONTENT, TERMS_VIOLATION, OTHER` (the `ReportCategory` values plus `TERMS_VIOLATION`), stored as `VARCHAR(32)` with Kotlin enum validation and no DB CHECK | V27 | Phase 21 may want more codes; a CHECK would force a migration |
| A11 | Production runs one instance (so post-commit eviction is immediate); the 60 s TTL is the only cross-instance bound | Pattern 2 | Multi-instance: sanction visible within 60 s, STOMP close only reaches sessions on the committing instance |

## Open Questions (RESOLVED)

Resolution status: every question below is RESOLVED in the sense that the phase plans adopted the researcher's recommendation as a documented plan default and built it into a task with a test. These are plan defaults, not user-confirmed decisions: each is also listed under "Flagged assumptions" in the plan that implements it and in the Assumptions Log above, so the owner can still override any of them before or after execution. None contradicts a locked decision (D-01..D-10).

1. **D-01 "logout stays open" has no route to exempt.** (RESOLVED, assumption A4, plan 20-03)
   - What we know: no user logout endpoint exists (only admin logout in `AdminSessionController`; re-checked with a search of `src/main` for "logout": every hit is under `admin/`); the nearest equivalents are `DELETE /api/devices/{deviceId}` and the client simply discarding tokens.
   - Resolution (plan default): the D-01 logout exemption list is EMPTY, because there is no user logout route to exempt. It is one named constant, `JwtAuthenticationFilter.SANCTION_EXEMPT_PATH_PREFIXES = emptyList()`, which 20-03 Task 3 declares and asserts empty in `SanctionAccessTokenIntegrationTest` case (g), so adding an exemption later forces a conscious test change. Logout is client-side token discard. `DELETE /api/devices/{deviceId}` stays gated (403). No user logout endpoint is added (out of this phase's scope list). Consequence flagged for the owner: the app's device-unregister call returns 403 for a sanctioned user.
2. **Sanction check vs `EMAIL_NOT_VERIFIED` order in login** (A5). RESOLVED (plan default, plan 20-03 Task 1): the sanction check runs right after the password match and before `EMAIL_NOT_VERIFIED`; case (d) asserts it. Both orders are enumeration-safe because the password must already be correct.
3. **Does lifting a ban remove the denylist row?** (A3). RESOLVED (plan default, plan 20-02 Task 2): yes, `SanctionService.lift` calls `BannedEmailService.releaseForSanction` keyed by `source_sanction_id`; case (d) asserts it. If the owner wants permanent email bans even after a lift, drop that call.
4. **Suppressed-message handling for suspensions** (A1). RESOLVED (plan default, plan 20-06): follow the existing block semantics; undelivered messages from a restricted sender are marked delivered and never pushed as a reconnect preview, and stay in history.
5. **Banned user changing email through the public `confirm-email-change`** (Pitfall 10). RESOLVED (plan default, plan 20-03 Task 2): when the account has an active ban, `confirmEmailChange` denies the new normalized email under the same source sanction id; the swap itself is not blocked; case (m) asserts it.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK (Temurin) | Gradle build/tests | yes | 17.0.21 | none needed |
| Podman | Testcontainers, local Postgres/MinIO | yes (postgres + minio containers running) | `podman ps` shows `imresamu/postgis:16-3.4-alpine`, `chainguard/minio` | none needed |
| Gradle wrapper | `./gradlew test` | yes | `gradlew` present | none needed |
| PostgreSQL 16 + PostGIS (dev, port 5432) | EXPLAIN evidence, local run | yes, Flyway at V26 | 16 / 3.4 | Testcontainers |
| `gh` CLI | read Spring sources | yes (authenticated) | — | raw.githubusercontent.com via curl worked |

**Missing dependencies with no fallback:** none.
**Missing dependencies with fallback:** none. Note: the throwaway `plan_probe` database used for the feed-plan evidence was dropped; the dev database was never modified.

## Validation Architecture

### Test Framework
| Property | Value |
|----------|-------|
| Framework | JUnit 5 + Spring Boot Test (`@SpringBootTest`, MockMvc, `WebSocketStompClient`) + MockK 1.13.11 + Awaitility + Testcontainers 1.20.6 |
| Config file | `src/test/resources/application.yml` (Hibernate `create-drop`, Flyway disabled, Hikari pool 4); `BaseIntegrationTest` truncates all public tables per test |
| Quick run command | `./gradlew test --tests "com.catspell.api.moderation.sanction.AccountAccessGateTest"` (pure unit, seconds) |
| Full suite command | `./gradlew test` (511 existing tests at v2.2 close, plus Phase 19) |

### Phase Requirements -> Test Map
| Req ID | Behavior | Test Type | Automated Command | File Exists? |
|--------|----------|-----------|-------------------|-------------|
| SANC-02 | Login 403 `ACCOUNT_SUSPENDED`/`ACCOUNT_BANNED` with `reasonCode` and `suspendedUntil` (ban omits) | integration | `./gradlew test --tests "*SanctionAuthEnforcementIntegrationTest"` | Wave 0 |
| SANC-02 | Refresh with a pre-sanction token returns 403 (not 401), tokens were revoked by the service | integration | same class | Wave 0 |
| SANC-02 | Sanction revokes all refresh tokens in the same transaction | integration | `*SanctionServiceIntegrationTest` | Wave 0 |
| SANC-03 | Previously issued access token gets 403 on every non-public user route (route sweep, sanctioned vs control user) | integration | `*SanctionRouteSweepIntegrationTest` | Wave 0 |
| SANC-03 | Gate evicted on commit: a cached "active" entry flips to restricted immediately after `SanctionService` returns | integration/unit | `*SanctionServiceIntegrationTest`, `*AccountAccessGateTest` | Wave 0 |
| SANC-03 | STOMP CONNECT with a restricted token fails fast; SEND/SUBSCRIBE dropped (no message row, no subscription) and the socket closes; open session is force-closed after commit (Awaitility on `isConnected`) and `PresenceRegistry` is cleared | integration (STOMP) | `*StompSanctionEnforcementIntegrationTest` | Wave 0 |
| SANC-04 | Feed (cat card and human card branches), profile detail (both), swipe (cat and user branch), chat send/open, match list, conversation list, redelivery all hide a sanctioned user with 404/absent; unsuspend round trip restores | integration matrix | `*SanctionVisibilityMatrixIntegrationTest` | Wave 0 |
| SANC-04 | SQL twin parity: six sanction states agree between gate and feed | integration | `*FeedSanctionPredicateIntegrationTest` | Wave 0 |
| SANC-04 | No match/message push to a restricted user; device tokens stay active | unit (MockK, pattern `PushNotificationServiceTest`) + integration | `*PushSanctionSuppressionTest` | Wave 0 |
| SANC-04 | `DELETE /api/matches/{target}` of a suspended user's match is 404 | integration | matrix class | Wave 0 |
| SANC-05 | Ban ends active matches (`ended_reason = 'BAN'`, swipes cleared); suspension leaves `ended_at` null and the match returns after expiry (set `ends_at` into the past or move `MutableClock`) | integration | `*SanctionMatchSemanticsIntegrationTest` | Wave 0 |
| SANC-06 | Register with banned email in original, mixed-case, padded and `+tag` forms returns 403 `ACCOUNT_BANNED`; unbanned email 201; denylist survives deleting the user row | integration | `*SanctionAuthEnforcementIntegrationTest` | Wave 0 |
| V27 | Flyway DDL + `validate`: partial index, both CHECKs, FK to `admins`, no FK on `banned_emails` | migration (private DB) | `*UserSanctionMigrationTest` | Wave 0 |

### Sampling Rate
- **Per task commit:** the task's own test class (single-class `--tests` filter); unit tests (gate, normalizer, push) under 30 s.
- **Per wave merge:** `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.chat.*" --tests "com.catspell.api.auth.*" --tests "com.catspell.api.discovery.*" --tests "com.catspell.api.push.*" --tests "com.catspell.api.match.*"`.
- **Phase gate:** full `./gradlew test` green before `/gsd-verify-work`.

### Wave 0 Gaps
- [ ] `src/test/kotlin/com/catspell/api/moderation/sanction/SanctionTestSupport.kt` — shared fixtures extracted from the private helpers duplicated in `BlockEnforcementIntegrationTest` (register+verify+login, profile, location, photos via S3, cat, swipe, mutual match, `feedUserIds`, `matchOtherUserIds`, `conversationIds`, `userId`); also a `sanction(userId, ...)` helper that calls `SanctionService`.
- [ ] STOMP helper (connect, send, subscribe, "is closed" via Awaitility) lifted from `ChatIntegrationTest.connectStomp`/`createStompClient`.
- [ ] A failing-first STOMP test proving the decorator close works end to end (this settles A8 before the rest of the STOMP work).
- [ ] `UserSanctionMigrationTest` on a private database, copying `AdminAuditMigrationTest`'s setup.
- [ ] Do not add a TRUNCATE-blocking trigger (would break `BaseIntegrationTest.cleanDatabase`).
- [ ] Reuse `AdminRouteDiscovery` (filter out `isAdmin`) and `MutableClock` (package `com.catspell.api.admin`, `AdminTestConfig.kt`); consider moving them to a neutral test package if the cross-package import is distasteful.
- Framework install: none.

## Security Domain

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | yes | Login/refresh rejection after the password check (no oracle for unknown email/wrong password); refresh checked before the reuse-detection branch |
| V3 Session Management | yes | Refresh tokens bulk-revoked at sanction time; access tokens neutralized by the per-request gate (cannot be revoked); forced STOMP close |
| V4 Access Control | yes | Gate on every authenticated route; `InteractionPolicy` for object-level visibility (pretend-not-exist 404 for hidden targets, including `unmatch`); route-sweep test |
| V5 Input Validation | yes | Email normalization (trim, lowercase, strip plus) via the existing normalizer before denylist lookup; enum-validated reason code |
| V6 Cryptography | limited | Denylist hash is SHA-256 (JDK `MessageDigest`, as `AuthService.hashToken` already does); no new crypto |
| V7 Error Handling | yes | One shared 403 body; no stack traces to clients; avoid ERROR-level log spam from dropped frames (return null, don't throw) |

### Known Threat Patterns for Spring Boot + STOMP

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Sanctioned user keeps using a valid 1-hour access token | Elevation / Spoofing | Per-request cached gate in `JwtAuthenticationFilter`, 403 not 401 (a 401 would trigger an app refresh loop) |
| Open WebSocket outlives the sanction | Elevation | CONNECT/SEND/SUBSCRIBE gate plus decorator-based close; hidden-target 404s stop new content reaching `/topic/chat/{id}` and `/user/queue/notifications` |
| Sanction evasion by re-registering with case or `+tag` variants | Spoofing | Normalize before denylist match; known residual: dot/alias variants and device/IP evasion (out of scope) |
| Banned-status oracle on register | Information disclosure | Accepted by D-06; placed behind invite validation; the pre-existing 409 duplicate-email oracle already exists on the same route |
| Stale cache after a sanction | Tampering (time-of-check) | AFTER_COMMIT synchronous eviction; Caffeine invalidate waits for in-flight loads (verified); 60 s TTL backstop |
| Reporter identity leaking through the 403 body | Information disclosure | The 403 carries only code, reason code, end date; no free text in this phase |
| Timing/enumeration on login | Information disclosure | Sanction check only after a correct password |
| Race: refresh in flight during sanction mints a token after the bulk revoke | Elevation | Harmless: the new token's use hits the refresh gate and the access token hits the filter gate |

## Sources

### Primary (HIGH confidence)
- Repository source read this session: `WebSocketConfig.kt`, `WebSocketAuthInterceptor.kt`, `JwtAuthenticationFilter.kt`, `AuthService.kt`, `AuthController.kt`, `SecurityConfig.kt`, `ChatService.kt`, `DiscoveryService.kt`, `SwipeRepository.kt`, `MatchService.kt`, `MatchRepository.kt`, `ConversationRepository.kt`, `MessageRepository.kt`, `BlockService.kt`, `PushNotificationService.kt`, `PushNotificationListener.kt`, `PresenceRegistry.kt`, `StompPresenceListener.kt`, `GlobalExceptionHandler.kt`, migrations V1, V2, V9, V14, V19, V20, V21, V26, test `BaseIntegrationTest.kt`, `ChatIntegrationTest.kt`, `BlockEnforcementIntegrationTest.kt`, `AdminAuditMigrationTest.kt`, `AdminRouteDiscovery.kt`, test and main `application.yml`.
- Spring Framework v7.0.7 source via raw.githubusercontent.com: `StompSubProtocolHandler` (catch -> `handleError` -> `sendErrorMessage` closes with `CloseStatus.PROTOCOL_ERROR` when no error handler), `OrderedMessageChannelDecorator` (`sendNextMessage` catches `Throwable`, logs, removes, `send` returns `true`), `SubProtocolWebSocketHandler` (sessions keyed by `session.getId()`, "WebSocketHandlerDecorator could close the session"), `WebSocketTransportRegistration.addDecoratorFactory` javadoc.
- Local probes (this session): (1) jshell-style `Probe.java` against spring-messaging 7.0.7: bare channel throws `MessagingException`, ordered decorator returns true with no exception; (2) `CProbe.java` against caffeine 3.2.3: invalidate blocks on in-flight load and removes the stale value; (3) `EXPLAIN (ANALYZE, BUFFERS)` of the real `findDiscoveryFeed` SQL, with and without the sanction predicate, on a PostGIS 16 database seeded with 40,000 users / 13,333 cats / 200 active sanctions (database dropped afterwards).
- https://github.com/spring-projects/spring-framework/issues/23039 — closed June 2019 in 5.1.8 (commit d2ec876), title "StompSubProtocolHandler does not close the connection after sending an ERROR frame".

### Secondary (MEDIUM confidence)
- `.planning/research/SUMMARY.md`, `ARCHITECTURE.md` (Decisions 3-4), `PITFALLS.md` (Pitfalls 2-4, 15) — design inputs; two claims corrected above.

### Tertiary (LOW confidence)
- None relied upon.

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH — no new packages; versions read from the Gradle cache.
- Architecture: HIGH for auth/visibility/feed/push surfaces (code read, plan measured); MEDIUM for the forced close (source and javadoc verified, end-to-end run deferred to the first plan task).
- Pitfalls: HIGH — the swallowed-exception finding and the Hibernate-built test schema are verified, not inferred.

**Research date:** 2026-12-11
**Valid until:** 2027-01-10 (stable stack; re-check only if Spring Framework or Boot is bumped)
