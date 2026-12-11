# Phase 19: Admin Identity & Audit - Pattern Map

**Mapped:** 2026-12-10
**Files analyzed:** 29 (new + modified + deleted)
**Analogs found:** 25 / 29 (all analog paths verified git-tracked under `src/`, none are gitignored mirrors)

Base path for `main` code: `src/main/kotlin/com/catspell/api/` (abbrev `M/`). Tests: `src/test/kotlin/com/catspell/api/` (abbrev `T/`).

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match |
|---|---|---|---|---|
| `M/admin/config/AdminSecurityConfig.kt` (chain @Order(1)) | config | request-response | `M/common/config/SecurityConfig.kt` | exact |
| `M/common/config/SecurityConfig.kt` (modify: @Order(2), admin -> denyAll) | config | request-response | itself (line 41) | exact |
| `M/admin/config/AdminCorsPolicy.kt` | config | request-response | `M/common/config/WaitlistCorsPolicy.kt` | exact |
| `M/admin/security/AdminJwtService.kt` | service | transform | `M/common/security/JwtService.kt` | exact |
| `M/admin/security/AdminJwtAuthenticationFilter.kt` (plain class, NOT a bean) | middleware | request-response | `M/common/security/AdminTokenFilter.kt` + `JwtAuthenticationFilter.kt` | role-match |
| `M/common/security/JwtAuthenticationFilter.kt` (modify: keep admin skip, fix comment) | middleware | request-response | itself (lines 31-34) | exact |
| `M/admin/security/AdminAccessDeniedHandler.kt` | middleware | request-response | `M/common/security/ProblemDetailAuthenticationEntryPoint.kt` | role-match |
| `M/admin/config/AdminProperties` validation (JWT secret / AES key fail-fast) | config | startup | `M/common/security/AdminTokenGuard.kt` (init check) | exact |
| `M/common/security/RateLimitFilter.kt` (modify: split ADMIN into ADMIN_AUTH / ADMIN_API, OPTIONS exempt) | middleware | request-response | itself (lines 52-58, 92-97, 131-139) | exact |
| `M/common/security/ClientIpResolver.kt` (extract) | utility | transform | `RateLimitFilter.resolveClientIp` (lines 152-177) | exact (extraction) |
| `M/admin/auth/AdminAuthController.kt` | controller | request-response | `M/auth/controller/AuthController.kt` | exact |
| `M/admin/auth/AdminAuthService.kt` (login/totp/refresh/logout/change-password) | service | request-response | `M/auth/service/AuthService.kt` | exact |
| `M/admin/auth/TotpService.kt` | service | transform | none in repo (use RESEARCH "TOTP" example) | no analog |
| `M/admin/auth/TotpSecretCipher.kt` | service | transform | none (use RESEARCH "Secret at rest") | no analog |
| `M/admin/account/Admin.kt` + `AdminRepository.kt` | model | CRUD | `M/auth/model/User.kt` + `UserRepository.kt` | exact |
| `M/admin/account/AdminAccountController.kt` + `AdminAccountService.kt` (`/api/admin/admins`) | controller/service | CRUD | `M/waitlist/controller/WaitlistAdminController.kt` + `M/invite/service/InviteService.kt` | role-match |
| `M/admin/session/AdminSession.kt`, `AdminRefreshToken.kt` + repos | model | CRUD | `M/auth/model/RefreshToken.kt` + `RefreshTokenRepository.kt` (+ `PasswordResetTokenRepository.markUsed`) | exact |
| `M/admin/session/AdminSessionService.kt` | service | CRUD | `AuthService.refreshToken` + `createRefreshToken`/`revokeAllUserTokens` | role-match |
| `M/admin/audit/AdminAuditLog.kt` (@Immutable entity), `AdminAuditAction.kt` | model | CRUD (append) | `M/invite/model/Invite.kt` (entity style) | partial |
| `M/admin/audit/AdminAuditService.kt` (MANDATORY propagation) | service | CRUD | `M/invite/service/InviteService.kt` (@Transactional service) | partial |
| `M/admin/audit/AuditController.kt` + `AuditQueryService.kt` (keyset list) | controller/service | request-response | `WaitlistAdminController.list` | partial |
| `M/admin/bootstrap/AdminBootstrapRunner.kt` | service | batch (startup) | none (no ApplicationRunner in repo) | no analog |
| `M/invite/controller/InviteAdminController.kt` (modify) | controller | request-response | itself | exact |
| `M/waitlist/controller/WaitlistAdminController.kt` (modify) | controller | request-response | itself | exact |
| `M/invite/model/IssueInviteRequest.kt`, `waitlist/model/WaitlistDtos.kt` (add `reason`, `ConvertWaitlistRequest`) | model (DTO) | request-response | `IssueInviteRequest.kt` | exact |
| `M/common/exception/Exceptions.kt` / `GlobalExceptionHandler.kt` (new admin exceptions) | utility | request-response | itself (`AdminAuthException`, `InvalidCredentialsException` handlers) | exact |
| `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql` | migration | CRUD | `V23__*invite*.sql` (table style) + RESEARCH trigger sketch | role-match |
| DELETE `M/common/security/AdminTokenFilter.kt`, `AdminTokenGuard.kt` | - | - | - | - |
| `T/admin/AdminTestSupport.kt` (replaces `T/TestAdminToken.kt`) | test | utility | `T/TestAdminToken.kt` | role-match |
| `T/admin/AdminAuditMigrationTest.kt` | test | Flyway-private-DB | `T/invite/InviteMigrationTest.kt` (and `waitlist/WaitlistMigrationTest`) | exact |
| `T/admin/*IntegrationTest.kt` (login, session, lockout, audit, isolation) | test | request-response | `T/invite/InviteAdminEndpointIntegrationTest.kt` | exact |

