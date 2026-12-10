# Phase 19: Admin Identity & Audit - Research

**Researched:** 2026-12-10
**Domain:** Separate admin identity (own table, key, issuer, audience), TOTP second factor, rotating sessions, append-only audit log, retirement of the shared `X-Admin-Token`, on Spring Boot 4.0.6 / Spring Security 7.1.0 / Kotlin 2.4 / JVM 17 / PostgreSQL 16
**Confidence:** HIGH for stack and integration points (read the code, ran spikes against the real jars); MEDIUM for the Postgres trigger and Spring Data query details (docs-cited, not executed: the Podman machine was unreachable, see Environment Availability)

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

**TOTP enrollment & recovery**
- **D-01:** TOTP enrolls at first login. After password success with no confirmed secret, the server generates the secret, returns an `otpauth://` URI, and the admin confirms with a first valid code. Secret is stored AES-GCM encrypted at rest (key from env). No TOTP secret in env.
- **D-02:** No recovery codes. A lost authenticator is fixed by another admin's audited "reset TOTP" action; for a sole admin, an env-triggered bootstrap reset path (planner decides the mechanism, must be idempotent and audited).
- **D-03:** Standard RFC 6238 (SHA-1, 6 digits, 30s), accept ±1 step for clock skew. Store the last-used time step per admin and reject any code at or before it (replay protection).

**Admin lifecycle management**
- **D-04:** Minimal management API under `/api/admin/admins`: create, list, disable/enable, reset another admin's TOTP, reset another admin's password. All audited with mandatory reason.
- **D-05:** Disabling takes effect on the very next request: the admin JWT filter loads the admin row (or a short, explicitly invalidated cache) and rejects disabled admins; disabling also revokes their refresh tokens.
- **D-06:** Cannot disable yourself and cannot disable the last active admin (409).
- **D-07:** New admin gets a creator-set temporary password and must change it before TOTP enrollment/session issuance (`must_change_password` flag). Self-service password change requires the current password, revokes that admin's refresh tokens, and is not reason-gated.

**Audit scope, reason & immutability**
- **D-08:** Mandatory `reason` on every admin mutation except own session/password ops (login, refresh, logout, own password change). Covers invite issue, waitlist convert, admin create/disable/enable/TOTP-reset/password-reset, and all future moderation actions. Existing invite/waitlist request bodies gain a required `reason`.
- **D-09:** `admin_audit_log` row fields: actor admin id (nullable for failed logins), attempted email for failed logins, action, target type/id, reason, outcome (SUCCESS/FAILURE), IP (via the trusted-proxy-aware resolver), user agent, TEXT `details`. Written in the same transaction as the mutation; failed-login rows are written even though the login "fails".
- **D-10:** Append-only enforced by a DB trigger rejecting UPDATE, DELETE and TRUNCATE, verified by a Testcontainers test. No REVOKE-based role split (no separate migration role locally).
- **D-11:** Audit list (ADM-13) filters: actor, action, target, outcome, date range. Newest first, keyset pagination, bounded page size.

**Lockout & login contract**
- **D-12:** Lockout: 5 failures within a 15-minute window locks the account for 30 minutes, auto-unlock. Password and TOTP failures both count. Per-account counter on top of the existing per-IP rate limit. Another admin can unlock early (audited, in the D-04 API).
- **D-13:** Two-step login: `POST /api/admin/auth/login` (email+password) returns a 5-minute signed challenge token (purpose claim, not usable as access token); `POST /api/admin/auth/totp` (challenge + code) returns the session. Forced password change and TOTP enrollment are challenge-gated states of the same flow. Unknown email and wrong password return the same error (enumeration-safe).
- **D-14:** Endpoints live under `/api/admin/auth/*` (login, totp, refresh, logout, change-password). Refresh token is returned in the JSON body (no cookie, no CSRF). Refresh rotates, tokens stored hashed, 8h absolute cap from login, reuse of a rotated token revokes the session family.
- **D-15:** Admin CORS is a config-driven allowlist (`ADMIN_ALLOWED_ORIGINS`), deny-by-default when empty, mirroring `WaitlistCorsPolicy`.
- **D-16:** First admin bootstrapped idempotently from env (email + password); created with `must_change_password` so the env password is not the long-term credential. Restart creates no duplicate.

Already locked upstream (REQUIREMENTS / STATE): migrations start at V26; single admin role (`role` column defaulting to `ADMIN`); audit `details` is TEXT not jsonb.

### Claude's Discretion
- JWT claim layout, TOTP library vs hand-rolled (spike called out in STATE), exact table/column names, challenge-token implementation, how the env-triggered sole-admin TOTP reset works, cache vs per-request DB lookup for the disabled check, keyset cursor format, exact error codes.

### Deferred Ideas (OUT OF SCOPE)
- Recovery codes for TOTP (revisit if sole-admin lockouts happen)
- Role split (moderator/admin) — already in Future Requirements
- Refresh token in httpOnly cookie — revisit when the panel origin is known
- REVOKE-based audit protection with a separate migration role
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| ADM-01 | Own table, own JWT key/iss/aud; app JWT rejected on admin routes and admin JWT on user routes | Second `@Order(1)` chain on `/api/admin/**`, `AdminJwtService` with separate key + `requireIssuer`/`requireAudience` (spike-verified, see Code Examples), route-sweep test |
| ADM-08 | First admin bootstrapped idempotently from env; admin login rate-limited and locks out | `AdminBootstrapRunner` (unique email + empty-table gate), split `RateLimitFilter` admin family, DB-backed lockout with row lock and `noRollbackFor` |
| ADM-09 | 15-min access + rotating hashed refresh, 8h absolute cap; disable effective next request | `admin_sessions` + `admin_refresh_tokens`, per-request admin/session lookup in the admin filter (no cache), family revocation on reuse |
| ADM-10 | TOTP second step, replay-protected, secret encrypted at rest | Hand-rolled RFC 6238 (RFC vectors verified), atomic conditional-UPDATE replay guard, `AesBytesEncryptor` GCM (verified) |
| ADM-11 | `X-Admin-Token` retired; invite/waitlist admin endpoints on admin JWT at same URLs | Delete `AdminTokenFilter`/`AdminTokenGuard`, migrate two controllers, rewrite 7 test files |
| ADM-12 | Every admin mutation and login writes an append-only audit row in the same transaction; mandatory reason | `AdminAuditService.record` with `Propagation.MANDATORY`, `reason` DTO validation, V26 trigger, route-sweep test |
| ADM-13 | Admin can list and filter the audit log | `GET /api/admin/audit`, keyset on monotonic `BIGINT` identity id, filters actor/action/target/outcome/date |
</phase_requirements>

## Summary

The v2.3 research (STACK/ARCHITECTURE) got the shape right: a second `@Order(1)` `SecurityFilterChain` on `/api/admin/**`, an `AdminJwtService` on JJWT with its own key/issuer/audience, a two-step login with a challenge token, sessions in the database, and a trigger-protected audit table. This research confirms those choices against the actual jars and corrects one claim: **`AesGcmBytesEncryptor` and its `withPassword(...).build()` builder do not exist in spring-security-crypto 7.1.0** (the jar contains `AesBytesEncryptor` with a `CipherAlgorithm.GCM` mode plus BouncyCastle variants). The spike below shows `AesBytesEncryptor(SecretKeySpec(raw32, "AES"), KeyGenerators.secureRandom(16), CipherAlgorithm.GCM)` round-trips, randomizes the nonce, and rejects tampering.

**TOTP: hand-roll RFC 6238, add no new third-party library.** The algorithm is about 20 lines on `javax.crypto.Mac`; a spike reproduced all six RFC 6238 SHA-1 test vectors. Everything that matters for security (replay protection, window, lockout, secret encryption) is ours regardless of library, because java-otp's README says its validation is equality only (STACK.md). The only non-JDK helper needed is Base32 encoding for the `otpauth://` URI, and `commons-codec` 1.19.0 is already on the runtime classpath (transitive via firebase-admin); declare it explicitly (BOM-managed) and use `org.apache.commons.codec.binary.Base32` (verified: `"foobar"` encodes to `MZXW6YTBOI======`).

