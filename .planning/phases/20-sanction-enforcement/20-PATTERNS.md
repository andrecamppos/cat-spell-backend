# Phase 20: Sanction Enforcement - Pattern Map

**Mapped:** 2026-12-11
**Files analyzed:** 27 (new + modified)
**Analogs found:** 26 / 27

All paths below are git-tracked source (root `src/...`, relative to `c:/Users/camposandre/personal/cat-spell-backend`). Main root: `src/main/kotlin/com/catspell/api` (written `M/`). Test root: `src/test/kotlin/com/catspell/api` (written `T/`).

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match |
|---|---|---|---|---|
| `src/main/resources/db/migration/V27__create_user_sanctions.sql` | migration | CRUD | `V26` admin migration (same dir) | exact |
| `M/moderation/model/UserSanction.kt`, `SanctionType.kt`, `SanctionReasonCode.kt` | model | CRUD | `M/moderation/model/Block.kt`, `ReportCategory.kt` | exact |
| `M/moderation/model/UserSanctionRepository.kt` | repository | CRUD | `M/moderation/model/BlockRepository.kt` | exact |
| `M/moderation/model/BannedEmail.kt`, `BannedEmailRepository.kt` | model | CRUD | `Block.kt` (no FK, plain UUID cols like `AdminAuditLog`) | role-match |
| `M/moderation/service/AccountAccessGate.kt`, `ActiveRestriction.kt` | service | request-response (cache) | `RateLimitBuckets` (Caffeine), RESEARCH Pattern 1 | role-match |
| `M/moderation/service/InteractionPolicy.kt` | service | request-response | `M/moderation/service/BlockService.kt` (`isBlockedEitherWay`) | role-match |
| `M/moderation/service/SanctionService.kt` | service | CRUD + event | `BlockService.block` (teardown via `matchService.endMatch`) | exact |
| `M/moderation/service/BannedEmailService.kt` | service | CRUD/transform | `M/waitlist/service/WaitlistEmailNormalizer.kt` | role-match |
| `M/moderation/event/SanctionEvents.kt`, `SanctionEnforcementListener.kt` | listener | event-driven | `M/push/event/PushNotificationListener.kt` | exact (minus `@Async`) |
| `M/common/exception/Exceptions.kt` (+`AccountRestrictedException`) | model | - | `EmailNotVerifiedException` line 9 | exact |
| `M/common/exception/GlobalExceptionHandler.kt` (+handler) | controller-advice | request-response | `handleEmailNotVerified` lines 67-73 | exact |
| `M/common/security/AccountRestrictionProblem.kt` | utility | transform | `writeUnauthorized` in `ProblemDetailAuthenticationEntryPoint.kt` | role-match |
| `M/common/security/JwtAuthenticationFilter.kt` (mod) | middleware | request-response | itself | exact |
| `M/common/security/WebSocketAuthInterceptor.kt` (mod) | middleware | event-driven | itself | exact |
| `M/chat/config/WebSocketConfig.kt` (mod) | config | - | itself | exact |
| `M/chat/session/StompSessionRegistry.kt`, `StompSessionTerminator.kt` | service | event-driven | none in repo (RESEARCH Pattern 4); `M/push/presence/PresenceRegistry.kt` for registry style | no analog |
| `M/push/presence/PresenceRegistry.kt` (+`sessionIdsOf`) | utility | pub-sub | itself | exact |
| `M/auth/service/AuthService.kt` (login, refresh, register, confirmEmailChange) | service | request-response | itself | exact |
| `M/auth/model/RefreshTokenRepository.kt` (+bulk revoke) | repository | CRUD | `BlockRepository.deleteByBlockerIdAndBlockedId` (`@Modifying`) | exact |
| `M/discovery/service/DiscoveryService.kt` (4 call sites: lines 117, 162, 226, 272) | service | request-response | itself | exact |
| `M/discovery/.../SwipeRepository.kt` (both feed branches, lines 60 and 94) | repository | request-response (native SQL) | itself | exact |
| `M/chat/service/ChatService.kt` (lines 67, 139, getConversations, deliverUnreadMessages) | service | request-response | itself | exact |
| `M/match/service/MatchService.kt` (`getMatches` ~111, `unmatch` 96) | service | request-response | itself | exact |
| `M/push/service/PushNotificationService.kt` | service | event-driven | itself | exact |
| `T/moderation/sanction/SanctionTestSupport.kt` + matrix/auth/route-sweep tests | test | integration | `T/moderation/BlockEnforcementIntegrationTest.kt`, `T/admin/AdminRouteDiscovery.kt` | role-match |
| `T/moderation/sanction/UserSanctionMigrationTest.kt` | test | migration | `T/admin/AdminAuditMigrationTest.kt` | exact |
| `T/moderation/sanction/AccountAccessGateTest.kt`, `PushSanctionSuppressionTest.kt` | test | unit | `PushNotificationServiceTest` (MockK) | role-match |