## Pattern Assignments

### `M/admin/config/AdminSecurityConfig.kt` (config, request-response)

**Analog:** `M/common/config/SecurityConfig.kt`

**Imports** (lines 1-16): `HttpSecurity`, `EnableWebSecurity`, `SessionCreationPolicy`, `SecurityFilterChain`, `UsernamePasswordAuthenticationFilter`, `UrlBasedCorsConfigurationSource`, `ProblemDetailAuthenticationEntryPoint`.

**Core chain pattern** (lines 26-54):
```kotlin
http
    .csrf { it.disable() }
    // The source is passed explicitly so Spring Security never resolves a CorsConfigurationSource by name/type.
    .cors { it.configurationSource(corsConfigurationSource()) }
    .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
    .authorizeHttpRequests { ... it.anyRequest().authenticated() }
    .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter::class.java)
    .exceptionHandling { it.authenticationEntryPoint(authenticationEntryPoint) }
return http.build()
```
Admin chain: add `@Order(1)` + `.securityMatcher("/api/admin/**")`, `permitAll` only for the four POST auth routes, `anyRequest().hasRole("ADMIN")`. Construct `AdminJwtAuthenticationFilter(...)` inline (not a bean). See RESEARCH Pattern 1 for the full block.

**Modify existing** (line 41): replace `it.requestMatchers("/api/admin/**").permitAll()` with `denyAll()` and add `@Order(2)` on `securityFilterChain`. Do NOT name the admin CORS source bean `corsConfigurationSource` (line 64 already owns that name). `passwordEncoder()` (line 71) stays a single bean; admin service keeps its own private `BCryptPasswordEncoder(12)`.

---

### `M/admin/config/AdminCorsPolicy.kt` (config)

**Analog:** `M/common/config/WaitlistCorsPolicy.kt` (lines 16-33)
```kotlin
@Component
class WaitlistCorsPolicy(@Value("\${app.waitlist.allowed-origins:}") rawOrigins: String) {
    val configuration: CorsConfiguration? = buildConfiguration(rawOrigins)
    private fun buildConfiguration(rawOrigins: String): CorsConfiguration? {
        val origins = rawOrigins.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (origins.isEmpty()) return null
        return CorsConfiguration().apply {
            allowedOrigins = origins; allowedMethods = listOf("POST")
            allowedHeaders = listOf("Content-Type"); allowCredentials = false; maxAge = 3600L
        }
    }
}
```
Adapt: key `app.admin.allowed-origins` (env `ADMIN_ALLOWED_ORIGINS`), methods GET/POST/PUT/PATCH/DELETE, headers `Content-Type, Authorization`, expose a `source()` returning `UrlBasedCorsConfigurationSource` registered on `/api/admin/**`; null/empty origins register nothing (deny-by-default). Test mirror: `T/common/WaitlistCorsPolicyTest.kt`.

---

### `M/admin/security/AdminJwtService.kt` (service, transform)

