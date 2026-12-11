# Stack Research

**Domain:** Admin moderation for an existing Kotlin/Spring Boot dating-app backend (v2.3, subsequent milestone)
**Researched:** 2026-12-10
**Confidence:** MEDIUM-HIGH (architecture and "no new framework" conclusions HIGH; the one new library, java-otp 1.0.0, MEDIUM because its API was not verified against source)

**Scope:** Only what v2.3 adds. Existing stack (Kotlin 2.4, Spring Boot 4.0.6, Spring Security 7.1.0 pinned, JJWT 0.12.6, Bucket4j 8.10.1 + Caffeine, AWS SDK S3, Flyway, Testcontainers) is unchanged unless stated.

**Headline:** v2.3 needs **one** new runtime dependency (`com.eatthepath:java-otp`, for TOTP) and **one** BOM-managed transitive promoted to a declared dependency (`commons-codec`, for Base32). Everything else (second `SecurityFilterChain`, separate admin JWT, audit log, lockout, rate limiting, moderation queues) is built from what is already on the classpath. Adding an auth framework here would cost more than it saves.

## Recommended Stack

### Core Technologies (existing, reused in new ways)

| Technology | Version | Purpose in v2.3 | Why Recommended |
|------------|---------|-----------------|-----------------|
| Spring Security | 7.1.0 pinned (7.1.3 is current patch; bump is optional, low risk) | Second `SecurityFilterChain` scoped to `/api/admin/**` | Official multi-chain model: chains are tried in `@Order` sequence, first `securityMatcher` match wins, unmatched requests get no protection (so keep a catch-all). Gives hard isolation of filters, entry point, session policy and authorization rules between app users and admins with zero new deps. |
| JJWT | 0.12.6 (keep; 0.13.0 exists but only adds a public constructor, no benefit) | Mint and verify admin JWTs | Already proven in `JwtService`. A second `AdminJwtService` with its own key plus `requireIssuer` / `requireAudience` / `exp` enforced by the parser gives token-class separation without introducing Nimbus. |
| BCrypt (spring-security-crypto, already on classpath) | n/a | Admin password hashing, strength 12 | Same family as the app-user encoder; stronger work factor is affordable because admin logins are rare. Argon2 would require BouncyCastle for no real gain at this scale. |
| Bucket4j + Caffeine `RateLimitBuckets` | 8.10.1 / BOM 3.2.4 | Login, MFA-verify and per-account throttles | Reuse the existing bounded per-key store (Phase 18). No Redis. |
| Flyway | existing (next migration after V25) | `admin_accounts`, `admin_refresh_tokens`, `admin_audit_log`, report/photo-review/sanction columns | Same migration discipline. Audit log immutability is enforced with a Postgres trigger, not a library. |
| Spring `ApplicationEventPublisher` + `@TransactionalEventListener(AFTER_COMMIT)` | existing | Notify the sanctioned user (email + push) after the admin action commits | Exact pattern already used by `ReportNotificationListener` / `PushNotificationListener`. Notification failure must never roll back the sanction. |

### New Dependency

| Library | Version | Purpose | Why |
|---------|---------|---------|-----|
| `com.eatthepath:java-otp` | **1.0.0** (Maven Central, published 2026-08-18; MIT; no runtime deps; Java 8+ so fine on JVM 17) | RFC 6238 TOTP generation/validation for admin MFA | Small, zero-dependency, actively released (0.4.0 to 1.0.0 in 2026). 1.0.0 adds validation helpers and requires `SecretKey` instead of `Key`. The README states it only checks equality, so replay protection, drift window and rate limiting are ours (see Pattern below). |
| `commons-codec:commons-codec` | **no version** (BOM-managed, 1.19.0 in Boot 4.0.10 BOM) | Base32 encode/decode of the TOTP secret for the `otpauth://` URI and storage | Authenticator apps require Base32. The JDK has none. Already a transitive of the AWS SDK; declare it explicitly so it is not accidental. A hand-rolled Base32 is an avoidable bug source. |