## Pattern Assignments

### `UserSanction.kt` / `BannedEmail.kt` (model, CRUD)

**Analog:** `M/moderation/model/Block.kt` lines 1-33
```kotlin
@Entity
@Table(name = "blocks")
class Block(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "blocker_id", nullable = false)
    var blocker: User,
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Block) return false
        return id != null && id == other.id
    }
    override fun hashCode(): Int = javaClass.hashCode()
}
```
Adapt: `UserSanction.userId`, `createdByAdminId`, `liftedByAdminId`, `reportId` are plain `UUID` columns (no `@ManyToOne`; precedent `AdminAuditLog.actorAdminId`) so the Hibernate `create-drop` test schema has no FK. `@Column(length = 12)` on `type`, `length = 32` on `reasonCode` (must match V27 for `ddl-auto=validate`). Enums stored as strings via `@Enumerated(EnumType.STRING)`. `BannedEmail`: `@Id emailHash: String` (length 64), no FK. Enum style: `M/moderation/model/ReportCategory.kt`.

### `UserSanctionRepository.kt` (repository, CRUD)

**Analog:** `M/moderation/model/BlockRepository.kt` lines 8-25
```kotlin
interface BlockRepository : JpaRepository<Block, UUID> {
    @Query("SELECT CASE WHEN COUNT(b) > 0 THEN true ELSE false END FROM Block b WHERE (...) OR (...)")
    fun existsBlockBetween(@Param("a") a: UUID, @Param("bId") bId: UUID): Boolean
    @Modifying
    @Query("DELETE FROM Block b WHERE b.blocker.id = :blockerId AND b.blocked.id = :blockedId")
    fun deleteByBlockerIdAndBlockedId(@Param("blockerId") blockerId: UUID, @Param("blockedId") blockedId: UUID): Int
}
```
Copy style: `@Query` JPQL with `@Param`; loader queries take `:now` (Clock instant), predicate `lifted_at IS NULL AND (ends_at IS NULL OR ends_at > :now)`. Single and bulk (`IN :ids`) forms.

### `RefreshTokenRepository.kt` (+ bulk revoke)

**Analog:** current file lines 6-9 plus `@Modifying` pattern above.
```kotlin
interface RefreshTokenRepository : JpaRepository<RefreshToken, UUID> {
    fun findByToken(token: String): RefreshToken?
    fun findAllByUserAndRevokedFalse(user: User): List<RefreshToken>
}
```
Add `@Modifying @Query("UPDATE RefreshToken t SET t.revoked = true WHERE t.user.id = :id AND t.revoked = false") fun revokeAllForUser(@Param("id") id: UUID): Int`.

### `V27__create_user_sanctions.sql` (migration)

**Analog:** the V26 admin migration (`src/main/resources/db/migration/V26*.sql`): header comment explaining intent, `UUID PRIMARY KEY DEFAULT gen_random_uuid()`, `TIMESTAMPTZ NOT NULL DEFAULT NOW()`, named `CONSTRAINT chk_<table>_<x> CHECK (...)`. Use the SQL in RESEARCH "V27 migration" verbatim (`admins(id)` FK exists from V26). No TRUNCATE-blocking trigger.

### `SanctionEnforcementListener.kt` (listener, event-driven)