**Analog:** `M/common/security/JwtService.kt` (lines 12-43)
```kotlin
@Service
class JwtService(@Value("\${jwt.secret}") private val secret: String, @Value("\${jwt.access-token-expiry}") private val accessTokenExpiry: Long) {
    private val secretKey: SecretKey by lazy { Keys.hmacShaKeyFor(java.util.Base64.getDecoder().decode(secret)) }
    fun generateAccessToken(...) = Jwts.builder().subject(...).issuedAt(Date()).expiration(...).signWith(secretKey, Jwts.SIG.HS512).compact()
    fun validateToken(token: String): Claims = Jwts.parser().verifyWith(secretKey).build().parseSignedClaims(token).payload
}
```
Differences to apply: use `@Value("\${app.admin.jwt-secret}")`, build the key eagerly in `init` and `require(bytes.size >= 64)` and `!= jwt.secret` bytes (do NOT use `by lazy`, Pitfall 6); add `.issuer("catspell-admin")`, `.audience().add(...)`, `requireIssuer`/`requireAudience` on the parser; inject a `Clock`. Claim layout in RESEARCH Pattern 2 / "Admin JWT" example.

---

### `M/admin/security/AdminJwtAuthenticationFilter.kt` (middleware)

**Analogs:** `M/common/security/JwtAuthenticationFilter.kt` (lines 38-67) and `AdminTokenFilter.kt` (lines 27-52, "deliberately not a Spring component").

**Core pattern:**
```kotlin
val authHeader = request.getHeader("Authorization")
if (authHeader == null || !authHeader.startsWith("Bearer ")) { filterChain.doFilter(request, response); return }
val token = authHeader.substring(7)
try { val claims = jwtService.validateToken(token); /* set SecurityContext */ }
catch (e: Exception) { writeUnauthorized(response, "Invalid or expired token"); return }
filterChain.doFilter(request, response)
```
`writeUnauthorized` is `internal` in `M/common/security/ProblemDetailAuthenticationEntryPoint.kt` line 10 (same Gradle module, so callable). Admin version: after parse, one DB lookup of admin + session by `(sub, sid)`; reject disabled/revoked/expired with the same generic 401; set `UsernamePasswordAuthenticationToken(AdminPrincipal(...), null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))`. Must be a plain class (no `@Component`): `AdminTokenFilter` KDoc at lines 21-23 documents why Boot would double-register it on `/*`.

---

### `M/common/security/JwtAuthenticationFilter.kt` (modify)

Keep lines 33-34 (`path == "/api/admin" || path.startsWith("/api/admin/")`) in `shouldNotFilter`: the `@Component` is servlet-registered on `/*` (Pitfall 4). Only update the stale comment at lines 31-32 that mentions `X-Admin-Token`/`AdminTokenFilter`.

---

### `M/admin/security/AdminAccessDeniedHandler.kt`

**Analog:** `ProblemDetailAuthenticationEntryPoint` (lines 10-40): `response.status`, `contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE`, writer body `{"title":"Forbidden","status":403,"detail":"..."}`; `@Component`, wired via `.exceptionHandling { it.accessDeniedHandler(...) }`.

---

### Admin property fail-fast (JWT secret >= 64 bytes, AES key == 32 bytes)

**Analog:** `M/common/security/AdminTokenGuard.kt` lines 20-30
```kotlin
@Component
class AdminTokenGuard(@Value("\${app.invite.admin-token:}") private val adminToken: String) {
    init {
        // Fixed message, never interpolated: the token must not reach logs or the startup failure
        check(adminToken.isBlank() || adminToken.length >= MIN_ADMIN_TOKEN_LENGTH) { "app.invite.admin-token must be ..." }
    }
```
Copy: `@Value` + `init { check(...) { "fixed message, never echo value" } }`. Constant-time compare idiom (line 37): `MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))`. Startup test analog: `T/common/AdminTokenGuardStartupTest.kt` (delete it; write `AdminPropertiesStartupTest` with `ApplicationContextRunner`). Add test secrets to `src/test/resources/application.yml` in the same commit (Pitfall 7).

---

### `M/common/security/RateLimitFilter.kt` (modify) and `ClientIpResolver.kt` (extract)