### Built from existing pieces (no new library)

| Capability | Built with | Notes |
|------------|-----------|-------|
| Separate admin identity store | `admin_accounts` table + JPA entity | Not a role on `users`. FK-free from user domain by design. |
| Admin token class separation | `AdminJwtService` (JJWT) | Own key, own `iss`, own `aud`, own lifetime. See "Admin auth design". |
| TOTP secret encryption at rest | `org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor.withPassword(key, saltHex).build()` (spring-security-crypto, already present; AEAD AES-256-GCM, PBKDF2-derived key) | The secret must be recoverable to verify codes, so hashing is not an option. Key from env, no dev default. Fallback if the builder differs: ~15 lines of JDK `AES/GCM/NoPadding`. |
| Audit log | Plain table + service call in the same transaction as the action | No Envers, no AOP magic. |
| Moderation queues | Spring Data JPA queries with keyset pagination | No Batch/Quartz; queues are plain `WHERE status = 'OPEN' ORDER BY created_at` reads. |
| Photo viewing for admins | Existing AWS SDK S3 presigner | Short-lived presigned GET URLs, same as user photo reads. |
| User notification with reason | Existing `EmailSender` + `PushProvider` seams | New templates only. |

## Admin auth design (answers the open research question)

### 1. Second SecurityFilterChain
- `@Bean @Order(1)` chain with `securityMatcher("/api/admin/**")`; the existing user chain becomes `@Order(2)` (or stays unordered, which sorts last). Keep the path under `/api/admin/**`, not `/admin/**`: `RateLimitFilter`, `JwtAuthenticationFilter.shouldNotFilter` and `AdminTokenFilter` already key on it, and the string-matcher style matches the current `requestMatchers("/...")` usage.
- Admin chain: CSRF off, `STATELESS`, `permitAll` only for `/api/admin/auth/login`, `/api/admin/auth/mfa/verify`, `/api/admin/auth/refresh`; `anyRequest().hasAnyRole("MODERATOR","ADMIN")` with finer rules per endpoint (`ADMIN`-only for creating admins, resetting MFA, ban). Reuse `ProblemDetailAuthenticationEntryPoint`; add an `AccessDeniedHandler` returning a 403 problem response.
- Remove `requestMatchers("/api/admin/**").permitAll()` from the user chain and replace with `denyAll()` so a future matcher regression fails closed instead of open.
- Optional CORS source for the admin chain via `app.admin.allowed-origins` (blank = none), mirroring `WaitlistCorsPolicy`, only if the operator panel is a separate origin.

### 2. Separate JWT issuer/audience (and key)
- Separate **signing key** is the real isolation: `admin.jwt.secret` from `ADMIN_JWT_SECRET`, base64, at least 64 bytes for HS512, **no default in `application.yml`** (the user secret has a committed dev default; do not copy that), startup fails if blank or equal to `jwt.secret`. Mirrors the shipped `INVITE_ADMIN_TOKEN` fail-fast rule.
- Claims: `iss=catspell-admin`, `aud=catspell-admin-api`, `sub=<adminId>`, `amr=["pwd","otp"]`, `role`. Parser uses `.requireIssuer(..).requireAudience(..)`. Belt-and-braces on top of the key split.
- Never a `@Component`: `AdminJwtAuthenticationFilter` must be constructed inside the admin chain config (or its servlet auto-registration disabled with a `FilterRegistrationBean` set to `enabled=false`). Boot auto-registers every `Filter` bean on `/*`; the repo already hit this with `AdminTokenFilter` (see its KDoc).
- The user `JwtAuthenticationFilter` already skips `/api/admin/**`; keep that. A user token on an admin route and an admin token on a user route both fail on signature.