**Analog:** `M/push/event/PushNotificationListener.kt` lines 16-31
```kotlin
@Component
class PushNotificationListener(private val pushNotificationService: PushNotificationService) {
    private val log = LoggerFactory.getLogger(PushNotificationListener::class.java)
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onMatchCreated(event: MatchCreatedEvent) {
        try { ... } catch (e: Exception) { log.warn("... {}: {}", event.matchId, e.message) }
    }
}
```
Differences: NO `@Async`; add `fallbackExecution = true`; evict gate first, then best-effort `terminator.closeSessionsOf` wrapped in try/catch with `log.warn`.

### `SanctionService.kt` (service, CRUD + event)

**Analog:** `M/moderation/service/BlockService.kt` lines 30-41
```kotlin
@Transactional
fun block(blockerId: UUID, blockedId: UUID) {
    if (blockerId == blockedId) throw SelfBlockException()
    ...
    matchService.endMatch(blockerId, blockedId, "BLOCK")
}
```
Constructor-injected repos/services, class-level `@Service`, `@Transactional` per method. Ban: `matchService.endMatch(userId, other, "BAN")` (signature `endMatch(userA, userB, reason)`, `MatchService.kt:77`, also clears swipes; reason fits `VARCHAR(20)`). Iterate `matchRepository.findByUser1IdOrUser2Id(userId)` (as `MatchService.getMatches` line 112 does), filter `endedAt == null`. Publish `SanctionChangedEvent` via `ApplicationEventPublisher`. Beware bean cycle: `BlockService` already depends on `MatchService`; gate must depend only on repo + `Clock`.

### `InteractionPolicy.kt` (service)

**Analog:** `BlockService.isBlockedEitherWay` lines 78-79
```kotlin
@Transactional(readOnly = true)
fun isBlockedEitherWay(a: UUID, b: UUID): Boolean = blockRepository.existsBlockBetween(a, b)
```
New: `fun isHidden(viewer, target) = gate.isRestricted(target) || gate.isRestricted(viewer) || blockService.isBlockedEitherWay(viewer, target)`. Replace the six call sites: `DiscoveryService.kt:117,162,226,272`, `ChatService.kt:67,139`. Keep message text and position (block guard before duplicate-swipe check).

### `AccountRestrictedException` + handler

**Analog:** `Exceptions.kt:9` and `GlobalExceptionHandler.kt:67-73`
```kotlin
class EmailNotVerifiedException(message: String = "Email address not verified") : RuntimeException(message)

@ExceptionHandler(EmailNotVerifiedException::class)
fun handleEmailNotVerified(ex: EmailNotVerifiedException): ProblemDetail {
    val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.message ?: "Email address not verified")
    problem.title = "Forbidden"
    problem.setProperty("code", "EMAIL_NOT_VERIFIED")
    return problem
}
```
New handler loops `AccountRestrictionProblem.properties(ex.restriction)` into `problem.setProperty(k, v)`.

### `JwtAuthenticationFilter.kt` (middleware)

**Analog:** itself, lines 53-65 (the try block that validates and sets the principal; failure path `writeUnauthorized(response, ...)`; `writeUnauthorized` at `ProblemDetailAuthenticationEntryPoint.kt:10-17` is the model for the 403 writer: `if (response.isCommitted) return`, set status, `APPLICATION_PROBLEM_JSON_VALUE`, write JSON). Add `private val gate: AccountAccessGate`; after `validateToken`, `gate.restrictionOf(UUID.fromString(claims.subject))?.let { writeRestricted(response, it); return }` BEFORE setting the SecurityContext, and OUTSIDE the `catch (e: Exception)` (otherwise the 403 return is fine but exceptions from the gate would be reported as 401; compute the restriction after the try block or catch narrowly). `shouldNotFilter` list (lines 16-37) stays unchanged: public auth routes own their enforcement. Hand-build the JSON from the map (Jackson 3 in Boot 4).

### `WebSocketAuthInterceptor.kt` (middleware)

**Analog:** itself. Current `preSend` returns non-null `Message<*>` and signals failure with `throw MessagingException(...)`, which RESEARCH proved is swallowed by `OrderedMessageChannelDecorator` (`setPreserveReceiveOrder(true)` at `WebSocketConfig.kt:27`). Change return type to `Message<*>?`, add `SEND` to the `when`, and for restricted users `sessions.close(accessor.sessionId); return null`. User id is read like line 65: `(accessor.user as? UsernamePasswordAuthenticationToken)?.name`. For CONNECT, after line 44-47 (`jwtService.extractUserId`), check gate. Do not change existing throw branches for non-sanction failures. Inject gate and `StompSessionRegistry` via constructor (constructor currently `jwtService`, `conversationParticipantRepository`).