**Analog:** itself.
- Family enum (line 52) `AUTH, WAITLIST_JOIN, ADMIN` -> split to `ADMIN_AUTH`, `ADMIN_API`.
- Constructor (lines 43-50): `adminCapacity: Long = 5` stays as `ADMIN_AUTH`; add `adminApiCapacity: Long = 120` (`rate-limit.admin-api-capacity`). Bucket creation pattern (lines 56-58): `RateLimitBuckets(adminCapacity, Duration.ofMinutes(1), maxTrackedKeys)`.
- `bucketFamilyFor` (lines 131-139): replace line 136 with `path.startsWith("/api/admin/auth/") -> ADMIN_AUTH`, `path == "/api/admin" || path.startsWith("/api/admin/") -> ADMIN_API`, and return null first when `method == "OPTIONS"` on admin paths.
- Bucket selection `when(family)` (lines 92-96) needs the extra branch.
- Extract `resolveClientIp` (lines 152-177, uses `TrustedProxyMatcher.canonicalize`) into `ClientIpResolver` and call it from both the filter and the audit service so the throttle and the audit see the same IP. Keep the once-only WARN (`warnedUntrustedForwardedFor`) behavior.
- Tests to retarget at `/api/admin/auth/login`: `WaitlistRateLimitIntegrationTest`, `RateLimitBypassIntegrationTest`, `RateLimitTrustedProxyIntegrationTest`. `RateLimitFilterConfig` keeps its `/api/admin/*` url pattern.

---

### `M/admin/auth/AdminAuthController.kt` (controller, request-response)

**Analog:** `M/auth/controller/AuthController.kt` (not read in full; follow `InviteAdminController` shape for annotations)
```kotlin
@RestController
@RequestMapping("/api/admin/invites")
class InviteAdminController(...) {
    @PostMapping
    fun issue(@Valid @RequestBody body: IssueInviteRequest): ResponseEntity<IssueInviteResponse> { ... }
}
```
Use `@Valid @RequestBody` DTOs (`@NotBlank`, `@Size`, TOTP `@Pattern("\\d{6}")`). Map sealed `LoginResult` to 401 in the controller (Pattern 5). Errors go through `GlobalExceptionHandler`.

---

### `M/admin/auth/AdminAuthService.kt` (service, request-response)

**Analog:** `M/auth/service/AuthService.kt`

**Login shape, enumeration-safe** (lines 71-77):
```kotlin
val user = userRepository.findByEmail(request.email) ?: throw InvalidCredentialsException()
if (!passwordEncoder.matches(request.password, user.passwordHash)) throw InvalidCredentialsException()
```
Differences: on unknown email run a dummy BCrypt compare, treat >72-byte password as non-match, and do NOT throw inside a `@Transactional` that must persist failure evidence (use a sealed result or `noRollbackFor`).

**Refresh rotation + reuse** (lines 95-121):
```kotlin
@Transactional(noRollbackFor = [InvalidTokenException::class])
fun refreshToken(request: RefreshRequest): AuthResponse {
    val storedToken = refreshTokenRepository.findByToken(request.refreshToken) ?: throw InvalidTokenException()
    if (storedToken.revoked) { revokeAllUserTokens(storedToken.user); throw InvalidTokenException("Token reuse detected") }
    if (storedToken.expiresAt.isBefore(Instant.now())) throw InvalidTokenException()
    ...
```
Copy the `noRollbackFor` annotation (this is the precedent that makes the revocation persist). Admin variant looks up by SHA-256 hash, claims with atomic conditional UPDATE on `used_at IS NULL`, revokes the whole session on reuse, enforces session `expires_at` (8h cap, never extended), re-checks admin enabled.

**Atomic single-use claim pattern** (lines 133-138): `passwordResetTokenRepository.markUsed(id, Instant.now()) == 0` -> reject. Reuse for refresh claim and for the TOTP `last_used_step` UPDATE (`... WHERE id=:id AND (totp_last_used_step IS NULL OR totp_last_used_step < :step)`). Look at `M/auth/model/PasswordResetTokenRepository.kt` for the `@Modifying @Query` signature.

**Hashing** (`M/invite/service/InviteService.kt` lines 79-83):
```kotlin
private fun hashToken(rawCode: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hash = digest.digest(rawCode.toByteArray(Charsets.UTF_8))
    return HexFormat.of().formatHex(hash)
}
```

---

### `M/admin/account/Admin.kt` + `AdminRepository.kt` and `M/admin/session/*` entities