### 3. Token lifetime and sessions
| Token | Lifetime | Notes |
|-------|----------|-------|
| MFA challenge (post-password, pre-TOTP) | 5 min | `aud=catspell-admin-mfa`, grants nothing except `POST /api/admin/auth/mfa/verify`. A password alone never yields an API token. |
| Access | 15 min | Short because every admin request also re-checks `admin_accounts.status` in the DB (tiny traffic, so no cache): disable takes effect on the next request. |
| Refresh | rotate on use, 8 h absolute cap | Opaque random value, stored as SHA-256 hash (reuse the hashed single-use token helper used for email tokens, not the plaintext column style of `refresh_tokens`), reuse detection revokes the family. Disabling an admin or resetting their password revokes all. |
Rationale: 15 min / 8 h aligns with common guidance of bounded sessions for privileged accounts (NIST AAL2-style 12 h cap, shortened here). This is judgement, not a verified standard citation.

### 4. MFA / TOTP: do it, do not use Spring Security's built-in MFA for it
- Spring Security 7.0+ ships `@EnableMultiFactorAuthentication` / `FactorGrantedAuthority` (verified in the 7.x reference). Its documented factors are password, one-time token, WebAuthn, X.509 and OAuth2 code, with redirect-to-login behaviour for missing factors. **No TOTP factor, and the model assumes session/browser login flows.** For a stateless JSON API it adds ceremony without removing the TOTP work. Recommendation: two-step login endpoint pair, and the factor facts live in the JWT `amr` claim.
- TOTP parameters: SHA-1, 6 digits, 30 s step (authenticator-app compatible), accept the current step plus/minus 1.
- **Replay protection is mandatory and ours**: store `totp_last_used_step` on the account; reject any step less than or equal to it.
- **Brute-force protection is mandatory**: a 6-digit code is guessable. Cap attempts per challenge token and per account (5, then `locked_until` for 15 min) in addition to the per-IP Bucket4j limit.
- Secret at rest: AES-GCM (above), key from `ADMIN_TOTP_ENC_KEY` env, no default.
- Enrollment: first login with a bootstrap password forces password change plus TOTP enrollment before any API token is issued. Return the `otpauth://` URI and the Base32 secret; the client renders the QR.
- Recovery: no recovery codes in v1. An `ADMIN` resets another admin's MFA (audited); bootstrap CLI/env path covers the last-admin-locked-out case. Fewer secrets to leak.
- Do not make MFA a flag that is off by default. Admins can ban users and read private report details; enforce it at account activation.

### 5. Account provisioning
- No public registration. First admin is created on startup from `ADMIN_BOOTSTRAP_EMAIL` / `ADMIN_BOOTSTRAP_PASSWORD` by an `ApplicationRunner` only when `admin_accounts` is empty (Flyway cannot hash). Subsequent admins are created by an `ADMIN` via an audited endpoint with `must_change_password = true`.
- Unknown-email logins still run a dummy BCrypt compare; one generic `401` for all failures (matches the enumeration-safe posture of v2.1/v2.2).
- Cap password length (BCrypt only uses the first 72 bytes) and enforce a minimum length of 12.

### 6. Rate limiting (integration change required)
- Today `RateLimitFilter` applies a strict per-IP budget (default 5/min, `rate-limit.admin-capacity`) to **every** `/api/admin/**` request. That is fine for a shared-secret curl endpoint and unusable for a moderation console doing queue reads. Split it: strict per-IP family only for `/api/admin/auth/**`; a generous per-admin-id family (for example 120/min) for the rest, keyed on the authenticated admin so a shared office NAT cannot starve the team.
- Add per-account login throttle via `RateLimitBuckets` (key = lower-cased email) plus the DB `failed_attempts` / `locked_until` columns for lockout that survives restarts and works across instances.
- `RateLimitFilter.resolveClientIp` is private. Extract it to a shared `ClientIpResolver` so the audit log records the same trusted-proxy-aware IP.