### `WebSocketConfig.kt`

**Analog:** itself lines 30-32 (`configureClientInboundChannel`). Add `override fun configureWebSocketTransport(registration: WebSocketTransportRegistration) { registration.addDecoratorFactory(sessionRegistry) }` and inject the registry in the constructor (line 13-15 style).

### `StompSessionRegistry.kt` / `StompSessionTerminator.kt` (no repo analog)

Use RESEARCH Pattern 4 verbatim (`WebSocketHandlerDecoratorFactory` + `ConcurrentHashMap<String, WebSocketSession>`; close with `CloseStatus.POLICY_VIOLATION.withReason("ACCOUNT_RESTRICTED")`, never throws). Terminator maps `userId -> sessionIds` through new `PresenceRegistry.sessionIdsOf(userId)`; read `M/push/presence/PresenceRegistry.kt` (67 lines) before editing to match its concurrency idiom. First plan task: failing-first STOMP integration test (assumption A8), helpers lifted from `T/chat/ChatIntegrationTest.connectStomp/createStompClient`.

### `AuthService.kt`

Edit sites (read the file before editing; not excerpted here): `login` (after password match, before `EMAIL_NOT_VERIFIED` per A5), `refreshToken` (after `findByToken`, before the `revoked` branch, D-09), `register` (after invite validation, before duplicate check; `BannedEmailService.isDenied(email)` throws `AccountRestrictedException` BAN), `confirmEmailChange` (Pitfall 10). `hashToken` there (SHA-256) is the model for `BannedEmailService` hashing; normalization via `WaitlistEmailNormalizer.normalize` (object, `M/waitlist/service/WaitlistEmailNormalizer.kt`).

### Feed SQL (`SwipeRepository.findDiscoveryFeed`)

**Analog:** the existing block clause, lines 60 and 94:
```sql
AND NOT EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id = :requesterId AND b.blocked_id = rc.user_id) OR (b.blocker_id = rc.user_id AND b.blocked_id = :requesterId))
```
Add after each (use `up.user_id` in the human branch):
```sql
AND NOT EXISTS (SELECT 1 FROM user_sanctions sx WHERE sx.user_id = rc.user_id
                AND sx.lifted_at IS NULL AND (sx.ends_at IS NULL OR sx.ends_at > :now))
```
Add a `@Param("now") now: Instant` and thread `clock.instant()` from `DiscoveryService`.

### `MatchService.kt` / `ChatService.kt` list and unmatch guards

`MatchService.unmatch` lines 96-102: existing `ResourceNotFoundException("Match not found")` branch; add `interactionPolicy.isHidden(userId, targetUserId)` to that condition (surface 15). `getMatches` lines 111-114: after `matchRepository.findByUser1IdOrUser2Id(userId)`, compute `otherIds` and drop those in `gate.restrictedAmong(otherIds)` before the per-match profile/photo mapping (avoids wasted queries). Same for `ChatService.getConversations`; `deliverUnreadMessages` adds restricted conversations to the hidden set after `findHiddenConversationIdsForUser` and before the undelivered read.

### `PushNotificationService.kt`

Read before editing. Add early returns in `notifyMatch` / `notifyMessage` for restricted recipient/sender/participants via the gate; do not touch device tokens (D-10). Unit-test style: `PushNotificationServiceTest` (MockK).

### `UserSanctionMigrationTest.kt` (test, migration)