**Analog:** `M/auth/model/RefreshToken.kt` (lines 7-40)
```kotlin
@Entity @Table(name = "refresh_tokens")
class RefreshToken(
    @Id @GeneratedValue(strategy = GenerationType.UUID) var id: UUID? = null,
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "user_id", nullable = false) var user: User,
    @Column(nullable = false, unique = true) var token: String,
    @Column(name = "expires_at", nullable = false) var expiresAt: Instant,
    ...
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now()
) {
    override fun equals(other: Any?): Boolean { if (this === other) return true; if (other !is RefreshToken) return false; return id != null && id == other.id }
    override fun hashCode(): Int = javaClass.hashCode()
}
```
Copy: Kotlin class entity with nullable UUID id, `@Column(name = "snake_case")`, id-based equals / class hashCode. Store `token_hash` (not `token`). `admins` columns per RESEARCH: email unique, password_hash, role default `ADMIN`, enabled, must_change_password, failed_attempts, lock fields, totp secret (encrypted TEXT) + confirmed_at + last_used_step, recovery_request_id. The disable-last-admin check uses `SELECT id FROM admins WHERE enabled = true ORDER BY id FOR UPDATE` (Pitfall 8).

---

### `M/admin/audit/AdminAuditLog.kt` + `AdminAuditService.kt` + list

**Entity style analog:** `M/invite/model/Invite.kt` (Kotlin entity). Use `@Immutable`, `updatable = false` on all columns, `GenerationType.IDENTITY` with BIGINT, `ip`/`details` as plain `String` (VARCHAR(45)/TEXT, no inet/jsonb).

**Service:** `@Service` + `@Transactional(propagation = Propagation.MANDATORY)` on `record(...)`. Mutation facade wraps existing `InviteService.create` / `WaitlistService.convertToInvite` in one `@Transactional` method (keep those signatures). For waitlist convert the email send is already inside the tx and rollback takes the audit row with it.

**List:** `GET /api/admin/audit`: `Specification` + `JpaSpecificationExecutor`, `ORDER BY id DESC`, `id < cursor`, fetch size+1, clamp 1..200 (default 50), opaque base64url `v1:<id>` cursor. List controller shape analog: `WaitlistAdminController.list` (lines 31-39, `@RequestParam(defaultValue = ...)`). Never write raw invite codes, passwords, tokens, TOTP secrets into `reason`/`details`.

---

### `M/invite/controller/InviteAdminController.kt` and `M/waitlist/controller/WaitlistAdminController.kt` (modify)

**Before** (Invite lines 24-37; Waitlist lines 26-55): each handler takes `@RequestHeader("X-Admin-Token") token: String?` and calls `adminTokenGuard.require(token)`.

**After:** drop both the header parameter and the `AdminTokenGuard` constructor dependency and imports (lines 3, 12 / 3, 12); take `@AuthenticationPrincipal AdminPrincipal`, delegate to the audit-wrapping facade. Add required `reason` (`@NotBlank @Size(max = 1000)`) to `IssueInviteRequest`; `POST /{id}/invite` (line 47-55, no body today) gains `@Valid @RequestBody ConvertWaitlistRequest(reason)`. Keep response shapes (`IssueInviteResponse`, `ConvertWaitlistResponse`) and URLs. Keep the UUID path-variable and `status`/`limit` params of `list` unchanged.

---

### `src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql` (migration)

**Style analog:** `V23` invites migration:
```sql
CREATE TABLE invites (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code_hash         VARCHAR(64) NOT NULL UNIQUE,
    referrer_user_id  UUID REFERENCES users(id) ON DELETE SET NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_invites_referrer ON invites(referrer_user_id);
```
Conventions: UUID PK `gen_random_uuid()`, `TIMESTAMPTZ NOT NULL DEFAULT NOW()`, leading `--` comment explaining each decision, named constraints (`uq_`, `chk_`), `idx_` indexes. Single file creating `admins`, `admin_sessions`, `admin_refresh_tokens`, `admin_audit_log`; trigger SQL per RESEARCH "Audit table + trigger". Leave V27 free.

---

### `T/admin/AdminAuditMigrationTest.kt` (Flyway private DB)

**Analog:** `T/invite/InviteMigrationTest.kt` lines 35-70 (private DB `DROP/CREATE DATABASE` via `DriverManager` using `BaseIntegrationTest.postgres`, `@SpringBootTest` + `@TestPropertySource(["spring.flyway.enabled=true","spring.jpa.hibernate.ddl-auto=validate"])`, `@DynamicPropertySource` setting datasource url/user/pass and the `storage.s3.*` entries incl. `BaseIntegrationTest.minio`). Does NOT extend `BaseIntegrationTest`. Use DB name `admin_audit_migration_test`. Assert UPDATE/DELETE/TRUNCATE each throw and `pg_trigger.tgenabled` is enabled.

### `T/admin/AdminTestSupport.kt` (replaces `T/TestAdminToken.kt`)