### 7. Audit log
- `admin_audit_log(id, occurred_at, admin_id NULLABLE, admin_email_snapshot, action, target_type, target_id, reason, details TEXT, ip, outcome)`. Records: login success/failure, MFA failure, lockout, account create/disable, MFA reset, report status change, photo removal, suspend, ban, unban. Store the admin email snapshot because accounts may later be deleted or disabled.
- Written by the same service method and in the **same transaction** as the action it records. An action that commits without its audit row (or vice versa) defeats the purpose. Failed-login rows are written in their own `REQUIRES_NEW` transaction so a rollback of the request does not erase them.
- Append-only: `BEFORE UPDATE OR DELETE` trigger raising an exception, plus no UPDATE/DELETE queries in the repository. Hibernate Envers solves entity-history, not "who did what and why", and is the wrong shape.
- Use typed columns plus a text `details`, not `jsonb` through Hibernate: the repo has no jsonb mapping today, and Boot 4 ships Jackson 3 while JJWT's Jackson module is Jackson 2, so JSON-mapper selection is an avoidable risk for no gain.

## Integration points the roadmap must account for

1. **Retire `X-Admin-Token`.** Migrate `InviteAdminController` and `WaitlistAdminController` to the admin JWT chain, then delete `AdminTokenFilter`, `AdminTokenGuard`, `INVITE_ADMIN_TOKEN` and the registration config. Keep the old filter live until those two controllers have JWT-authenticated tests, then remove it in the same phase. Do not ship two parallel operator boundaries.
2. **Enforcing suspend/ban on the user side is the larger stack change, not admin auth.** The user `JwtAuthenticationFilter` validates only the signature, and user access tokens last 1 h (`access-token-expiry: 3600000`). A banned user would keep working for up to an hour, and an open STOMP session indefinitely. Needed: (a) a status check on the user filter via a small Caffeine cache (30 to 60 s TTL, evicted on sanction; Caffeine is already a dependency), (b) revoke all of the user's refresh tokens on suspend/ban (the revoke-all path already exists for password reset), (c) disconnect live WebSocket sessions, (d) login/refresh reject non-active users with a distinct, reason-bearing problem response. No new libraries.
3. **Notify with reason** reuses the AFTER_COMMIT event + `EmailSender`/`PushProvider` pattern. The reason text shown to the user must be a fixed enum or admin-written text that never includes reporter identity (Phase 14 contract: reporter never exposed).
4. **Photo removal** is soft state in the database (consistent with block/unmatch evidence retention). Decide S3 handling in the phase: move to a quarantine prefix rather than hard delete, so evidence survives for appeals.
5. **Reports triage** extends the existing `reports` table (V21) with status, resolution, assigned admin and resolved-at columns. No new infrastructure.

## Installation

```kotlin
// build.gradle.kts, dependencies { ... }
implementation("com.eatthepath:java-otp:1.0.0")
implementation("commons-codec:commons-codec") // version managed by the Spring Boot BOM

// Optional hygiene (not required for v2.3): extra["spring-security.version"] = "7.1.3"
```

No test-scope additions: `spring-security-test`, Testcontainers PostgreSQL and MockK already cover it. Add admin-chain tests that assert an app-user JWT gets 401 on `/api/admin/**` and an admin JWT gets 401 on `/api/**`.

## Alternatives Considered