**Analog:** `T/admin/AdminAuditMigrationTest.kt` lines 28-72
```kotlin
@SpringBootTest
@TestPropertySource(properties = ["spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"])
class AdminAuditMigrationTest {
    companion object {
        private const val MIGRATION_DB = "admin_audit_migration_test"
        @JvmStatic @DynamicPropertySource
        fun migrationDatasource(registry: DynamicPropertyRegistry) {
            val base = BaseIntegrationTest.postgres
            DriverManager.getConnection(base.jdbcUrl, base.username, base.password).use { conn ->
                conn.createStatement().use { st ->
                    st.execute("DROP DATABASE IF EXISTS $MIGRATION_DB"); st.execute("CREATE DATABASE $MIGRATION_DB") } }
            val migrationUrl = base.jdbcUrl.replaceFirst("/${base.databaseName}", "/$MIGRATION_DB")
            registry.add("spring.datasource.url") { migrationUrl }
            registry.add("spring.datasource.username", base::getUsername)
            registry.add("spring.datasource.password", base::getPassword)
            registry.add("storage.s3.endpoint") { "http://${BaseIntegrationTest.minio.host}:${BaseIntegrationTest.minio.getMappedPort(9000)}" }
            registry.add("storage.s3.access-key") { "catspell" }
            registry.add("storage.s3.secret-key") { "catspell123" }
        }
    }
    private fun insertAdmin(id: UUID = UUID.randomUUID(), email: String = "op-${UUID.randomUUID()}@example.com"): UUID { /* INSERT INTO admins (id, email, password_hash) */ }
```
Does not extend `BaseIntegrationTest`. Use a distinct `MIGRATION_DB` name. Assert partial index, both CHECKs, FK to `admins`, no FK on `banned_emails`.

### Matrix / route sweep tests

Copy helpers from `T/moderation/BlockEnforcementIntegrationTest.kt` (private register+verify+login, profile, cat, swipe, match, `feedUserIds`, `matchOtherUserIds`) into `SanctionTestSupport.kt`. Route sweep: `T/admin/AdminRouteDiscovery.discover` filtered to non-admin. Time travel: `MutableClock(anchor)` with `set/advance` (`T/admin/AdminTestConfig.kt:25`), clock bean comes from `AdminClockConfig.clock()` (`Clock.systemUTC()`, overridable via `@Primary` test bean). Sanctioned-state tests must NOT be `@Transactional` (AFTER_COMMIT never fires).

## Shared Patterns

### 403 body (one builder, two writers)
**Source:** `GlobalExceptionHandler.handleEmailNotVerified` (ProblemDetail + `setProperty("code", ...)`).
**Apply to:** `GlobalExceptionHandler` handler, `JwtAuthenticationFilter.writeRestricted`, login/refresh/register. Keys: `title` "Forbidden", `status`, `detail`, `code` (`ACCOUNT_SUSPENDED`/`ACCOUNT_BANNED`), `reasonCode`, `suspendedUntil` (ISO instant, null/omitted for ban). No `reason_text`.

### Post-commit side effects
**Source:** `PushNotificationListener` (`@TransactionalEventListener(AFTER_COMMIT)`). **Apply to:** gate eviction + STOMP close, synchronous, `fallbackExecution = true`.

### Single time source
**Source:** `AdminClockConfig.clock()` bean. **Apply to:** gate, repository loader queries, feed `:now`.

### Config keys
`@Value("\${app.sanction.gate-ttl-seconds:60}")` style only; no `@ConfigurationProperties` (AGENTS.md).

### Pretend-not-exist 404
Reuse existing `ResourceNotFoundException` messages at each site ("Conversation not found", "Match not found", existing discovery messages).

### Tracked-source check
All analog paths verified under `src/` (tracked); `git ls-files` confirmed for `JwtAuthenticationFilter.kt` and the `admin` test dir. No `.gsd/capabilities` mirror paths used.

## No Analog Found

| File | Role | Data Flow | Reason |
|---|---|---|---|
| `M/chat/session/StompSessionRegistry.kt` / `StompSessionTerminator.kt` | service | event-driven | No `WebSocketHandlerDecoratorFactory` in repo; use RESEARCH Pattern 4 (Spring 7.0.7 javadoc-backed) |

## Metadata

**Analog search scope:** `moderation/`, `common/security`, `common/exception`, `chat/config`, `push/`, `match/`, `discovery/`, `admin/` (main and test), `db/migration`.
**Files scanned:** about 25 (several read from RESEARCH-verified line refs rather than re-read: AuthService, ChatService, DiscoveryService, SwipeRepository, PushNotificationService, PresenceRegistry; the planner should read these before editing).
**Pattern extraction date:** 2026-12-11