**Analog:** `T/TestAdminToken.kt` is a single const (`TEST_ADMIN_TOKEN`) imported by six test files; replace with a helper that inserts an admin + session row and mints a token via `AdminJwtService`. Rewrite call sites in `InviteAdminEndpointIntegrationTest`, `InviteGateIntegrationTest`, `WaitlistAdminIntegrationTest`, `WaitlistConvertIntegrationTest`, `WaitlistEnumerationSafetyIntegrationTest`, `WaitlistRateLimitIntegrationTest`; delete `AdminTokenGuardStartupTest`.

---

## Shared Patterns

### Generic 401 / RFC 7807 errors
**Source:** `M/common/exception/GlobalExceptionHandler.kt` lines 53-58, 85-91; `M/common/exception/Exceptions.kt` lines 5, 43
```kotlin
@ExceptionHandler(AdminAuthException::class)
fun handleAdminAuth(ex: AdminAuthException): ProblemDetail {
    val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Not authorized")
    problem.title = "Unauthorized"; return problem
}
```
**Apply to:** all admin auth failures (unknown email, wrong password, locked, bad TOTP, bad refresh) return one identical body. Add new exceptions (e.g. 409 for last-admin/self-disable) in `Exceptions.kt` with matching handlers. `AdminAuthException` is currently used only for the token; reuse or repurpose carefully when deleting `AdminTokenGuard`.

### Hash-at-rest, constant-time compare
**Source:** `InviteService.hashToken` (lines 79-83), `AdminTokenGuard` line 37 (`MessageDigest.isEqual`). **Apply to:** refresh tokens, TOTP code comparison.

### Config via `@Value`, no `@ConfigurationProperties`
**Source:** `JwtService`, `WaitlistCorsPolicy`, `AdminTokenGuard`. **Apply to:** all `app.admin.*` keys (`jwt-secret`, `totp-encryption-key`, `allowed-origins`, `bootstrap-email/password`, recovery vars). Add to `.env.example`, `application-dev.yml`, `src/test/resources/application.yml`; remove `app.invite.admin-token` from both `application.yml` files, `docs/CONFIGURATION.md`, `docs/openapi.yaml`.

### Filters not registered as beans
**Source:** `AdminTokenFilter` KDoc lines 21-23. **Apply to:** `AdminJwtAuthenticationFilter`. (The current `FilterRegistrationBean` approach in `AdminTokenFilterConfig` lines 53-62 is deleted; admin filter lives inside the chain.)

### Failure evidence must commit
**Source:** `AuthService.refreshToken` line 95 `@Transactional(noRollbackFor = [InvalidTokenException::class])`. **Apply to:** admin login failure counters, lockout, TOTP failure, refresh-reuse revocation, FAILURE audit rows.

### Atomic conditional UPDATE for single-use claims
**Source:** `AuthService.resetPassword` lines 133-138 (`markUsed(...) == 0`). **Apply to:** refresh rotation, TOTP replay guard.

### Client IP for audit
**Source:** extracted `ClientIpResolver` (from `RateLimitFilter` lines 152-177) built on `TrustedProxyMatcher`. **Apply to:** `AdminAuditService` IP field; never read `X-Forwarded-For` directly.

## No Analog Found

| File | Role | Data Flow | Reason |
|---|---|---|---|
| `M/admin/auth/TotpService.kt` | service | transform | No OTP code in repo; use RESEARCH "TOTP (hand-rolled)" example (RFC vectors verified) |
| `M/admin/auth/TotpSecretCipher.kt` | service | transform | No encryption-at-rest code; use RESEARCH "Secret at rest" (`AesBytesEncryptor` GCM, NOT `AesGcmBytesEncryptor`) |
| `M/admin/bootstrap/AdminBootstrapRunner.kt` | service | batch/startup | No `ApplicationRunner` in repo; use RESEARCH "Idempotent bootstrap and env TOTP reset" |
| `Clock` bean + `FakeClock` test bean | config | - | No `Clock` bean in `src/main`; add one (admin config) |
| Audit keyset list with `Specification` | service | request-response | No dynamic-filter/keyset query in repo; follow RESEARCH keyset section |

## Metadata

**Analog search scope:** `src/main/kotlin/com/catspell/api/{common,auth,invite,waitlist}`, `src/test/kotlin/com/catspell/api/{invite,common}`, `src/main/resources/db/migration`
**Files read:** 13 (plus CONTEXT/RESEARCH)
**Tracked-source gate:** all analogs live under `src/` (tracked); no `.gsd/capabilities` mirrors involved.
**Pattern extraction date:** 2026-12-10