| Recommended | Alternative | When to Use Alternative |
|-------------|-------------|-------------------------|
| JJWT + hand-written admin filter | `spring-security-oauth2-resource-server` (`NimbusJwtDecoder` per chain) | If the project later adds OIDC/an external IdP. Per-chain `oauth2ResourceServer { jwt }` is idiomatic and gives built-in iss/aud validators and `WWW-Authenticate` errors, but it adds Nimbus and a second JWT stack next to JJWT, and its error bodies would need adapting to the existing ProblemDetail entry point. Not worth it for one issuer. |
| Stateless JWT + DB-backed refresh | Spring Session JDBC / server-side admin sessions | If the operator panel is a same-origin cookie-based web app and instant server-side logout is the priority. Brings CSRF back into scope and a new dependency; not warranted while the panel is undefined. |
| java-otp 1.0.0 | `com.github.bastiaanjansen:otp-java` 2.2.0 (updated 2026-07) | Equally reasonable if you want a builder API and built-in `otpauth://` URI generation (saves ~10 lines). Pick it if java-otp 1.0.0's API proves awkward in the spike. |
| java-otp 1.0.0 | Hand-rolled ~20-line RFC 6238 on `javax.crypto.Mac` | Acceptable if the team prefers zero dependencies; the algorithm is small, but you then own test vectors. Use the RFC 6238 vectors either way. |
| TOTP | WebAuthn/passkeys (built into Spring Security 7, needs webauthn4j) | Later, if the operator UI is browser-based and phishing resistance matters. Session/ceremony-oriented; out of scope for v2.3. |
| BCrypt 12 | Argon2id (`Argon2PasswordEncoder`) | Only if policy demands it; requires BouncyCastle. |
| Custom audit table | Hibernate Envers / Spring Data Envers | Never for this: records entity revisions, not actor/reason/outcome. |

## What NOT to Use

| Avoid | Why | Use Instead |
|-------|-----|-------------|
| `@EnableMultiFactorAuthentication` for the TOTP step | Documented factors exclude TOTP; flow is redirect/session-shaped | Two-step login endpoints + `amr` claim in the admin JWT |
| Keycloak / Spring Authorization Server / any IdP | Operational weight far exceeding a handful of operators | In-app `admin_accounts` |
| Reusing `JwtService`, `jwt.secret` or the `users` table for admins | Defeats the "separate credentials" decision; a leaked user secret would mint admin tokens | `AdminJwtService`, `ADMIN_JWT_SECRET`, `admin_accounts` |
| A role/`is_admin` column on `users` | Contradicts the locked design decision; admin compromise surface would include the whole app-user auth path | Separate table and chain |
| Registering the admin JWT filter as a `@Component` | Boot would also register it on `/*` outside the admin chain | Construct inside the chain config |
| Spring Boot Actuator `auditevents` / `AuditEventRepository` | In-memory, bounded, not durable | `admin_audit_log` table |
| ZXing / QR-code library | Server rendering a QR for a secret is more exposure, and the client can render it from the `otpauth://` URI | Return the URI; client draws the QR |
| Spring Batch / Quartz / message broker for queues | Queues are plain queries; nothing is scheduled | JPA queries with keyset pagination |
| Redis for lockout or rate limits | Not needed on a single instance; the project explicitly deferred it | `RateLimitBuckets` + DB lockout columns |
| Shared `PasswordEncoder` bean ambiguity | A second `PasswordEncoder` `@Bean` breaks existing by-type injection | Keep the admin encoder as a private field in `AdminAuthService`, or mark the existing bean `@Primary` |
| `jsonb` via Hibernate JSON mapping for audit details | No existing usage, and Jackson 3 (Boot 4) vs Jackson 2 (JJWT module) raises mapper-selection risk | Typed columns + `details TEXT` |
| Recovery codes in v1 | More secrets to store/leak for a team of a few people | Admin-performed, audited MFA reset |

## Stack Patterns by Variant

**If the operator panel is a browser SPA on another origin:**
- Add admin CORS (allow-list, no wildcard, no credentials), keep tokens in memory with refresh via a `POST` body, keep CSRF disabled.
- Because Bearer tokens are not sent automatically, CSRF is not a concern; XSS is, so no `localStorage` for the refresh token.

**If operators use curl/scripts or a CLI only:**
- Same API, no CORS. Keep TOTP; 15 min access plus refresh keeps scripts tolerable.