The five things most likely to break a plan: (1) `RateLimitFilter` throttles **every** `/api/admin/**` request at 5/min/IP including authenticated reads, which makes any operator console unusable; the family must be split. (2) A login failure, lockout increment, or refresh-reuse revocation that **throws inside a `@Transactional` method rolls back its own evidence**; use `noRollbackFor` or result types. (3) Integration tests run on Hibernate `create-drop` with Flyway **disabled**, so the audit trigger exists only in a dedicated Flyway-enabled test on a private database (pattern: `WaitlistMigrationTest`). (4) The `@Component` `JwtAuthenticationFilter` is also servlet-registered on `/*`, so it must keep skipping `/api/admin/**`; the new admin filter must NOT be a bean. (5) BCrypt in Security 7.1.0 throws `IllegalArgumentException` for passwords over 72 bytes (verified), which would otherwise be a 500 on login.

**Primary recommendation:** Build `com.catspell.api.admin.*` as a self-contained package (chain config, `AdminJwtService`, filter built inside the chain, auth/TOTP/session/audit services, management controller), ship ONE migration `V26__create_admin_identity_and_audit.sql` (keeps V27 free for Phase 20's `user_sanctions` as the roadmap research expects), hand-roll TOTP, and delete `AdminToken*` in the same phase after the two operator controllers have admin-JWT tests.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Password + TOTP verification, lockout counters | API / Backend | Database | Auth logic server-side; counters live in `admins` row so they survive restarts and work across instances |
| Admin JWT issue/verify, challenge tokens | API / Backend | — | Own HMAC key held only by the backend |
| Per-request "is this admin still enabled / session live" | API / Backend (admin filter) | Database | One indexed lookup per admin request; admin traffic is tiny, so no cache |
| Per-IP throttle on admin login | API / Backend (servlet filter ahead of Security) | — | `RateLimitFilter` already runs first; admin family must be split |
| Audit immutability | Database | API / Backend | Trigger is the enforcement; service/`@Immutable` entity are belt and braces |
| Audit write atomicity | API / Backend (`@Transactional`) | Database | Same transaction as the mutation; `Propagation.MANDATORY` on the writer |
| QR code rendering for TOTP enrollment | Browser / Client | — | Server returns the `otpauth://` URI only (no QR library) |
| Admin CORS | API / Backend (admin chain) | — | Config-driven allowlist, deny by default |
| First-admin bootstrap and env TOTP reset | API / Backend (startup runner) | Database | Idempotency enforced by unique index plus state columns |
| Refresh-token storage | Database | API / Backend | SHA-256 hash only; raw value returned once |

## Project Constraints (from AGENTS.md)

No `CLAUDE.md`, `.claude/skills/`, `.agents/skills/` or `.windsurf/rules` exist in the repo. `AGENTS.md` directives that bind the plan:

- **Podman, not Docker.** Local services via `podman compose up -d`; Testcontainers uses the Podman named pipe (see `build.gradle.kts` test config). Never write `docker` commands in plans.
- Stack is Kotlin 2.4 / JVM 17, Spring Boot 4.0.6, PostgreSQL 16 + PostGIS 3.4, Flyway.
- Custom config keys (`email.*`, `app.*`, `push.*`, `storage.s3.*`) are bound via `@Value` / `@ConditionalOnProperty`, **no `@ConfigurationProperties`**, no config-processor. The new `app.admin.*` keys follow this; IDE "Unknown property" warnings are cosmetic.
- `./gradlew test` runs integration tests with Testcontainers (container runtime must be reachable).
- Global user preference (private `~/.claude/CLAUDE.md`): concise answers, parallel reads, targeted checks before full suites.

## Standard Stack

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| Spring Security | 7.1.0 (pinned in `build.gradle.kts`: `extra["spring-security.version"] = "7.1.0"`) | Second `SecurityFilterChain` via `HttpSecurity.securityMatcher(String...)` | `securityMatcher(java.lang.String...)`, `cors(Customizer)`, `addFilterBefore(Filter, Class)`, `exceptionHandling(Customizer)` all verified present in the 7.1.0 `HttpSecurity` class [VERIFIED: javap of spring-security-config-7.1.0.jar] |
| JJWT | 0.12.6 (already a dependency) | Admin access + challenge tokens | `requireIssuer`, `requireAudience`, `requireSubject`, `clockSkewSeconds` present on `JwtParserBuilder` [VERIFIED: javap of jjwt-api-0.12.6.jar]; behavior verified by spike |
| spring-security-crypto `BCryptPasswordEncoder(12)` | 7.1.0 | Admin password hashing | Same family as app users; **rejects >72-byte passwords with `IllegalArgumentException("password cannot be more than 72 bytes")`** [VERIFIED: spike run] |
| spring-security-crypto `AesBytesEncryptor` (GCM) | 7.1.0 | TOTP secret at rest | Public constructor `AesBytesEncryptor(SecretKey, BytesKeyGenerator, CipherAlgorithm)`; `CipherAlgorithm.GCM` exists [VERIFIED: javap + spike round trip] |
| `javax.crypto.Mac` HmacSHA1 | JDK 17 | RFC 6238 TOTP | 6/6 RFC 6238 SHA-1 vectors reproduced [VERIFIED: spike run] |
| Bucket4j + Caffeine `RateLimitBuckets` | 8.10.1 / BOM | Per-IP throttle (existing) | Reuse; no Redis |
| Flyway | existing | V26 | Same discipline as V1-V25 |

### Supporting
| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| `commons-codec:commons-codec` | 1.19.0, BOM-managed, **already on runtimeClasspath** (transitive via `firebase-admin:9.9.0` -> httpclient) | `Base32` encode for the `otpauth://` secret | Declare explicitly: `implementation("commons-codec:commons-codec")` [VERIFIED: `./gradlew dependencyInsight` output "commons-codec:commons-codec:1.19.0 (selected by rule)"; Base32 output verified by spike] |
| Spring Data JPA `Specification` | Boot 4.0.6 BOM | Dynamic audit filters | Avoids nullable-parameter typing problems of `(:p IS NULL OR col = :p)` on UUID in native SQL |
| `java.time.Clock` | JDK | Testable lockout windows, 8h cap, TOTP step | No `Clock` bean exists today in `src/main` (grep found none); add one |
| `tools.jackson.databind.ObjectMapper` | Jackson 3 (Boot 4) | JSON in main/test code | Tests already import `tools.jackson.databind.ObjectMapper`; JJWT's `jjwt-jackson` uses Jackson 2 internally, never mix the two in app code |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| Hand-rolled TOTP | `com.eatthepath:java-otp:1.0.0` (STACK.md) or `otp-java 2.2.0` | New dependency for ~20 lines; replay/window/lockout are ours either way. Not verified this session (registry legitimacy not checked) so they stay `[ASSUMED]` if someone reintroduces them |
| Spring `AesBytesEncryptor` GCM | Raw JDK `AES/GCM/NoPadding` | JDK version lets you bind AAD = admin id (stops ciphertext swapping between rows by a DB-write attacker). Spring's class has no AAD API. Acceptable residual risk here; JDK version is the upgrade path |
| Session table + per-request join | Stateless access token + admin-row check only | Row-only check satisfies D-05 but leaves access tokens of a TOTP-reset/password-reset/logged-out admin valid for up to 15 minutes. The session table also gives the "family" needed for D-14 reuse revocation |
| Spring Security `@EnableMultiFactorAuthentication` | — | STACK.md: factors exclude TOTP and the model is redirect/session shaped. Not used |

**Installation:**
```kotlin
// build.gradle.kts dependencies { ... }
implementation("commons-codec:commons-codec") // version managed by the Spring Boot BOM (1.19.0 resolved today)
```

**Version verification:** versions above were read from the Gradle cache / `dependencyInsight` this session (spring-security-crypto 7.1.0, spring-security-config 7.1.0, jjwt 0.12.6, commons-codec 1.19.0). No registry query was needed because nothing new is installed.

## Package Legitimacy Audit

| Package | Registry | Age | Downloads | Source Repo | Verdict | Disposition |
|---------|----------|-----|-----------|-------------|---------|-------------|
| commons-codec | Maven Central | long-established Apache project; already resolved in this build | n/a | github.com/apache/commons-codec | not run: the seam supports only `npm|pypi|crates` (`gsd-tools package-legitimacy check` printed "Usage: ... --ecosystem <npm|pypi|crates>") | Approved: NOT a new package, already in the dependency graph at 1.19.0 and BOM-managed; this change only declares it explicitly |

**Packages removed due to [SLOP] verdict:** none
**Packages flagged as suspicious [SUS]:** none
**Not adopted:** `java-otp`, `otp-java` (hand-rolled TOTP chosen; neither verified this session, so any later adoption must be gated by `checkpoint:human-verify`).

## Architecture Patterns

### System Architecture Diagram

```
                         Internet / operator panel
                                   |
                                   v
                  [RateLimitFilter  HIGHEST_PRECEDENCE]
                     families: AUTH | WAITLIST_JOIN | ADMIN_AUTH (strict, per IP)
                               | ADMIN_API (generous, per IP) ; OPTIONS exempt
                                   |
                                   v   (AdminTokenFilter deleted)
                  [Spring Security FilterChainProxy]
                     |                                   |
        securityMatcher /api/admin/**            everything else (user chain, @Order(2))
                     |                                   |
        Admin chain (@Order(1), STATELESS,        JwtAuthenticationFilter (user key)
        csrf off, admin CORS)                     /api/admin/** -> denyAll (fail closed)
                     |
   +-----------------+----------------------------------------------+
   | permitAll: /api/admin/auth/{login,totp,refresh,change-password} |
   | everything else: authenticated + ROLE_ADMIN                      |
   +-----------------+----------------------------------------------+
                     |
     AdminJwtAuthenticationFilter (constructed INSIDE chain config, not a bean)
        parse with admin key + requireIssuer + requireAudience(api)
        -> load admin + session row (one query): enabled? session live? not expired?
        -> SecurityContext = AdminPrincipal(id, email, sid)
                     |
                     v
   AdminAuthController ---> AdminAuthService ---> AdminRepository / AdminSessionRepository
        login: bcrypt (dummy compare on unknown email) -> lockout row-lock -> challenge JWT
        totp:  decrypt secret -> verify +-1 step -> atomic UPDATE last_used_step -> session
        refresh: atomic UPDATE used_at -> new refresh + access (reuse => revoke family)
                     |
   InviteAdminController / WaitlistAdminController / AdminAdminsController / AuditController
                     |
        @Transactional service method:  effect  +  AdminAuditService.record(MANDATORY)
                     |
                     v
              PostgreSQL V26: admins, admin_sessions, admin_refresh_tokens,
              admin_audit_log (+ BEFORE UPDATE/DELETE row trigger, BEFORE TRUNCATE stmt trigger)

   Startup: AdminBootstrapRunner (ApplicationRunner) -> create first admin if table empty
            + env-triggered TOTP reset (idempotent via request-id column) -> both audited
```

### Recommended Project Structure
```
src/main/kotlin/com/catspell/api/admin/
├── config/        AdminSecurityConfig (chain @Order(1)), AdminCorsPolicy, AdminProperties validation, Clock bean
├── security/      AdminJwtService, AdminJwtAuthenticationFilter (plain class), AdminPrincipal, AdminAccessDeniedHandler
├── auth/          AdminAuthController, AdminAuthService, AdminLoginRequests/Responses, TotpService, TotpSecretCipher, LockoutPolicy
├── account/       Admin (entity), AdminRepository, AdminAccountController (/api/admin/admins), AdminAccountService
├── session/       AdminSession, AdminRefreshToken, repositories, AdminSessionService
├── audit/         AdminAuditLog (entity, @Immutable), AdminAuditAction (enum), AdminAuditService, AuditController, AuditQueryService
└── bootstrap/     AdminBootstrapRunner
src/main/kotlin/com/catspell/api/common/security/ClientIpResolver.kt   # extracted from RateLimitFilter
src/main/resources/db/migration/V26__create_admin_identity_and_audit.sql
```
`admin.*` depends on `invite`/`waitlist` services (it audits calls to them); user-facing packages must never import `admin.*` (matches ARCHITECTURE.md boundary).

### Pattern 1: Second chain, admin filter built inside the config
**What:** `@Bean @Order(1) SecurityFilterChain adminChain(http)` with `securityMatcher("/api/admin/**")`; the existing chain becomes `@Order(2)` and replaces `requestMatchers("/api/admin/**").permitAll()` (SecurityConfig.kt line 41) with `denyAll()`.
**When to use:** always for this phase. **Why not a bean:** Boot registers every `Filter` bean on `/*` (the repo already hit this: see the `AdminTokenFilter` KDoc "It is deliberately not a Spring component"). Constructing `AdminJwtAuthenticationFilter(...)` inline inside the chain bean method keeps it out of the servlet container.
**Example:**
```kotlin
// Source: Spring Security 7.1.0 HttpSecurity API (verified by javap); shape follows STACK.md Section 1
@Bean @Order(1)
fun adminSecurityFilterChain(http: HttpSecurity, jwt: AdminJwtService, sessions: AdminSessionLookup,
                             entryPoint: ProblemDetailAuthenticationEntryPoint,
                             denied: AdminAccessDeniedHandler, cors: AdminCorsPolicy): SecurityFilterChain {
    http.securityMatcher("/api/admin/**")
        .csrf { it.disable() }
        .cors { it.configurationSource(cors.source()) }          // explicit source, never resolved by name
        .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
        .authorizeHttpRequests {
            it.requestMatchers(HttpMethod.POST,
                "/api/admin/auth/login", "/api/admin/auth/totp",
                "/api/admin/auth/refresh", "/api/admin/auth/change-password").permitAll()
            it.anyRequest().hasRole("ADMIN")
        }
        .addFilterBefore(AdminJwtAuthenticationFilter(jwt, sessions), UsernamePasswordAuthenticationFilter::class.java)
        .exceptionHandling { it.authenticationEntryPoint(entryPoint).accessDeniedHandler(denied) }
    return http.build()
}
```
The user chain's second chain bean needs its own explicit `corsConfigurationSource()` as today; do not expose the admin source as a bean named `corsConfigurationSource`.

### Pattern 2: Two-step login with a stateless challenge token
**What:** `login` verifies email+password and returns `{status, challengeToken, ...}`; `totp` consumes it. The challenge is a JWT signed with the **admin** key but with `aud = catspell-admin-challenge` and a `purpose` claim, 5 minutes. The access-token parser does `requireAudience("catspell-admin-api")`, so a challenge cannot be used as an access token (spike: wrong audience throws `IncorrectClaimException`).
**State machine (server re-derives state from the DB at every step, never trusts `purpose` alone):**
1. `must_change_password` -> purpose `PASSWORD_CHANGE` (response status `PASSWORD_CHANGE_REQUIRED`).
2. else no confirmed TOTP secret -> server generates a 20-byte secret, stores it encrypted as *pending*, returns `otpauthUri` and Base32 secret, purpose `TOTP_ENROLL` (status `TOTP_ENROLLMENT_REQUIRED`).
3. else purpose `TOTP` (status `TOTP_REQUIRED`).
`change-password` (pre-session, authenticated by the challenge + temporary password) returns the next challenge; after change all of that admin's sessions are revoked (D-07).
**Claims:** challenge `sub=<adminId>`, `purpose`, `iss=catspell-admin`, `aud=catspell-admin-challenge`, `exp=+5min`, `jti`. Access `sub=<adminId>`, `sid=<sessionId>`, `iss=catspell-admin`, `aud=catspell-admin-api`, `role=ADMIN`, `amr=["pwd","otp"]`, `iat`, `exp=+15min`, `jti`.

### Pattern 3: Session family + per-request lookup (no cache)
`admin_sessions(id, admin_id, created_at, expires_at = created_at + 8h, revoked_at, revoked_reason)` and `admin_refresh_tokens(id, session_id, token_hash UNIQUE, created_at, expires_at, used_at)`. The filter runs ONE query joining `admins` and `admin_sessions` by `(admin_id, sid)` and rejects (generic 401) if the admin is missing/disabled, the session is revoked or past `expires_at`. A cache would need explicit invalidation across disable/reset/logout/password-change paths for no measurable gain at operator traffic. Disable, password change, TOTP reset, password reset and logout all just set `revoked_at` on the session rows, and the next request fails immediately, not after 15 minutes.
**Refresh rotation (atomic):** `UPDATE admin_refresh_tokens SET used_at = now() WHERE token_hash = :h AND used_at IS NULL` returning rows affected. 1 row -> issue new refresh token (same `session_id`) and a new access token. 0 rows and the hash exists -> **reuse**: revoke the whole session and answer 401. Refresh token = 32 `SecureRandom` bytes, base64url; stored as SHA-256 hex (the repo's `hashToken` pattern in `InviteService`/`WaitlistService`: `MessageDigest.getInstance("SHA-256")` + `HexFormat.of().formatHex(...)`). Refresh also re-checks admin enabled and `session.expires_at` (the 8h cap is on the session, never extended).

### Pattern 4: One transaction per mutation, audit writer is `MANDATORY`
`AdminAuditService.record(...)` is `@Transactional(propagation = Propagation.MANDATORY)`: calling it outside a transaction throws, so "audit written outside the transaction" cannot compile into a working path. Every operator mutation is one `@Transactional` service method that does the effect then `record(...)`. For `WaitlistService.convertToInvite` the email send already happens inside the transaction and a delivery failure rolls the conversion back, so the audit row correctly rolls back with it. Put the audit call in an `AdminActionFacade` (or the controller-level service) wrapping the existing service calls so `InviteService.create` and `WaitlistService.convertToInvite` keep their signatures and tests.

### Pattern 5: Failure paths that must commit
Login failures, lockout counter increments, TOTP failures and refresh-reuse revocation must persist even though the HTTP answer is 401. Do **not** throw from inside the `@Transactional` method that writes them. Either return a sealed result (`LoginResult.Failed`) and let the controller map it to the 401, or annotate with `@Transactional(noRollbackFor = [AdminAuthFailedException::class])`. Existing precedent: `AuthService.refreshToken` calls `revokeAllUserTokens(...)` then throws and works only because that method is not `@Transactional` (AuthService.kt lines 96-102); copying that shape into a transactional admin method would silently lose the revocation.

### Anti-Patterns to Avoid
- **`@Component` admin filter:** double-registered on `/*` outside the chain.
- **Reusing `JwtService`, `jwt.secret`, or the `users` table:** defeats ADM-01.
- **Second `PasswordEncoder` bean:** breaks existing by-type injection in `AuthService`. Keep `BCryptPasswordEncoder(12)` as a private field of the admin auth service.
- **Throwing after writing failure evidence inside one transaction** (Pattern 5).
- **Putting secrets in audit `details`/`reason`:** the raw invite code returned by `POST /api/admin/invites`, temporary passwords, TOTP secrets, refresh tokens and challenge tokens must never be written to the audit table or logs.
- **Trusting `X-Forwarded-For` directly for the audit IP:** use the shared resolver.
- **A cache for the disabled check:** needs invalidation on five code paths; not worth it.

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Base32 encoding of the secret | Custom encoder | `org.apache.commons.codec.binary.Base32` (already on classpath) | Authenticator apps need RFC 4648 Base32; verified output; omit `=` padding for the URI (Google Key URI spec says padding "is not required and should be omitted") |
| Password hashing | Custom KDF | `BCryptPasswordEncoder(12)` | Existing family; cap input at 72 bytes first |
| JWT signing/parsing and `iss`/`aud` enforcement | Manual claim checks | JJWT `requireIssuer`/`requireAudience` | Verified to reject wrong audience, wrong key, unsigned tokens |
| Authenticated encryption of the secret | Custom cipher mode glue | `AesBytesEncryptor(..., GCM)` | IV generation + tag handled; tamper test passes |
| Constant-time comparison | `==` on codes/hashes | `MessageDigest.isEqual` | Already the repo idiom (`AdminTokenGuard`) |
| Rate buckets | New map | existing `RateLimitBuckets` | Bounded Caffeine store |
| Audit immutability | App-level discipline only | Postgres trigger | Applies to every writer including future code and psql |
| Dynamic audit filters | String-concatenated SQL | Spring Data `Specification` | Type-safe nullable filters |
| Client IP | A second parsing of `X-Forwarded-For` | Extracted `ClientIpResolver` from `RateLimitFilter.resolveClientIp` | One trusted-proxy logic, same IP in throttle and audit |

**Key insight:** the only thing worth writing by hand is TOTP itself, because the algorithm is tiny and the spike proves it against the RFC vectors; everything security-critical around it is infrastructure that already exists in the stack.

## Runtime State Inventory

> Not a rename/refactor phase in the data-migration sense, but it retires an operator secret, so the five categories were checked.

| Category | Items Found | Action Required |
|----------|-------------|------------------|
| Stored data | None — verified: `X-Admin-Token` is never stored; no table references it | None |
| Live service config | Any operator tooling/scripts/cron (outside git) that sends `X-Admin-Token` to `/api/admin/*` will start getting 401 after this phase; unknown from the repo | Tell the owner (release note / docs): switch to admin login. `[ASSUMED]` that no external automation exists |
| OS-registered state | None known in repo | None |
| Secrets/env vars | `INVITE_ADMIN_TOKEN` (`app.invite.admin-token`) becomes dead config; **new required** `ADMIN_JWT_SECRET`, `ADMIN_TOTP_ENCRYPTION_KEY`; optional `ADMIN_BOOTSTRAP_EMAIL/PASSWORD`, `ADMIN_ALLOWED_ORIGINS`, recovery vars | Remove from `application.yml`, `src/test/resources/application.yml`, `docs/CONFIGURATION.md`, `docs/openapi.yaml`; add the new vars to `.env.example` (which currently has no admin entries) and CONFIGURATION.md. Production must set the two required secrets before deploy or startup fails (intended fail-fast) |
| Build artifacts / installed packages | None | None |

## Common Pitfalls

### Pitfall 1: Admin rate-limit family counts every admin request at 5/min
**What goes wrong:** `RateLimitFilter.bucketFamilyFor` returns `BucketFamily.ADMIN` for `path == "/api/admin" || path.startsWith("/api/admin/")` (RateLimitFilter.kt line 136) with `adminCapacity: Long = 5` (line 47), any method, successes included. A console reading a queue and paging through the audit log is 429'd within seconds; CORS preflights (OPTIONS) also burn the budget.
**How to avoid:** split into `ADMIN_AUTH` (paths under `/api/admin/auth/`, strict, per IP, keep `rate-limit.admin-capacity` as the property so existing test properties keep meaning "strict admin family") and `ADMIN_API` (everything else under `/api/admin`, new `rate-limit.admin-api-capacity`, default 120, per IP), and exempt `OPTIONS` from both. Per-admin keying is not possible in this filter (it runs before authentication); per-IP generous is acceptable.
**Warning signs:** `WaitlistRateLimitIntegrationTest` (uses `rate-limit.admin-capacity=2`, `ADMIN_GUESSING_PEER`) and the two `RateLimit*IntegrationTest` classes with `rate-limit.admin-capacity=2` must be retargeted at `/api/admin/auth/login`.

### Pitfall 2: Failure evidence rolled back by the exception it triggers
See Pattern 5. Test it: wrong password N times -> `failed_attempts` increments and one FAILURE audit row per attempt exists after each 401; reuse of a rotated refresh token -> session `revoked_at` set after the 401.

### Pitfall 3: Test infrastructure does not run Flyway, so the trigger is invisible to most tests
`src/test/resources/application.yml` sets `ddl-auto: create-drop` and Flyway `enabled: false`; `BaseIntegrationTest.cleanDatabase` runs `TRUNCATE TABLE ... RESTART IDENTITY CASCADE` on every public table except `spatial_ref_sys` and `flyway_schema_history`. Consequences: (a) the audit table in normal tests is Hibernate-generated and has no trigger, so truncate between tests is fine; (b) the append-only guarantee must be proven in a Flyway-enabled class on a private database with `ddl-auto=validate`, copied from `WaitlistMigrationTest` (DROP/CREATE DATABASE, does NOT extend `BaseIntegrationTest`); (c) that class can never delete its audit rows, so it relies on the fresh private database per run. A `TRUNCATE` that cascades into the audit table via an FK from `actor_admin_id` would be blocked by the trigger on a Flyway-built database; the Hibernate-built test database is unaffected.

### Pitfall 4: `JwtAuthenticationFilter` is both in the chain and servlet-registered
It is a `@Component` `OncePerRequestFilter`, so Boot also registers it on `/*`. It currently skips `/api/admin` and `/api/admin/` (JwtAuthenticationFilter.kt lines 33-34). Keep that skip even though the admin chain no longer includes it, otherwise the servlet-registered copy will validate an admin Bearer token with the *user* key and 401 it. Update the stale comment about `X-Admin-Token`.

### Pitfall 5: BCrypt 72-byte limit throws
Spike: `BCryptPasswordEncoder(12).encode("a".repeat(73))` throws `IllegalArgumentException: password cannot be more than 72 bytes`. A login with a 100-character password must return the generic 401 (treat as non-matching, still run the dummy compare), not a 500. New/changed passwords: validate minimum 12 characters and maximum 72 **bytes** (UTF-8), not characters.

### Pitfall 6: HS512 needs a 64-byte key and fails lazily
`JwtService` signs with `Jwts.SIG.HS512` and builds its key lazily (`by lazy`), so a short secret only fails on first login. For admin: decode base64 in `init`, require `>= 64` bytes and `!= jwt.secret` bytes, fail startup with a fixed message that never echoes the value (mirror `AdminTokenGuard`'s check message style). Likewise require the TOTP encryption key to decode to exactly 32 bytes.

### Pitfall 7: Fail-fast secrets break every Spring test context
`src/test/resources/application.yml` has no `app.admin.*` block; every `@SpringBootTest` and any `ApplicationContextRunner` test importing the admin config will fail startup the moment the validation exists. Add test-only values (a base64 64-byte JWT secret and a base64 32-byte AES key, different from `jwt.secret`) to `src/test/resources/application.yml` in the same commit as the validation, and give `application-dev.yml`/`.env.example` developer values. No committed production default.

### Pitfall 8: Concurrent "disable the last active admin"
Two admins disabling each other concurrently both see the other still enabled under READ COMMITTED and leave zero active admins (D-06). Inside the disable transaction lock the active rows first: `SELECT id FROM admins WHERE enabled = true ORDER BY id FOR UPDATE`, then count. Also reject self-disable before touching the DB. Add a two-thread test.

### Pitfall 9: TOTP replay race and enrollment takeover
Check-then-set on `totp_last_used_step` lets two parallel requests with the same code both pass. Make acceptance one statement: `UPDATE admins SET totp_last_used_step = :step WHERE id = :id AND (totp_last_used_step IS NULL OR totp_last_used_step < :step)`; rows affected 0 -> replay. Enrollment risk: whoever holds the temporary password before the legitimate operator can complete password change and enroll their own authenticator. Mitigate by out-of-band delivery of the temporary password and by auditing `PASSWORD_CHANGED` / `TOTP_ENROLLED`; note it in docs rather than inventing a new factor.

### Pitfall 10: Audit contains secrets or spoofed IPs
`POST /api/admin/invites` returns the raw invite code once. The audit `details` for that action records only the invite's referrer id and a hash prefix at most, never the code. Reasons are free text from the operator; cap length (e.g. 1000) and treat as untrusted on output. IP comes from the shared `ClientIpResolver`, user agent is truncated (512).

### Pitfall 11: Admin 429 has no CORS headers
`RateLimitFilter` writes its 429 before Spring Security's CORS processing and only mirrors the waitlist policy (`addJoinCorsHeaders` is called only for `WAITLIST_JOIN`). A browser panel on another origin cannot read an admin 429 or its `Retry-After`. If the panel is cross-origin, generalize the 429 CORS mirroring to the admin families via `AdminCorsPolicy` (the operator-panel origin is still an open product question, so this can be a follow-up).

### Pitfall 12: Static `docs/openapi.yaml` still documents `X-Admin-Token`
`docs/openapi.yaml` lines 24-27, 62, 91, 138-139 describe the shared-secret scheme and an `Admin` tag. It is a hand-maintained file, not generated, so it will not fail a test when stale. Include it in the doc-update task, along with `docs/CONFIGURATION.md` lines 31, 34, 120, 131-133, 167-183, 293, 338.

### Pitfall 13: Hibernate and an append-only entity
Use `@Immutable`, `updatable = false` on all columns, `GenerationType.IDENTITY`, never `save()` an entity with an assigned id (Spring Data would `merge`: a SELECT then INSERT, and a surprise UPDATE path if fields change). Do not map `ip` as `inet` or `details` as `jsonb` through Hibernate (no existing mapping, Jackson 2 vs 3 risk); use `VARCHAR(45)` and `TEXT`.

## Code Examples

### TOTP (hand-rolled; verified against RFC 6238 SHA-1 vectors)
```kotlin
// Spike (Java, run this session) reproduced: T=59 -> 94287082, T=1111111109 -> 07081804,
// T=1111111111 -> 14050471, T=1234567890 -> 89005924, T=2000000000 -> 69279037, T=20000000000 -> 65353130
// (8-digit, key "12345678901234567890"). Production uses 6 digits.
class TotpService(private val clock: Clock) {
    fun code(secret: ByteArray, step: Long, digits: Int = 6): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret, "HmacSHA1")) }
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
        val o = h[h.size - 1].toInt() and 0xf
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
                  ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        return (bin % 10.0.pow(digits).toInt()).toString().padStart(digits, '0')
    }
    fun currentStep(): Long = clock.instant().epochSecond / 30
    /** Returns the matching step within +-1 of now, or null. Caller then does the atomic last_used_step UPDATE. */
    fun matchingStep(secret: ByteArray, submitted: String): Long? {
        if (!submitted.matches(Regex("\\d{6}"))) return null
        val now = currentStep()
        return (now - 1..now + 1).firstOrNull {
            MessageDigest.isEqual(code(secret, it).toByteArray(), submitted.toByteArray())
        }
    }
}
```
Note: RFC 6238 section 5.2 (fetched): "The verifier MUST NOT accept the second attempt of the OTP" and "at most one time step is allowed as the network delay" [CITED: rfc-editor.org/rfc/rfc6238#section-5.2]. Secret length: RFC advises keys the length of the HMAC output (20 bytes for SHA-1) [CITED: same RFC section 5.1]; use `SecureRandom` 20 bytes -> 32 Base32 characters (verified).

### otpauth URI
```kotlin
// Format [CITED: github.com/google/google-authenticator/wiki/Key-Uri-Format]: otpauth://totp/LABEL?secret=BASE32&issuer=...
// secret required, Base32, padding omitted; issuer strongly recommended; algorithm default SHA1, digits default 6, period default 30.
val b32 = Base32().encodeToString(secret).trimEnd('=')
val uri = "otpauth://totp/${enc("CatSpell Admin")}:${enc(email)}?secret=$b32&issuer=${enc("CatSpell Admin")}&algorithm=SHA1&digits=6&period=30"
```
(`enc` = `URLEncoder.encode(..., UTF_8).replace("+", "%20")`; colon between issuer and account must be unencoded or `%3A`; neither part may contain a colon.)

### Secret at rest
```kotlin
// Verified by spike: ciphertext length 53 for a 21-byte plaintext (16 IV + 21 + 16 tag), nonce randomized per call,
// a flipped last byte makes decrypt throw IllegalStateException.
val key = Base64.getDecoder().decode(encKeyB64).also { require(it.size == 32) }
val enc = AesBytesEncryptor(SecretKeySpec(key, "AES"), KeyGenerators.secureRandom(16), AesBytesEncryptor.CipherAlgorithm.GCM)
val stored: String = Base64.getEncoder().encodeToString(enc.encrypt(secret))   // TEXT column
val secret: ByteArray = enc.decrypt(Base64.getDecoder().decode(stored))
```

### Admin JWT (verified behaviors)
```kotlin
val key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(adminSecretB64))        // >= 64 bytes for HS512
fun issueAccess(adminId: UUID, sid: UUID): String = Jwts.builder()
    .subject(adminId.toString()).issuer("catspell-admin")
    .audience().add("catspell-admin-api").and()
    .claim("sid", sid.toString()).claim("role", "ADMIN").claim("amr", listOf("pwd", "otp"))
    .id(UUID.randomUUID().toString()).issuedAt(Date.from(now)).expiration(Date.from(now.plus(15, MINUTES)))
    .signWith(key, Jwts.SIG.HS512).compact()
fun parseAccess(t: String): Claims = Jwts.parser().verifyWith(key)
    .requireIssuer("catspell-admin").requireAudience("catspell-admin-api").build().parseSignedClaims(t).payload
```
Spike results (this session): valid token parses; `requireAudience("other")` -> `IncorrectClaimException`; admin token parsed with the user key -> `SignatureException`; user-style token (no iss/aud, user key) on the admin parser -> `SignatureException`; unsigned token -> `UnsupportedJwtException`. So the key split alone rejects cross-use in both directions, and `iss`/`aud` are belt and braces.

### Audit table + trigger (migration sketch; V26)
```sql
-- Syntax per PostgreSQL CREATE TRIGGER docs: "triggers may be defined to fire for TRUNCATE, though only FOR EACH STATEMENT"
-- [CITED: postgresql.org/docs/16/sql-createtrigger.html]. Not executed this session (container runtime unreachable): [ASSUMED] Flyway
-- accepts the $$ body unchanged; run it in the migration test before relying on it.
CREATE TABLE admin_audit_log (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at     TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),
    actor_admin_id  UUID         REFERENCES admins(id),
    attempted_email VARCHAR(255),
    action          VARCHAR(64)  NOT NULL,
    target_type     VARCHAR(32),
    target_id       VARCHAR(64),
    reason          TEXT,
    outcome         VARCHAR(16)  NOT NULL CHECK (outcome IN ('SUCCESS','FAILURE')),
    ip              VARCHAR(45),
    user_agent      VARCHAR(512),
    details         TEXT
);
CREATE OR REPLACE FUNCTION admin_audit_log_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'admin_audit_log is append-only';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_admin_audit_log_no_update_delete
    BEFORE UPDATE OR DELETE ON admin_audit_log
    FOR EACH ROW EXECUTE FUNCTION admin_audit_log_immutable();
CREATE TRIGGER trg_admin_audit_log_no_truncate
    BEFORE TRUNCATE ON admin_audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION admin_audit_log_immutable();
CREATE INDEX idx_admin_audit_actor  ON admin_audit_log (actor_admin_id, id DESC);
CREATE INDEX idx_admin_audit_action ON admin_audit_log (action, id DESC);
CREATE INDEX idx_admin_audit_target ON admin_audit_log (target_type, target_id, id DESC);
```
Residual (accepted by D-10): the table owner (the app's own DB user) can `ALTER TABLE ... DISABLE TRIGGER` or `DROP TRIGGER`; a superuser can use `session_replication_role = replica`. The migration test should assert the triggers are enabled via `pg_trigger.tgenabled` so a migration that disables one is caught.

### Keyset pagination for the audit list
`ORDER BY id DESC` on the monotonic identity key, `WHERE id < :cursor`, fetch `size + 1` rows to decide `nextCursor`. Cursor = base64url of the last returned id (opaque to clients; a version prefix like `v1:` leaves room to change it). Date range filters on `occurred_at`; they do not affect ordering, so the cursor stays valid. Page size: default 50, clamp to 1..200. UUID ids were rejected for ordering because `now()`-style timestamps tie within a transaction (this design uses `clock_timestamp()` and a bigint, so neither problem arises). Build filters with a `Specification` + `JpaSpecificationExecutor`; `[ASSUMED]` the cheapest page read is `findAll(spec, PageRequest.of(0, size + 1, Sort.by(DESC, "id")))` (accepts a count query), confirm the Spring Data JPA 4 API at compile time or use `NamedParameterJdbcTemplate` with dynamically appended predicates.

### Idempotent bootstrap and env TOTP reset
```kotlin
@Component
class AdminBootstrapRunner(...) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        // 1. first admin: only when both env values set AND the admins table is empty
        //    INSERT ... ON CONFLICT (email) DO NOTHING via unique index; catch DataIntegrityViolationException on a
        //    concurrent second instance; must_change_password = true; audit ADMIN_BOOTSTRAP_CREATED (actor null, reason "bootstrap from environment")
        // 2. sole-admin TOTP recovery: env ADMIN_RECOVERY_TOTP_EMAIL + ADMIN_RECOVERY_REQUEST_ID
        //    apply iff admin exists AND admins.recovery_request_id IS DISTINCT FROM requestId:
        //    clear totp secret + confirmed_at + last_used_step, revoke sessions, set recovery_request_id = requestId,
        //    audit ADMIN_TOTP_RESET_ENV (actor null, reason "env recovery", details "request_id=<id>") in the same transaction
    }
}
```
Restart-safe because the request id is stored on the admin row; to run another recovery the operator sets a new id. Anyone who can set deploy env vars already controls the database, so this adds no new trust. It never touches the password; a sole admin who forgot the *password* has no path (see Open Questions).

### Retiring `X-Admin-Token` safely (ordered steps)
1. Land admin chain + services + `AdminTestSupport` (inserts an admin + session row and mints a token via `AdminJwtService`).
2. Migrate `InviteAdminController` and `WaitlistAdminController` (drop the `X-Admin-Token` header parameter and `AdminTokenGuard` dependency; add `reason` to the bodies; `POST /api/admin/waitlist/{id}/invite` currently has no body, so it gains `ConvertWaitlistRequest(reason)`).
3. Rewrite the seven test files that reference the token: `common/AdminTokenGuardStartupTest.kt` (delete), `invite/InviteAdminEndpointIntegrationTest.kt`, `invite/InviteGateIntegrationTest.kt`, `waitlist/WaitlistAdminIntegrationTest.kt`, `waitlist/WaitlistConvertIntegrationTest.kt`, `waitlist/WaitlistEnumerationSafetyIntegrationTest.kt`, `waitlist/WaitlistRateLimitIntegrationTest.kt`, and replace `TestAdminToken.kt`.
4. Only then delete `AdminTokenFilter.kt`, `AdminTokenGuard.kt` (including `AdminTokenFilterConfig`), `AdminAuthException` usage where it only served the token, the `app.invite.admin-token` keys in both `application.yml` files, the `/api/admin/*` pattern registration that belonged to `AdminTokenFilter` (keep `RateLimitFilterConfig`'s `/api/admin/*` pattern), and the handler comments.
5. Add a regression test: sending `X-Admin-Token` with a previously valid value to every `/api/admin/**` route returns 401, and a route sweep (below).

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| `AntPathRequestMatcher`/`MvcRequestMatcher` for chain matching | String matchers or `PathPatternRequestMatcher` | Removed in Spring Security 7.0 (STACK.md) | Use `securityMatcher("/api/admin/**")` strings, as the repo does today |
| `AesGcmBytesEncryptor` builder (claimed in STACK.md) | `AesBytesEncryptor(SecretKey, BytesKeyGenerator, CipherAlgorithm.GCM)` | n/a — the builder is not in 7.1.0 | Corrects STACK.md; do not write `AesGcmBytesEncryptor.withPassword(...)` |
| Spring Security built-in MFA | Two-step endpoint pair + challenge JWT | 7.0 added MFA, but no TOTP factor | Keep the planned custom flow |

**Deprecated/outdated:** the shared `X-Admin-Token` scheme, `AdminTokenFilter`, `AdminTokenGuard` (removed by this phase).

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | The V26 SQL (function body in `$$`, row trigger on UPDATE/DELETE, statement trigger on TRUNCATE, `RAISE EXCEPTION`) is accepted by Flyway 11 + PostgreSQL 16 as written | Code Examples | Migration fails at test time; the Flyway-enabled migration test catches it immediately. Fix is syntactic |
| A2 | `TRUNCATE ... CASCADE` on `admins` also fires the audit table's BEFORE TRUNCATE trigger and is therefore rejected on a Flyway-built database | Pitfall 3 | Only affects tests that truncate a Flyway-built DB; none planned |
| A3 | No external operator automation depends on `X-Admin-Token` | Runtime State Inventory | Operators get 401s after deploy; needs a release note |
| A4 | A generous per-IP `ADMIN_API` budget (120/min default) is adequate for a moderation console; per-admin keying is not needed | Pitfall 1 | Shared-NAT office could trip it; the value is a property |
| A5 | Locked-account responses should be byte-identical to wrong-password 401s (enumeration-safe) even though that hides the lock from the operator | Pattern 2 / Open Questions | UX friction; D-13 literally covers only unknown-email vs wrong-password. Needs owner confirmation |
| A6 | Spring Data JPA 4 `findAll(spec, PageRequest(0, size+1, sort))` is the right Specification page API | Code Examples | Compile-time discovery; fallback `NamedParameterJdbcTemplate` |
| A7 | A real `INSERT` path through Hibernate `GenerationType.IDENTITY` works with `GENERATED ALWAYS AS IDENTITY` on PostgreSQL 16 | Code Examples | Use `BY DEFAULT` instead if Hibernate inserts the id explicitly (it should not) |
| A8 | Mutation attempts rejected for business reasons (409/400) need no FAILURE audit row in this phase; only auth events carry FAILURE | Audit design | If the owner wants rejected attempts audited, add `outcome=FAILURE` writes with `noRollbackFor` |
| A9 | `java-otp` / `otp-java` versions and API quoted in STACK.md are unverified here; neither is adopted | Standard Stack | None (not used) |

## Open Questions

1. **Env recovery covers TOTP only; a sole admin who forgets the password has no path.**
   - What we know: D-02 asks for a TOTP reset path only; D-04 password reset needs a second admin.
   - What's unclear: whether to extend the env recovery to a password reset.
   - Recommendation: ship TOTP-only now; if the owner wants more, the same request-id mechanism can carry `ADMIN_RECOVERY_NEW_PASSWORD`.

2. **Locked-account response shape (A5).**
   - Recommendation: identical generic 401; the audit row carries `details="locked_until=..."`. If operator UX matters more, return 429 with `Retry-After` for a locked *existing* account, accepting the enumeration signal.

3. **Operator panel origin for `ADMIN_ALLOWED_ORIGINS` (STATE.md blocker).**
   - Recommendation: ship the deny-by-default policy and the property; no value is needed to complete the phase.

4. **Should refresh and logout be audited?**
   - Recommendation: audit login success/failure/lockout, TOTP failure, logout, password change, refresh-reuse-detected; skip successful refresh (noisy). D-08 only exempts them from the *reason* requirement, not from auditing.

5. **Pre-flight on STATE.md's PROJECT.md V24-vs-V25 discrepancy.** Confirmed this session: the last migration file is `V25__add_medium_s3_key_to_photos.sql`; V26 is correct. PROJECT.md still needs the correction at transition.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 | build, spikes | ✓ | Temurin 17.0.21.1 | — |
| Gradle wrapper | build/tests | ✓ | wrapper (9.x in `~/.gradle/wrapper/dists`) | — |
| Podman CLI | Testcontainers, local services | ✓ | 5.8.10 | — |
| Podman machine / socket | Testcontainers (Postgres, MinIO) | ✗ **unreachable this session** (`podman machine list` says "Currently running" but `podman ps` fails: "dial tcp 127.0.0.1:63312: connectex: No connection could be made because the target machine actively refused it") | — | Restart the machine (`podman machine stop && podman machine start`) before any integration test; research could not execute SQL against Postgres |
| `psql` / local Postgres | — | ✗ | — | Use Testcontainers (migration test) |
| `gsd-tools package-legitimacy` for Maven | audit | ✗ (npm/pypi/crates only) | — | Dependency is pre-existing transitive, no new install |

**Missing dependencies with no fallback:** none for planning. Execution needs a working Podman machine for every integration test (the whole existing suite already depends on it).
**Missing dependencies with fallback:** n/a.

## Validation Architecture

### Test Framework
| Property | Value |
|----------|-------|
| Framework | JUnit 5 (Jupiter) via `spring-boot-starter-test`, `spring-boot-starter-webmvc-test` (`@AutoConfigureMockMvc`), `spring-security-test`, MockK 1.13.11, Testcontainers 1.20.6 (`imresamu/postgis:16-3.4-alpine`, `chainguard/minio`) |
| Config file | `src/test/resources/application.yml` (Hibernate `create-drop`, Flyway **disabled**, per-context Hikari pool 4, `rate-limit.*` at 10000) ; Flyway-enabled tests override via `@TestPropertySource(properties = ["spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"])` |
| Quick run command | `./gradlew test --tests "com.catspell.api.admin.*"` |
| Full suite command | `./gradlew test` (511 tests at v2.2 close, Podman machine must be running) |

### Phase Requirements -> Test Map
| Req ID | Behavior | Test Type | Automated Command | File Exists? |
|--------|----------|-----------|-------------------|-------------|
| ADM-10 | RFC 6238 vectors, +-1 window, 6-digit format | unit | `./gradlew test --tests "*TotpServiceTest"` | ❌ Wave 0 |
| ADM-10 | AES-GCM round trip, nonce randomized, tamper rejected, bad key length fails startup | unit | `./gradlew test --tests "*TotpSecretCipherTest"` | ❌ Wave 0 |
| ADM-10 | password alone / wrong code / replayed code / concurrent same code -> no session | integration | `./gradlew test --tests "*AdminLoginIntegrationTest"` | ❌ Wave 0 |
| ADM-10 | enrollment at first login (pending secret, confirm, then login needs code) | integration | `--tests "*AdminTotpEnrollmentIntegrationTest"` | ❌ Wave 0 |
| ADM-01 | app JWT on every admin route -> 401; admin JWT on every user route -> 401 (route sweep via `RequestMappingHandlerMapping`); challenge token not accepted as access | integration | `--tests "*AdminTokenIsolationIntegrationTest"` | ❌ Wave 0 |
| ADM-01 | admin/ user key difference + weak-key startup failure | unit (`ApplicationContextRunner`) | `--tests "*AdminPropertiesStartupTest"` | ❌ Wave 0 |
| ADM-08 | bootstrap creates exactly one admin; second run creates none; env TOTP reset applies once per request id | integration | `--tests "*AdminBootstrapIntegrationTest"` | ❌ Wave 0 |
| ADM-08 | 5 failures in 15 min lock 30 min; auto-unlock via `Clock`; TOTP failures count; unlock endpoint; locked account still gets generic 401 | integration | `--tests "*AdminLockoutIntegrationTest"` | ❌ Wave 0 |
| ADM-08 | per-IP strict admin-auth family 429; admin API family not throttled at 5; OPTIONS exempt | integration | `--tests "*AdminRateLimitIntegrationTest"` (+ retarget `RateLimitBypass`/`RateLimitTrustedProxy`/`WaitlistRateLimit` tests) | ❌ Wave 0 / ✅ retarget |
| ADM-09 | access token 15 min, refresh rotation, reuse revokes session, 8h absolute cap, disable -> next request 401, logout/password change/TOTP reset revoke | integration | `--tests "*AdminSessionIntegrationTest"` | ❌ Wave 0 |
| ADM-09 | cannot disable self / last active admin; concurrent mutual disable leaves one active | integration (two threads) | `--tests "*AdminAccountLifecycleIntegrationTest"` | ❌ Wave 0 |
| ADM-11 | invite issue + waitlist list/convert work with admin JWT at the same URLs; old header returns 401 on every route | integration | `--tests "*InviteAdminEndpointIntegrationTest" --tests "*WaitlistAdminIntegrationTest" --tests "*WaitlistConvertIntegrationTest"` | ✅ rewrite |
| ADM-12 | every login success/failure, lockout and each mutation writes exactly one audit row in the same transaction (rollback test: failing convert leaves no audit row); route sweep: every non-GET `/api/admin/**` handler has an audit assertion; missing/blank reason -> 400 and no row; no secret/canary strings in audit | integration | `--tests "*AdminAuditIntegrationTest"` | ❌ Wave 0 |
| ADM-12 | trigger rejects UPDATE, DELETE, TRUNCATE; triggers enabled; real V26 applied with `ddl-auto=validate` | integration (Flyway, private DB) | `--tests "*AdminAuditMigrationTest"` | ❌ Wave 0 |
| ADM-13 | list newest-first, each filter, combined filters, keyset next page has no overlap/gap, page size clamped, cursor tamper -> 400 | integration | `--tests "*AdminAuditListIntegrationTest"` | ❌ Wave 0 |

### Sampling Rate
- **Per task commit:** the targeted `--tests` class(es) for the files touched (unit tests under 30 s; integration classes share one Testcontainers Postgres, so the first class pays container start).
- **Per wave merge:** `./gradlew test --tests "com.catspell.api.admin.*" --tests "com.catspell.api.invite.*" --tests "com.catspell.api.waitlist.*" --tests "com.catspell.api.common.*"`
- **Phase gate:** full `./gradlew test` green before `/gsd-verify-work`.

### Wave 0 Gaps
- [ ] `src/test/kotlin/com/catspell/api/admin/AdminTestSupport.kt` — inserts an admin (+ session) and mints an admin access token; replaces `src/test/kotlin/com/catspell/api/TestAdminToken.kt` (`TEST_ADMIN_TOKEN` is imported by six test files)
- [ ] `src/test/resources/application.yml` — add `app.admin.*` test secrets (base64 64-byte JWT secret, base64 32-byte AES key) and remove `app.invite.admin-token`
- [ ] `FakeClock`/mutable `Clock` test bean for lockout, 8h cap, TOTP step
- [ ] RFC 6238 vector fixtures (unit)
- [ ] `AdminAuditMigrationTest` modeled on `WaitlistMigrationTest` (own database name, e.g. `admin_audit_migration_test`, does not extend `BaseIntegrationTest`)
- [ ] Framework install: none; add `implementation("commons-codec:commons-codec")` to `build.gradle.kts`
- [ ] `BaseIntegrationTest.cleanDatabase` already truncates every public table, so the new admin tables are cleaned automatically in the Hibernate-built test DB; no change needed (it cannot be reused for the Flyway-built migration DB)

## Security Domain

`security_enforcement` is enabled (absent from `.planning/config.json` workflow block means enabled; it is present and `true`, `security_asvs_level` is 1, `security_block_on` is `high`).

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | yes | BCrypt(12), min 12 chars, max 72 bytes, dummy compare on unknown email, TOTP second factor with replay guard, account lockout (D-12), per-IP throttle |
| V3 Session Management | yes | 15-min access JWT, rotating hashed refresh, 8h absolute cap, family revocation on reuse, per-request session check, revocation on disable/password/TOTP change |
| V4 Access Control | yes | Separate chain `securityMatcher("/api/admin/**")`, `hasRole("ADMIN")`, user chain `denyAll` on admin paths, route-sweep tests both directions |
| V5 Input Validation | yes | Jakarta Bean Validation on every DTO (`@NotBlank`, `@Size`), `reason` max length, password byte-length check, TOTP `\d{6}` |
| V6 Cryptography | yes | HMAC-SHA512 admin JWT key >= 64 bytes, AES-GCM for TOTP secret (`SecureRandom` IV), SHA-256 for refresh tokens, constant-time compares; no hand-rolled primitives beyond HOTP over JDK `Mac` |
| V7 Logging & Error Handling | yes | Append-only audit with trigger; generic 401 bodies; fixed startup messages that never echo secrets |
| V14 Configuration | yes | No committed production default for `ADMIN_JWT_SECRET` / `ADMIN_TOTP_ENCRYPTION_KEY`; fail-fast validation |

### Known Threat Patterns

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Admin/app token confusion (privilege escalation) | Elevation | Separate key + `iss`/`aud` + separate chain + both-direction tests |
| Credential stuffing / TOTP brute force (10^6 space) | Spoofing | Per-IP strict family + per-account lockout counting TOTP failures + replay guard |
| TOTP code replay | Spoofing | Atomic conditional UPDATE of `totp_last_used_step` (RFC 6238 section 5.2 MUST NOT accept a second attempt) |
| Account enumeration | Info disclosure | Same 401 for unknown email / wrong password / (recommended) locked; dummy BCrypt compare for timing; over-length password handled as non-match |
| Refresh-token theft / replay | Spoofing | Hashed at rest, rotate, reuse revokes session, 8h cap |
| Audit tampering | Tampering/Repudiation | DB trigger on UPDATE/DELETE/TRUNCATE; same-transaction writes (`MANDATORY`); app DB-user trigger bypass accepted per D-10 |
| Secret leakage via audit/logs | Info disclosure | Never record raw invite codes, passwords, tokens or TOTP secrets; canary-string test |
| Enrollment takeover with temporary password | Spoofing | Out-of-band delivery, `must_change_password`, audit of change/enroll events (documented residual) |
| XSS stealing a refresh token in the SPA | Info disclosure | Body-delivered token, no cookie/CSRF (D-14); client keeps it in memory; documented |
| Forged `X-Forwarded-For` poisoning audit IP / throttle | Spoofing | Shared trusted-proxy-aware `ClientIpResolver` |
| OpenAPI exposing admin routes | Info disclosure | Keep admin controllers out of public springdoc groups (`OpenApiConfig` groups are path-allowlists; admin paths are not in any), update static `docs/openapi.yaml` |

## Sources

### Primary (HIGH confidence)
- Repository source read this session: `AdminTokenFilter.kt`, `AdminTokenGuard.kt`, `SecurityConfig.kt`, `JwtService.kt`, `JwtAuthenticationFilter.kt`, `RateLimitFilter.kt`, `RateLimitBuckets.kt`, `RequestPaths.kt`, `WaitlistCorsPolicy.kt`, `InviteAdminController.kt`, `WaitlistAdminController.kt`, `Exceptions.kt`, `GlobalExceptionHandler.kt`, `AuthService.kt`, `RefreshToken.kt`, `InviteService.kt`, `WaitlistService.kt`, `OpenApiConfig.kt`, `application.yml`, `application-dev.yml`, `src/test/resources/application.yml`, `build.gradle.kts`, `BaseIntegrationTest.kt`, `WaitlistMigrationTest.kt`, `V2`/`V24` migrations, `docs/CONFIGURATION.md` (admin sections), `.planning/research/{STACK,SUMMARY}.md`
- Binary spikes run locally (scratchpad): `javap` of `jjwt-api-0.12.6.jar`, `spring-security-crypto-7.1.0.jar`, `spring-security-config-7.1.0.jar`; Java programs exercising JJWT parser behavior, `AesBytesEncryptor` GCM, RFC 6238 vectors, `BCryptPasswordEncoder(12)` 72-byte behavior, `commons-codec` `Base32`; `./gradlew --offline dependencyInsight --dependency commons-codec --configuration runtimeClasspath`
- RFC 6238 sections 5.1 and 5.2 [CITED: https://www.rfc-editor.org/rfc/rfc6238#section-5.2]
- Google Authenticator Key URI Format [CITED: https://github.com/google/google-authenticator/wiki/Key-Uri-Format]
- PostgreSQL 16 `CREATE TRIGGER` docs [CITED: https://www.postgresql.org/docs/16/sql-createtrigger.html] (TRUNCATE triggers statement-level only)

### Secondary (MEDIUM confidence)
- `.planning/research/ARCHITECTURE.md` / `PITFALLS.md` / `SUMMARY.md` (milestone-level design; corrected where this research disagrees: the `AesGcmBytesEncryptor` builder claim)

### Tertiary (LOW confidence)
- Spring Data JPA 4 Specification paging signature, Flyway handling of `$$` bodies, and the TRUNCATE-CASCADE trigger interaction (A1, A2, A6): not executed this session.

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH — every API named was confirmed by `javap` or a run against the actual jars; one STACK.md claim was refuted and corrected.
- Architecture: HIGH — read all integration points; the two-chain and `@Component` registration behavior follows existing in-repo experience (`AdminTokenFilter` KDoc).
- Pitfalls: HIGH for code-derived ones (rate-limit family, rollback of failure evidence, test infra, BCrypt limit); MEDIUM for Postgres trigger/TRUNCATE interplay (docs only).

**Research date:** 2026-12-10
**Valid until:** 2027-01-10 (stable stack; revisit if Spring Security or JJWT are bumped)