**If a second backend instance is added later:**
- Lockout is already in the DB. Bucket4j limits are per-instance (documented deferral); the user-status Caffeine cache then needs a short TTL rather than eviction-only. Nothing else changes.

## Version Compatibility

| Package | Compatible With | Notes |
|---------|-----------------|-------|
| `java-otp:1.0.0` | JVM 17, Kotlin 2.4 | Java 8 bytecode, no deps, automatic module name `com.eatthepath.otp`. |
| JJWT 0.12.6 (`jjwt-jackson`) | Spring Boot 4 (Jackson 3 default) | Already running in production code; jjwt-jackson uses Jackson 2 (Boot 4 still manages `jackson-2-bom` 2.21.x). Do not change, and avoid adding a second JJWT-based JSON path. |
| Spring Security 7.1.0 pin vs Boot 4.0.6 | Boot 4.0.x BOM default is 7.0.x (4.0.10 BOM lists 7.0.9) | The override is intentional and already tested. Staying on a 7.1.x patch is fine. MFA and `PathPatternRequestMatcher` are 7.0+ features. `AntPathRequestMatcher` / `MvcRequestMatcher` are removed in 7.0, so use string matchers or `PathPatternRequestMatcher.withDefaults()`. |
| Spring Boot 4.0.6 | 4.0.10 is the latest 4.0.x patch; 4.2.0 is current | Non-blocking hygiene. Patch bump is advisable but out of scope for this milestone unless a CVE requires it. |

## Sources

- Spring Security reference, "Multiple SecurityFilterChain" (`docs.spring.io/spring-security/reference/servlet/configuration/java.html`): chain ordering, first-match, unmatched requests unprotected. Fetched, official.
- Spring Security reference, MFA (`.../servlet/authentication/mfa.html`): `@EnableMultiFactorAuthentication`, `FactorGrantedAuthority`; factors listed exclude TOTP; session-oriented examples. Fetched, official. 7.0 what's new confirms MFA added and `MvcRequestMatcher`/`AntPathRequestMatcher` removed.
- Spring Security reference, cryptography (`.../features/integrations/cryptography.html`): `AesGcmBytesEncryptor` preferred (AEAD), `withPassword(password, saltHex)`. Fetched, official.
- Maven Central metadata (`repo1.maven.org`): java-otp 1.0.0 (2026-08-18), otp-java 2.2.0 (2026-07-03), jjwt 0.13.0 latest, Spring Boot 4.0.10 / 4.2.0, Spring Security 7.1.3 / 7.2.0; spring-boot-dependencies 4.0.10 POM: commons-codec 1.19.0, Caffeine 3.2.4, jackson-bom 3.1.8, spring-security 7.0.9.
- jchambers/java-otp README and releases (GitHub): zero deps, validation is equality only, 1.0.0 `SecretKey` change. Fetched; method signatures **not** verified, confirm in a spike.
- JJWT README (`jwtk/jjwt`): `require*` parser methods, `require(claim, value)`, `audience().add(..).and()` builder. `requireIssuer` / `requireAudience` named from the README's "various require* methods" plus prior API knowledge; confirm at compile time.
- Repository code read: `SecurityConfig`, `JwtService`, `JwtAuthenticationFilter`, `AdminTokenFilter`, `RateLimitBuckets`, `RateLimitFilter`, `application.yml`, `build.gradle.kts`, V2 migration.

**Source quality note:** Context7 was not available in this runtime, so documentation came from official-site fetches and Maven Central metadata. The `classify-confidence` seam rates `webfetch`/`websearch` providers LOW; the claims above rest on primary sources (official docs, repository, Maven Central) and are tagged accordingly. Treat the java-otp API shape, the `AesGcmBytesEncryptor` builder, and JJWT `requireAudience` as "verify in a spike", not as established.

---
*Stack research for: admin moderation (v2.3)*
*Researched: 2026-12-10*
