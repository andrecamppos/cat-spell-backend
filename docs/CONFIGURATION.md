<!-- generated-by: gsd-doc-writer -->
# Configuration

All configuration is managed through Spring Boot's externalized configuration. Values can be set via environment variables, `application.yml`, or Spring profiles.

## Environment Variables

Copy `.env.example` to `.env` and fill in the values:

```bash
cp .env.example .env
```

| Variable | Required | Default | Description |
|----------|----------|---------|-------------|
| `DATABASE_URL` | Yes | `jdbc:postgresql://localhost:5432/catspell` | JDBC URL for PostgreSQL + PostGIS |
| `DATABASE_USERNAME` | Yes | `catspell` | Database username |
| `DATABASE_PASSWORD` | Yes | `catspell` | Database password |
| `JWT_SECRET` | Yes | none (the `dev` profile supplies one) | Base64-encoded secret for HS512 signing (≥64 bytes) |
| `S3_ENDPOINT` | Yes | `http://localhost:9002` | S3-compatible endpoint URL |
| `S3_REGION` | Yes | `us-east-1` | S3 region |
| `S3_BUCKET` | Yes | `catspell-photos` | S3 bucket name for photos |
| `S3_QUARANTINE_BUCKET` | No | `catspell-quarantine` | Private bucket holding the objects of removed photos; must differ from `S3_BUCKET` and be non-blank, or startup fails (`storage.s3.quarantine-bucket`). See [Photo quarantine](#photo-quarantine) |
| `STORAGE_PUBLIC_BASE_URL` | No | blank | Public origin that serves the photos bucket, for example `https://cdn.example.com` or `http://localhost:9002/catspell-photos` (`storage.s3.public-base-url`). When set, photo responses (`url`, `thumbnailUrl`) carry ready-made links; when blank those fields are `null` and clients build links from `s3Key`. The bucket must be publicly readable (on R2, enable the `r2.dev` subdomain or a custom domain) |
| `S3_ACCESS_KEY` | Yes | `catspell` | S3 access key |
| `S3_SECRET_KEY` | Yes | `catspell123` | S3 secret key |
| `EMAIL_ENABLED` | No | `false` | `true` sends real email through Resend; `false` uses the no-op logging sender (`email.enabled`) |
| `RESEND_API_KEY` | When `EMAIL_ENABLED=true` | — | Resend API key. Startup fails if blank while enabled (`email.resend.api-key`) |
| `EMAIL_FROM` | When `EMAIL_ENABLED=true` | — | Sender address on a domain verified in Resend, e.g. `Cat Spell <noreply@yourdomain.com>`. Startup fails if blank while enabled (`email.from`) |
| `RESEND_TIMEOUT_MS` | No | `5000` | Connect and request timeout for each Resend call (`email.resend.timeout-ms`) |
| `RATE_LIMIT_CAPACITY` | No | `10` | Auth endpoint requests per client IP per minute (`rate-limit.capacity`) |
| `RATE_LIMIT_WAITLIST_CAPACITY` | No | `10` | `POST /api/waitlist` requests per client IP per minute (`rate-limit.waitlist-capacity`) |
| `RATE_LIMIT_ADMIN_CAPACITY` | No | `5` | Operator auth requests (`/api/admin/auth/*`, any method) per client IP per minute, successes included (`rate-limit.admin-capacity`) |
| `RATE_LIMIT_ADMIN_API_CAPACITY` | No | `120` | Every other `/api/admin` path, any method, per client IP per minute; CORS preflight (`OPTIONS`) is exempt (`rate-limit.admin-api-capacity`) |
| `RATE_LIMIT_MAX_TRACKED_KEYS` | No | `100000` | Maximum keys (client IPs, emails, reporters) held by each rate-limit bucket store (`rate-limit.max-tracked-keys`) |
| `RATE_LIMIT_TRUSTED_PROXIES` | No | `127.0.0.1,::1` | Peers allowed to set `X-Forwarded-For`: exact IPs or CIDR ranges, comma-separated. See [Rate Limiting](#rate-limiting) |
| `WAITLIST_ALLOWED_ORIGINS` | No | blank | Browser origins allowed to call `POST /api/waitlist` cross-origin, comma-separated. Blank = no CORS (server-to-server only) |
| `WAITLIST_RESEND_COOLDOWN_MINUTES` | No | `15` | A re-join of a pending waitlist entry inside this window sends no new confirmation email (`app.waitlist.resend-cooldown-minutes`) |
| `WAITLIST_PER_EMAIL_REFILL_HOURS` | No | `24` | Refill window of the per-address confirmation-email budget (3 per window by default, `app.waitlist.per-email-refill-hours`) |
| `WAITLIST_INVITE_SEND_TIMEOUT_MS` | No | `10000` | Maximum time the waitlist convert waits for the invite email to send; must be > 0 (`app.waitlist.invite-send-timeout-ms`) |
| `SANCTION_GATE_TTL_SECONDS` | No | `60` | How long a cached account-restriction lookup is trusted, in seconds (`app.sanction.gate-ttl-seconds`). See [Account Sanctions](#account-sanctions) |
| `SANCTION_GATE_MAX_SIZE` | No | `100000` | Maximum number of accounts held in the restriction cache (`app.sanction.gate-max-size`). See [Account Sanctions](#account-sanctions) |
| `PHOTO_MEDIUM_BACKFILL_ENABLED` | No | `false` | When `true`, generates the 800px card rendition for existing photos that lack one, once at startup (`app.photos.medium-backfill.enabled`). See [Photo medium rendition backfill](#photo-medium-rendition-backfill) |
| `PHOTO_QUARANTINE_SWEEP_INTERVAL_MS` | No | `300000` | Delay between runs of the sweeper that finishes interrupted photo quarantines (`app.photos.quarantine-sweep-interval-ms`). See [Photo quarantine](#photo-quarantine) |
| `PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS` | No | `30000` | Delay between refreshes of the cached `photo.review.queue.depth` gauge (`app.photos.review-queue-refresh-interval-ms`). See [Queue depth metric](#queue-depth-metric) |
| `PHOTO_REVIEW_QUEUE_REFRESH_INITIAL_DELAY_MS` | No | `5000` | Delay before the first depth refresh after startup (`app.photos.review-queue-refresh-initial-delay-ms`). See [Queue depth metric](#queue-depth-metric) |
| `REPORT_CLAIM_TTL_MINUTES` | No | `240` | Age in minutes at which a report claim becomes stale: any admin can then take the report over (`app.report.claim-ttl-minutes`). Must be greater than zero, otherwise startup fails. See [Reports triage](#reports-triage) |
| `MODERATION_APPEAL_EMAIL` | Yes | none | Support address every moderation notice tells the user to write to when contesting a decision (`app.moderation.appeal-email`). No default: startup fails when it is blank or not an email address. See [Moderation notices](#moderation-notices) |
| `ADMIN_JWT_SECRET` | Yes | none | Base64 text of at least 64 bytes that signs operator tokens (`app.admin.jwt-secret`). Must differ from `JWT_SECRET`. No default: startup fails if it is blank, weak or equal to `JWT_SECRET`. See [Generating admin secrets](#generating-admin-secrets) |
| `ADMIN_TOTP_ENCRYPTION_KEY` | Yes | none | Base64 text of exactly 32 bytes, the AES-256-GCM key that protects authenticator secrets at rest (`app.admin.totp-encryption-key`). No default: startup fails if it is blank or not 32 bytes. Losing or rotating it invalidates every enrolled authenticator |
| `ADMIN_ALLOWED_ORIGINS` | No | blank | Exact browser origins the operator panel may call `/api/admin` from, comma-separated (`app.admin.allowed-origins`). Blank denies every browser origin; a wildcard fails startup. See [CORS](#cors-for-the-operator-panel) |
| `ADMIN_BOOTSTRAP_EMAIL` | No | blank | Email of the first admin, created at startup together with `ADMIN_BOOTSTRAP_PASSWORD` (`app.admin.bootstrap-email`). See [First-admin bootstrap](#first-admin-bootstrap) |
| `ADMIN_BOOTSTRAP_PASSWORD` | No | blank | Temporary password of the first admin, 12 characters minimum and 72 bytes maximum; the admin must change it at first login (`app.admin.bootstrap-password`). Unset it after the first start |
| `ADMIN_RECOVERY_TOTP_EMAIL` | No | blank | Email of the admin whose authenticator is reset at startup, together with `ADMIN_RECOVERY_REQUEST_ID` (`app.admin.recovery-totp-email`). See [TOTP recovery](#totp-recovery) |
| `ADMIN_RECOVERY_REQUEST_ID` | No | blank | One-shot identifier of a recovery request, at most 128 characters; a reset applies once per id (`app.admin.recovery-request-id`). Allowed characters `A-Z a-z 0-9 . _ : -`. Use a new id for every recovery |

Except `JWT_SECRET`, the two admin secrets and `MODERATION_APPEAL_EMAIL`, all variables have development defaults. For production, **`DATABASE_PASSWORD`**, **`S3_ACCESS_KEY`**, and **`S3_SECRET_KEY`** must be overridden with secure values, and **`JWT_SECRET`**, **`ADMIN_JWT_SECRET`**, **`ADMIN_TOTP_ENCRYPTION_KEY`** and **`MODERATION_APPEAL_EMAIL`** must be set: they have no default and the application does not start without them.

### Generating a JWT Secret

```bash
openssl rand -base64 64
```

Set the result as the `JWT_SECRET` environment variable.

### Generating admin secrets

```bash
openssl rand -base64 64   # ADMIN_JWT_SECRET
openssl rand -base64 32   # ADMIN_TOTP_ENCRYPTION_KEY
```

Generate each value separately and keep it in your secret store. The admin signing secret must differ from `JWT_SECRET`, otherwise a user token could be mistaken for an operator token; startup fails when they are equal. Never reuse a value from an example or from the local `.env.example`.

## Application Configuration (`application.yml`)

### Database

```yaml
spring:
  datasource:
    url: ${DATABASE_URL:jdbc:postgresql://localhost:5432/catspell}
    username: ${DATABASE_USERNAME:catspell}
    password: ${DATABASE_PASSWORD:catspell}
    driver-class-name: org.postgresql.Driver
  jpa:
    hibernate:
      ddl-auto: validate
    open-in-view: false
  flyway:
    enabled: true
```

- **`ddl-auto: validate`** — Hibernate validates the schema against entities but does not modify it. All schema changes go through Flyway migrations.
- **`open-in-view: false`** — Disables the Open Session in View anti-pattern.

### Email

```yaml
email:
  enabled: ${EMAIL_ENABLED:false}
  from: ${EMAIL_FROM:}
  resend:
    api-key: ${RESEND_API_KEY:}
    timeout-ms: ${RESEND_TIMEOUT_MS:5000}
```

- **Sender selection.** `email.enabled=false` (default) activates `LoggingEmailSender`, which logs a masked recipient and subject and sends nothing. `true` activates `ResendEmailSender`, which posts to the Resend HTTP API.
- **Prerequisites.** Verify your sending domain in Resend (SPF/DKIM DNS records), create an API key, and set `EMAIL_FROM` to an address on that domain. The app fails at startup if `RESEND_API_KEY` or `EMAIL_FROM` is blank while enabled.
- **Failure handling.** A non-2xx response, timeout or network error returns an error result instead of throwing. Logs record only the HTTP status or exception type, never the address or body.
- **Bounded I/O.** Connect and request timeouts both use `RESEND_TIMEOUT_MS`, which satisfies the waitlist convert's requirement that a provider can't hang past `WAITLIST_INVITE_SEND_TIMEOUT_MS`. Keep it below that value.

### JWT

```yaml
jwt:
  secret: ${JWT_SECRET:}            # no default outside the dev profile; startup fails when unset or weak
  access-token-expiry: 3600000      # 1 hour in milliseconds
  refresh-token-expiry-days: 30     # 30 days
```

A base64-encoded development default is provided in `application.yml`. **Never use it in production** — see [Generating a JWT Secret](#generating-a-jwt-secret).

### S3 / MinIO Storage

```yaml
storage:
  s3:
    endpoint: ${S3_ENDPOINT:http://localhost:9002}
    region: ${S3_REGION:us-east-1}
    bucket: ${S3_BUCKET:catspell-photos}
    quarantine-bucket: ${S3_QUARANTINE_BUCKET:catspell-quarantine}
    access-key: ${S3_ACCESS_KEY:catspell}
    secret-key: ${S3_SECRET_KEY:catspell123}
```

For local development, MinIO runs on port 9002 (API, mapped from container port 9000) and 9001 (console). See `docker-compose.yml` for the port mapping.

### Rate Limiting

```yaml
rate-limit:
  capacity: ${RATE_LIMIT_CAPACITY:10}   # auth endpoints: requests per client IP per minute
  waitlist-capacity: ${RATE_LIMIT_WAITLIST_CAPACITY:10}   # POST /api/waitlist: requests per client IP per minute
  admin-capacity: ${RATE_LIMIT_ADMIN_CAPACITY:5}   # /api/admin/auth/* only (login, TOTP), any method: per client IP per minute
  admin-api-capacity: ${RATE_LIMIT_ADMIN_API_CAPACITY:120}   # every other /api/admin path: per client IP per minute
  max-tracked-keys: ${RATE_LIMIT_MAX_TRACKED_KEYS:100000}   # max keys held per bucket store; idle keys expire after one window
  trusted-proxies: "${RATE_LIMIT_TRUSTED_PROXIES:127.0.0.1,::1}"   # peers allowed to set X-Forwarded-For: exact IPs or CIDR, comma-separated (see docs/CONFIGURATION.md)
```

**What is throttled.** Each client IP has a separate bucket in each of four families. Every bucket refills over a one-minute window.

| Family | Requests | Capacity per client IP per minute |
|--------|----------|-----------------------------------|
| Auth | `/api/auth/register`, `/login`, `/refresh`, `/forgot-password`, `/resend-verification`, `/change-email` | `rate-limit.capacity` (10) |
| Waitlist join | `POST /api/waitlist` only | `rate-limit.waitlist-capacity` (10) |
| Operator auth | `/api/admin/auth/*`, any method, successful requests included | `rate-limit.admin-capacity` (5) |
| Operator API | Every other `/api/admin` path, any method, successful requests included | `rate-limit.admin-api-capacity` (120) |

The families don't share budget, so landing-page joins can't spend a shared IP's login budget and logins can't spend the join budget. `GET /api/waitlist/confirm` links and CORS preflight requests to the join are never throttled. The operator families run before sign-in is evaluated, so guesses at passwords and codes are throttled per client IP before the per-account lockout (see [Lockout and password policy](#lockout-and-password-policy)) applies. CORS preflight requests to `/api/admin` are never throttled. The client IP used for throttling is the same IP stored in audit rows.

A throttled request gets `429 Too Many Requests` with a `Retry-After` header and the `X-RateLimit-Remaining` / `X-RateLimit-Reset` headers.

**Bounded memory.** Each bucket store holds at most `rate-limit.max-tracked-keys` keys (default 100000). A key that sees no traffic for one window expires; by then its bucket would have refilled anyway. The same bound applies to the per-email and per-reporter throttles in the auth, waitlist and report services. Buckets live in memory, so limits are per application instance: N instances allow up to N times the configured rate.

**Path matching.** Requests are matched on the container-normalized path, the same path the servlet mapping and the handler see. Percent-encoding is decoded, `;` path parameters are removed, and `/./`, `/../` and `//` segments are resolved. Spellings such as `/api/%77aitlist`, `/api/auth/./login` or `/api/auth/login;x=1` count against the canonical path's bucket.

**Client IP resolution.**

- If the directly connecting peer is not a trusted proxy, the bucket is keyed on its own socket address. Any `X-Forwarded-For` header it sends is ignored.
- If the peer is a trusted proxy, the key is the rightmost `X-Forwarded-For` hop that is not itself a trusted proxy. Hops are read across all `X-Forwarded-For` header lines in arrival order. If every hop is trusted, or there is none, the peer address is used.
- Each hop is canonicalized before both the trust check and key selection. `ip:port`, `[v6]` and `[v6]:port` are reduced to the address, and the address is re-rendered from its parsed bytes, so `::1` and `0:0:0:0:0:0:0:1` share a key, and the IPv4-mapped form `::ffff:10.0.0.1` matches `10.0.0.1`. A client therefore can't get a fresh bucket by rotating ports, and a trusted proxy written with a port is still recognized.
- A bare IPv6 address followed by a port without brackets (`2001:db8::1:80`) is ambiguous and is read as an address, never as address plus port.
- If a hop is still not an IP literal after canonicalization (for example `unknown` or a hostname), the request falls back to the peer's own bucket. Hop text is never resolved through DNS.

**`RATE_LIMIT_TRUSTED_PROXIES`** takes a comma-separated list of exact IPv4/IPv6 addresses or CIDR ranges, for example `127.0.0.1,::1,10.0.0.0/8`. Addresses are compared by value, so `::1` also matches `0:0:0:0:0:0:0:1`. A range never matches an address of the other family. An invalid entry fails startup. An empty value trusts no peer.

**Misconfiguration warning.** The first time a peer that is not a trusted proxy sends `X-Forwarded-For`, the application logs one WARN naming that peer, `rate-limit.trusted-proxies` and `RATE_LIMIT_TRUSTED_PROXIES`. It is logged once per application instance, and the header value is never logged. If you see it in production, your reverse proxy's address is probably missing from the list, and every client behind that proxy is sharing one bucket.

**Cross-origin 429 on the join.** A throttled `POST /api/waitlist` from an origin listed in `WAITLIST_ALLOWED_ORIGINS` gets `Access-Control-Allow-Origin` (the request's origin) and `Access-Control-Expose-Headers: Retry-After, X-RateLimit-Remaining, X-RateLimit-Reset`, so a browser landing page can read the 429 and its `Retry-After`. The response always carries `Vary: Origin`. Other origins get the 429 with no CORS grant. Credentials and wildcards are never allowed.

**Deployment.**

- Set the value to the address or range your reverse proxy connects from. Proxies that append to the header (nginx `$proxy_add_x_forwarded_for`, AWS ALB) and proxies that overwrite it both work.
- If the proxy's address is not listed, every client behind it shares one bucket, and the WARN above is logged.
- **Server-to-server landing page:** if the landing server calls `POST /api/waitlist` itself, list the landing server's address in `RATE_LIMIT_TRUSTED_PROXIES` and have it forward the visitor IP in `X-Forwarded-For`. Otherwise every join shares the landing server's single bucket, and 10 joins a minute throttle everyone.

**Unsupported shapes.**

- A trusted peer that relays a client-supplied `X-Forwarded-For` unchanged lets the client choose its own key.

### Account Sanctions

A sanctioned account (a timed suspension or a permanent ban) is refused on every authenticated request, hidden from other users and cut off from push and chat. The client-facing contract is in [API.md](API.md#account-restrictions-403). Operators configure only the lookup cache:

```yaml
app:
  sanction:
    gate-ttl-seconds: ${SANCTION_GATE_TTL_SECONDS:60}   # how long a cached lookup is trusted
    gate-max-size: ${SANCTION_GATE_MAX_SIZE:100000}   # maximum cached accounts
```

- **What the gate caches.** Every authenticated request asks whether the account is restricted, so the answer is cached per account for `SANCTION_GATE_TTL_SECONDS` (default 60) and the cache holds at most `SANCTION_GATE_MAX_SIZE` accounts (default 100000). The cache stores the outcome of the lookup, including "not restricted".
- **Immediate on the committing instance.** When a sanction is applied or lifted, the instance that committed the change evicts that account's entry synchronously after the commit, so the next request on that instance already sees the new state.
- **Single instance.** Other instances only learn of the change when their cached entry expires, so the worst case there is the TTL, 60 seconds by default. Production runs a single instance today (assumption A11), so the TTL is a backstop rather than a delay anyone observes. Lower `SANCTION_GATE_TTL_SECONDS` before running more than one instance if a shorter window matters.
- **Expiry is evaluated at read time.** A suspension has an end timestamp that is compared with the clock on every read. There is no scheduled job; when the end passes, the account works again with no operator action and no restart.
- **Bans and the denylist.** A ban records the normalized email address on a hashed denylist (SHA-256 of the normalized address, never the address itself). The denylist row survives deletion of the account, so a banned person cannot register again, under any spelling of the address, by deleting the account first. Each ban owns its own denylist row, so lifting a ban releases only the mailboxes that ban recorded; two accounts whose addresses normalize to the same mailbox keep it denied until the last of their bans is lifted. The denylist applies to registration and to email change (both requesting and confirming), so a banned mailbox cannot be attached to another account.
- **One open ban per account.** An account has at most one open ban, enforced by a partial unique index in the database and by serializing concurrent ban calls on the account row. Banning an already banned account returns the existing ban and does not write, revoke tokens, end matches, record the mailbox or notify a second time, even when two calls race.
- **Device tokens are kept.** A sanction never deletes or changes push device tokens. Message and match pushes involving a sanctioned account are suppressed instead, so the tokens remain available when the sanction ends.
- **Who applies sanctions.** Operators suspend (1 to 365 days), ban and lift through `/api/admin/users/{id}/suspend`, `/api/admin/users/{id}/ban` and `/api/admin/users/{id}/lift`, each with a mandatory reason of at most 1000 characters and each audited in the same transaction. A repeat ban of an already banned account and a lift with nothing open change nothing and write no audit row; suspending a banned account is refused with `409` `USER_ALREADY_BANNED`; a second suspension of a suspended account stacks as another open suspension. A lift lifts every open sanction of the account at once.
- **No user logout route.** No user logout endpoint exists today, so no path is exempt from the restriction and the device-unregister route is gated too (D-01). The exemption list is the named constant `SANCTION_EXEMPT_PATH_PREFIXES`, which is empty; it is the single place to change if a logout route is added.

### Photo removal

- **Route.** Operators remove a photo through `POST /api/admin/photos/{type}/{photoId}/remove`, where `type` is `user` or `cat` (lowercase, case-sensitive), with a mandatory reason code and a reason of at most 1000 characters. The call is audited as `PHOTO_REMOVED` in the same transaction.
- **Soft removal.** The photo row stays with status `REMOVED` and keeps who removed it, when and why; nothing is deleted. The stored objects are queued for quarantine (`quarantine_state` `PENDING`) and moved after the request commits.
- **Positions are not renumbered.** The other photos of the gallery keep their stored display positions, so removing the middle photo of three leaves positions 0 and 2.
- **Only ACTIVE photos.** A photo that is not active (an upload still `PENDING`) is refused with `409` `PHOTO_NOT_ACTIVE`. Removing a photo that is already removed changes nothing and writes no audit row.
- **The owner is notified.** The photo's owner (for a cat photo, the cat's owner) receives a notice after commit, including when the account is suspended or banned.

### Photo quarantine

```yaml
storage:
  s3:
    quarantine-bucket: ${S3_QUARANTINE_BUCKET:catspell-quarantine}
app:
  photos:
    quarantine-sweep-interval-ms: ${PHOTO_QUARANTINE_SWEEP_INTERVAL_MS:300000}
```

A removed photo must stop being reachable through its public URL while the evidence is kept. The quarantine moves the photo's objects (original, thumbnail and medium rendition, every key the row has) into a separate private bucket.

- **What happens on removal.** The request soft-removes the photo and audits it (see [Photo removal](#photo-removal)). After that transaction commits, a background task copies every key into the quarantine bucket under the same key, deletes the public keys only after all copies succeeded, and finally sets `quarantine_state` to `DONE`. The request thread never touches storage, and a storage outage never fails the removal. The row and its key columns stay in the database.
- **The bucket must stay private.** The application creates the quarantine bucket at startup with a plain create request: it never sets a bucket policy or an ACL on it. Keep Block Public Access (or the equivalent of your storage) enabled for this bucket and use storage credentials that are not shared with any client application. The name must differ from `S3_BUCKET`; a blank value, or the same name, stops startup. Quarantined objects are never served, presigned or listed by any endpoint.
- **The sweeper.** Every `PHOTO_QUARANTINE_SWEEP_INTERVAL_MS` (default 5 minutes) a scheduled job retries rows still `PENDING` that were removed more than 120 seconds ago, in batches of 50 per photo type (user and cat), oldest removal first. It completes partial states (some keys already copied, or already deleted), is idempotent and safe on several instances, and logs the photo type and id only, never a storage key, a reason or an exception message. A key that exists in neither bucket (data lost earlier) is logged by photo id and the row still finishes `DONE`, because leaving it `PENDING` would retry forever and preserve nothing.
- **Finding stuck rows.** `SELECT id, removed_at FROM user_photos WHERE quarantine_state = 'PENDING' ORDER BY removed_at` (and the same on `cat_photos`). A row older than the grace period that stays `PENDING` means the quarantine bucket is missing or unreachable, or the credentials lack permission: the public objects are still in place and nothing was lost. Fix the storage problem; the next sweep finishes the row. Rows that keep failing are retried first on every run, so resolve them promptly. There is no health check for the quarantine bucket; repeated `Photo quarantine retry failed` warnings are the signal.
- **Deleting a cat profile.** Deleting a cat removes all its photo rows and public objects. REMOVED photos of that cat still `PENDING` are quarantined first. If any of them cannot be quarantined (for example storage is down) the deletion is rejected with 409 and nothing is deleted, so the evidence is never lost with the cascade; retry once storage is back.
- **Open decision for the owner (not decided in this phase).** Quarantined originals are kept indefinitely and are readable only with the application's storage credentials. There is no retention period, no purge job, and no legal-hold or illegal-content (for example child-safety) reporting procedure. The retention and reporting policy must be decided before launch.

### Photo review queue

- **What the queue is.** Every photo whose upload is confirmed (status `ACTIVE`) enters the review state `PENDING_REVIEW` and stays visible to everyone meanwhile; review never hides a photo. Photos that existed when migration V31 ran start `APPROVED`, so the queue begins empty and only photos uploaded afterwards appear. An upload that was never confirmed (`PENDING`) and a removed photo are never queued.
- **Route.** Operators list it through `GET /api/admin/photos/review-queue` with the optional query parameters `photoType` (`user` or `cat`, lowercase, case-sensitive), `limit` (default 50, clamped to 1 to 200) and `cursor` (the opaque `nextCursor` of the previous page). User and cat photos come in one list. An unknown `photoType`, a malformed `cursor` or a non-numeric `limit` is `400` with a fixed message that never repeats the input. An empty queue, or a page after the last row, is `200` with an empty `items` and a null `nextCursor`. Reading is not audited.
- **Order.** Photos with open reports come first: the count of photo reports in status `OPEN` or `IN_REVIEW`, highest first (`RESOLVED` reports are not counted). Among equal counts the oldest photo comes first, then photo type, then photo id, so unreported photos are a plain oldest-first queue and the order is total and stable across pages. The open count is live: a report resolved between two page requests can move a row, which may then be seen late or skipped.
- **Row content.** Each row carries the photo type, the photo id, the owner (`userId` and `displayName`, null when the owner has no profile), the cat (`catId` and `name`, only for a cat photo), the rendition storage keys `s3Key`, `thumbnailS3Key` and `mediumS3Key`, `uploadedAt` and `openReportCount`. The keys are the same values the other photo responses return, not absolute URLs: the admin panel resolves them against the public photo bucket, and no public base URL setting exists. `uploadedAt` is the row creation time, which is the presign time and can precede the confirm by up to `app.photos.pending-expiry-minutes`. A row never says who reported the photo.
- **Approval.** An operator takes a reviewed photo out of the queue with `POST /api/admin/photos/{type}/{photoId}/approve`, where `type` is `user` or `cat` (lowercase, case-sensitive). The body and its `reason` are optional (free text of at most 1000 characters, blank counts as absent); an applied approval is audited as `PHOTO_APPROVED` in the same transaction. The photo stays `ACTIVE` and visible and records the reviewing admin and time. Approving is idempotent: a photo that is already approved answers `200` with `applied` false and writes no audit row. A removed photo is refused with `409` `PHOTO_REMOVED` and a photo that is not active with `409` `PHOTO_NOT_ACTIVE`. Approval does not notify the owner (it is not a sanction), and it never resolves or changes a report; an admin resolves reports separately, with outcome `PHOTO_REMOVED` or `NO_ACTION`, through the report triage routes. The `PHOTO_APPROVED` action is documented in the audit action table.
- **Removal.** A queued photo is removed with the existing `POST /api/admin/photos/{type}/{photoId}/remove` route (see [Photo removal](#photo-removal)); there is no queue-scoped removal route. The photo leaves the queue because it is no longer `ACTIVE`. Removing a photo, or approving it later, never resolves its reports: an admin resolves them with outcome `PHOTO_REMOVED` or `NO_ACTION` through the report triage routes.

#### Queue depth metric

```yaml
app:
  photos:
    review-queue-refresh-interval-ms: ${PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS:30000}
    review-queue-refresh-initial-delay-ms: ${PHOTO_REVIEW_QUEUE_REFRESH_INITIAL_DELAY_MS:5000}
```

- **The gauge.** `photo.review.queue.depth` reports how many photos wait in the review queue, as four series tagged `type` (`user` or `cat`) and `reported` (`true` when the photo has at least one photo report in status `OPEN` or `IN_REVIEW`, counted once per photo however many reports it has). The four values always sum to the number of rows the review-queue route lists. No other tag exists: no photo, user or reporter identifier is ever a label.
- **Cached, never per scrape.** One grouped query, run by a scheduled job every `PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS` (default 30 seconds), fills the four values; reading the gauge or the metrics endpoint never queries the database. The values therefore lag by up to one interval, and they read 0 until the first refresh, `PHOTO_REVIEW_QUEUE_REFRESH_INITIAL_DELAY_MS` (default 5 seconds) after startup. A failed refresh keeps the previous values and logs one fixed line (`Photo review queue depth refresh failed`) without the exception text; repeated lines mean the numbers are going stale.
- **Reading it.** Only operators can read it, through the admin-secured metrics endpoint: `GET /actuator/metrics/photo.review.queue.depth` with an admin bearer token, optionally narrowed with `?tag=type:cat&tag=reported:true`. Anonymous callers and end-user tokens get `401`. No external metrics exporter or extra dependency is involved.
- **Several instances.** Every instance runs its own refresh job against the same database and reports the same numbers (within one interval). Read one instance, or take the maximum across instances, never the sum.

### Moderation notices

When an admin warns a user, suspends them, bans them or removes one of their photos, the user is told. Lifting a sanction sends no notice.

```yaml
app:
  moderation:
    appeal-email: ${MODERATION_APPEAL_EMAIL:}   # no default; startup fails when blank or not an email address
```

- **Channels.** The user receives an email at their account address and a push notification on every active device. A suspended or banned user still receives the push; match and message pushes to them stay suppressed.
- **Content.** The email states the action, the reason label, the admin's free-text reason and a reference id, and asks the user to write to `MODERATION_APPEAL_EMAIL` quoting it. The push carries only the reason label and the appeal address, never the free text, because it can show on a lock screen. The reporter is never named and no notice mentions a report.
- **Delivery.** Notices are sent asynchronously after the action commits. Delivery is best effort with no retry and no outbox: a failed email or push is lost and logged by notice kind only, and never rolls back or fails the action. One channel failing does not skip the other.
- **Appeal address.** There is no appeal form or link in this release; the address is the only way to contest a decision. Set it to a mailbox someone reads.

### Reports triage

Reports (about a person or about one photo) form a queue that admins work through `/api/admin/reports`. Every mutation needs a reason, is attributed to the signed-in admin and writes one audit row in the same transaction; a refused call writes none.

```yaml
app:
  report:
    claim-ttl-minutes: ${REPORT_CLAIM_TTL_MINUTES:240}   # must be greater than zero
```

- **Statuses.** A report is `OPEN`, `IN_REVIEW` or `RESOLVED`; there is no fourth status. Every report that existed before migration V30 reads `OPEN`. Dismissing is an outcome, not a status: a dismissed report is `RESOLVED` with outcome `DISMISSED`.
- **Queue.** `GET /api/admin/reports/groups` lists one row per reported user, ordered by open-report count (highest first), then by the oldest open report, then by user id, and pages with an opaque keyset `nextCursor` (`limit` 1 to 200, default 50, clamped). The `status` filter keeps the groups holding at least one report in that status; every count in a returned row still covers all of the user's reports. `GET /api/admin/reports/groups/{reportedUserId}` lists that user's reports newest first, where `status` filters the individual reports. An unknown `status` or a bad cursor is 400. Reading is not audited.
- **Claim, release, takeover.** `POST /{id}/claim` moves an OPEN report to IN_REVIEW; of two concurrent claims exactly one wins and the other gets 409 `REPORT_NOT_OPEN`. The claiming admin can return it with `/release` (another admin's attempt is 409 `REPORT_NOT_CLAIMED_BY_YOU`). A claim at least `app.report.claim-ttl-minutes` old (default 240, so exactly four hours counts) can be taken over by any admin with `/takeover`; a younger claim is 409 `REPORT_CLAIM_NOT_STALE`, a report that is not IN_REVIEW is 409 `REPORT_NOT_IN_REVIEW`. The holder of a stale claim may take over its own claim, which only refreshes the claim time. A TTL of zero or less stops the application at startup, because every claim would be stealable at once. Audited as `REPORT_CLAIMED`, `REPORT_RELEASED` and `REPORT_TAKEN_OVER`.
- **Resolve and dismiss.** `POST /{id}/resolve` needs the report to be IN_REVIEW and claimed by the calling admin, otherwise 409 `REPORT_NOT_RESOLVABLE`. It takes an outcome (`WARNED`, `SUSPENDED`, `BANNED`, `PHOTO_REMOVED`, `NO_ACTION`, `DISMISSED`) and is record-only: it never warns, sanctions or removes a photo. The admin performs that action first through its own route and may link it. `outcomeRefId` points at the warning, suspension, ban or REMOVED photo of the reported user (for a photo report, that very photo); a reference that does not fit is 409 `REPORT_OUTCOME_REF_INVALID`, and a reference with `NO_ACTION` or `DISMISSED` is 400. Going the other way, the warn, suspend and ban routes accept an optional `reportId` that links the warning or sanction to the report (unknown report 404, report about another user 400). `POST /{id}/dismiss` is resolve with outcome `DISMISSED`. Audited as `REPORT_RESOLVED` and `REPORT_DISMISSED`; the claim columns stay on the row as history.
- **Bulk resolve.** `POST /api/admin/reports/bulk-resolve` closes 1 to 100 distinct reports with one outcome and one reason, all or nothing: any unknown, not-in-review or foreign-claimed id fails the whole call with 409 `REPORT_NOT_RESOLVABLE` and changes nothing. One audit row per report.
- **Reporter anonymity.** No list, detail, queue, mutation response or audit row names a reporter; a group row carries only the number of distinct reporters. `POST /api/admin/reports/{id}/reveal-reporter` returns the reporter's user id, email and display name for one report, with a mandatory reason, for any signed-in admin and a report in any status. Every call, repeated ones included, writes one `REPORTER_REVEALED` audit row that records who asked and why but never the identity, and the response is `Cache-Control: no-store`. There is no bulk, per-group or per-user reveal. When the reporter's account was deleted the answer is 200 with `reporter` null and the row is still written; account deletion sets the report's reporter to null instead of deleting the report.
- **Photo reports.** `POST /api/reports/photos` (user token) reports one ACTIVE user photo or cat photo. The reported user is the photo's owner, derived on the server. A missing, REMOVED, pending or hidden photo is the same 404, reporting your own photo is 400, and the per-reporter limit is shared with user reports. The report joins the same queue under the owner. Removing a photo later does not resolve its reports: an admin resolves them with outcome `PHOTO_REMOVED`.
- **Operator email.** The email the operator receives for a new report names the report and the reported user, never the reporter; the reporter is reachable only through the audited reveal.

### Admin Identity and Sessions

Every `/api/admin` route is protected by an individual admin account: email, password and a time-based one-time code (TOTP) from an authenticator app. The shared operator token is gone; see the [cutover note](#cutover-from-the-shared-operator-token). Admin tokens are signed with `ADMIN_JWT_SECRET`, carry their own issuer and audiences, and are never interchangeable with user tokens in either direction.

```yaml
app:
  admin:
    jwt-secret: ${ADMIN_JWT_SECRET:}                 # base64, >= 64 bytes, different from jwt.secret; no default
    totp-encryption-key: ${ADMIN_TOTP_ENCRYPTION_KEY:}   # base64, exactly 32 bytes; no default
    allowed-origins: ${ADMIN_ALLOWED_ORIGINS:}       # blank = every browser origin denied
    bootstrap-email: ${ADMIN_BOOTSTRAP_EMAIL:}
    bootstrap-password: ${ADMIN_BOOTSTRAP_PASSWORD:}
    recovery-totp-email: ${ADMIN_RECOVERY_TOTP_EMAIL:}
    recovery-request-id: ${ADMIN_RECOVERY_REQUEST_ID:}
```

#### Signing in

Signing in takes two requests, and a password alone never yields a session.

1. `POST /api/admin/auth/login` with `email` and `password`. A correct password returns `200` with a `challengeToken` valid for **5 minutes** and one of three statuses that says what must happen next:

   | `status` | Meaning | Next step |
   |----------|---------|-----------|
   | `PASSWORD_CHANGE_REQUIRED` | The account has a temporary password (new account, or reset by another admin) | `POST /api/admin/auth/change-password` with the `challengeToken`, `currentPassword` and `newPassword`. It answers with the next challenge (`TOTP_ENROLLMENT_REQUIRED` or `TOTP_REQUIRED`) |
   | `TOTP_ENROLLMENT_REQUIRED` | No authenticator is enrolled yet | The response also carries `otpauthUri` and `totpSecret`, shown once. Add the account to an authenticator app, then call `/totp` with the first code. The secret is stored encrypted but stays pending until that code confirms it; signing in again before confirmation issues a fresh secret |
   | `TOTP_REQUIRED` | An authenticator is enrolled | `POST /api/admin/auth/totp` with the `challengeToken` and the 6-digit `code` |

2. `POST /api/admin/auth/totp` with the `challengeToken` and the current code. Success returns the session (`accessToken`, `tokenType`, `accessTokenExpiresAt`, `refreshToken`, `sessionExpiresAt`).

TOTP follows RFC 6238: HMAC-SHA1, 6 digits, 30-second step, issuer `CatSpell Admin`. A code from the previous, current or next step is accepted to absorb clock drift. **Each code works once:** a step that was already used is refused, so two sign-ins in the same 30-second step need a later code for the second one. A refused code counts as a failure. Challenge and login responses are sent with `Cache-Control: no-store`.

#### Sessions

| Item | Behavior |
|------|----------|
| Access token | Valid 15 minutes; sent as `Authorization: Bearer <accessToken>`. Every request re-checks that the admin still exists, is enabled and that the session is live, so disabling an admin takes effect on their next request |
| Refresh token | Returned in the JSON body (never a cookie). `POST /api/admin/auth/refresh` with `refreshToken` returns a new access token **and a new refresh token**; the old refresh token is consumed |
| Absolute cap | A session ends 8 hours after sign-in; a refresh cannot extend it, and the access token never outlives it |
| Reuse | Presenting an already-consumed refresh token revokes that whole session and writes an `ADMIN_REFRESH_REUSE_DETECTED` audit row. **Parallel refreshes count as reuse:** two requests carrying the same token race, and the loser kills the session. Serialize refreshes in the client |
| Logout | `POST /api/admin/auth/logout` (bearer required) revokes the session; `204` |
| Password change | Revokes all of the admin's sessions, including the current one; sign in again |

Successful refreshes are not audited; the sign-in that created the session is.

#### Lockout and password policy

- **5 failures in 15 minutes lock the account for 30 minutes.** Wrong passwords and wrong or replayed codes share one counter. Only a completed second step resets it; a correct password alone does not.
- **Every failure looks the same.** Unknown email, wrong password, disabled or locked account, bad or expired challenge, wrong code and replayed code all return the identical `401` body, so a caller cannot tell which one happened. The reason is visible only in the audit `details` column.
- A locked admin can be unlocked by **another** admin (`/api/admin/admins/{id}/unlock`) or simply wait out the 30 minutes.
- **Password policy:** at least 12 characters and at most 72 UTF-8 bytes (the BCrypt input limit; longer values are refused rather than silently truncated). Passwords are stored as BCrypt (cost 12). The same policy applies to temporary passwords, the bootstrap password and a password change.
- Guesses are also throttled per client IP before the lockout applies; see [Rate Limiting](#rate-limiting).

#### First-admin bootstrap

Run this once, on a deployment with no admin accounts (D-16).

1. Set `ADMIN_JWT_SECRET` and `ADMIN_TOTP_ENCRYPTION_KEY` (see [Generating admin secrets](#generating-admin-secrets)).
2. Set both `ADMIN_BOOTSTRAP_EMAIL=<operator email>` and `ADMIN_BOOTSTRAP_PASSWORD=<temporary password of 12 or more characters>`. Setting only one fails startup.
3. Start the application. It creates the first admin, with a forced password change, and writes an `ADMIN_BOOTSTRAP_CREATED` audit row.
4. Sign in as described above: change the password, enroll an authenticator, then complete the code step.
5. **Unset both variables** and restart. Bootstrap is a no-op as soon as any admin exists (so leaving them set does not create another admin or reset anything), but the temporary password should not stay in your environment.

#### TOTP recovery

Use this when an admin lost their authenticator and no other admin can reset it (D-02).

1. Set both `ADMIN_RECOVERY_TOTP_EMAIL=<admin email>` and `ADMIN_RECOVERY_REQUEST_ID=<new unique id>`. The id is 1 to 128 characters from `A-Z a-z 0-9 . _ : -`; setting only one variable fails startup.
2. Start the application. It clears that admin's authenticator, revokes their sessions and writes an `ADMIN_TOTP_RESET_ENV` audit row that names the request id.
3. The admin signs in with their existing password and enrolls a new authenticator.
4. Unset both variables. **Use a new request id for every recovery:** a given id applies once, so restarting with the same id changes nothing.

Recovery never reads or changes a password, and it never creates an account. **A sole admin who forgot their password has no environment path back in.** Another admin must reset it (`/api/admin/admins/{id}/reset-password`); with a single admin and a lost password, the only route is a manual repair in the database, outside this application.

#### Managing admins

All routes need a bearer token. The acting admin always comes from the token, never from the request body.

| Method and path | Purpose |
|-----------------|---------|
| `GET /api/admin/admins` | List admins (no password hash, secret or token material is ever returned) |
| `POST /api/admin/admins` | Create an admin with a temporary password (`email`, `temporaryPassword`, `reason`); the new admin must change it at first sign-in. `201` |
| `POST /api/admin/admins/{id}/disable` | Disable an admin and revoke their sessions |
| `POST /api/admin/admins/{id}/enable` | Re-enable a disabled admin |
| `POST /api/admin/admins/{id}/reset-totp` | Clear the authenticator and revoke sessions; the admin re-enrolls at next sign-in |
| `POST /api/admin/admins/{id}/reset-password` | Set a new temporary password (`temporaryPassword`, `reason`), revoke sessions and force a change |
| `POST /api/admin/admins/{id}/unlock` | Clear a lockout |

- **Every mutation needs a `reason`** of 1 to 1000 characters (trimmed), stored in the audit row. This includes `POST /api/admin/invites` and `POST /api/admin/waitlist/{id}/invite`.
- An admin **cannot disable, reset or unlock themselves** (`409 SELF_ACTION_NOT_ALLOWED`), and the **last active admin cannot be disabled** (`409 LAST_ACTIVE_ADMIN`). The other conflict codes are `ADMIN_EMAIL_EXISTS` and `ADMIN_STATE_UNCHANGED` (already disabled or enabled). Conflicts are `409` problem responses with a `code` property and write no audit row.
- Temporary passwords are chosen by the operator and handed over out of band; see the [residuals list](#known-residuals).

#### CORS for the operator panel

`ADMIN_ALLOWED_ORIGINS` is a comma-separated list of **exact origins** (scheme, host and port), for example `https://panel.example.com`. It is deny-by-default: blank means no browser origin is allowed and preflights are answered `403`. A wildcard (`*`) fails startup. Credentials are never allowed (the panel sends the bearer header, not cookies). Allowed headers are `Content-Type` and `Authorization`.

A throttled admin response (`429`) carries **no CORS grant**, so a browser panel cannot read it or its `Retry-After`; it sees an opaque network error. Server-side scripts see the `429` normally.

#### Audit log

Every admin action that matters writes one row to `admin_audit_log` in the same transaction as the action, so an audited change and its record commit or roll back together.

**Columns:** `id` (monotonic identity), `occurred_at`, `actor_admin_id`, `attempted_email` (set for sign-in attempts, including unknown accounts), `action`, `target_type`, `target_id`, `reason`, `outcome` (`SUCCESS` or `FAILURE`), `ip`, `user_agent` and `details`. The IP is the same client IP the rate limiter uses. Secrets, passwords, tokens and authenticator codes are never written.

**Actions:**

| Action | Meaning |
|--------|---------|
| `ADMIN_LOGIN_SUCCESS` | A second step completed and a session was created |
| `ADMIN_LOGIN_FAILED` | The password step failed (unknown account, wrong password, disabled or locked account); `details` says which |
| `ADMIN_ACCOUNT_LOCKED` | A failure reached the threshold and locked the account; `details` holds the lock end |
| `ADMIN_TOTP_FAILED` | The second step failed: wrong code, replayed code, or a challenge whose account state no longer allows it |
| `ADMIN_TOTP_ENROLLED` | A new authenticator was confirmed with a valid first code |
| `ADMIN_PASSWORD_CHANGED` | An admin changed their own password (`mode=forced` for the temporary-password exchange, `mode=self_service` otherwise); a failed attempt is recorded with outcome `FAILURE` |
| `ADMIN_LOGOUT` | An admin ended their session |
| `ADMIN_REFRESH_REUSE_DETECTED` | A consumed refresh token was presented again and its session was revoked |
| `ADMIN_BOOTSTRAP_CREATED` | The first admin was created from the environment (no actor) |
| `ADMIN_TOTP_RESET_ENV` | An authenticator was reset by environment recovery (no actor; `details` holds the request id) |
| `ADMIN_CREATED` | An admin created another admin |
| `ADMIN_DISABLED` | An admin disabled another admin; `details` counts the revoked sessions |
| `ADMIN_ENABLED` | An admin re-enabled another admin |
| `ADMIN_TOTP_RESET` | An admin cleared another admin's authenticator |
| `ADMIN_PASSWORD_RESET` | An admin set a new temporary password for another admin |
| `ADMIN_UNLOCKED` | An admin cleared another admin's lockout |
| `INVITE_ISSUED` | An operator issued an invite code (`target_type` `INVITE`) |
| `WAITLIST_CONVERTED` | An operator converted a waitlist entry into an emailed invite (`target_type` `WAITLIST_ENTRY`) |
| `USER_WARNED` | An admin warned a user (`target_type` `USER`); `details` names the warning id and reason code. A warning changes no access |
| `USER_SUSPENDED` | An admin suspended a user (`target_type` `USER`); `details` names the sanction id, reason code, duration in days and end instant |
| `USER_BANNED` | An admin banned a user (`target_type` `USER`); `details` names the sanction id and reason code. A repeat ban of an already banned user writes no row |
| `SANCTIONS_LIFTED` | An admin lifted every open sanction of a user (`target_type` `USER`); `reason` is the lift reason and `details` counts the lifted sanctions. A lift with nothing open writes no row |
| `PHOTO_REMOVED` | An admin removed a photo (`target_type` `USER_PHOTO` or `CAT_PHOTO`, `target_id` the photo id); `details` names the owner user id and reason code. Removing an already removed photo writes no row |
| `REPORT_CLAIMED` | An admin claimed an OPEN report (`target_type` `REPORT`, `target_id` the report id); `details` names the reported user id. A rejected claim (unknown report, report not open) writes no row |
| `REPORT_RELEASED` | The claiming admin returned a report to OPEN (`target_type` `REPORT`, `target_id` the report id). A rejected release writes no row |
| `REPORT_TAKEN_OVER` | An admin took over a claim older than the claim TTL (`target_type` `REPORT`, `target_id` the report id). A rejected takeover writes no row |
| `REPORT_RESOLVED` | A claimed report was closed with an outcome (`target_type` `REPORT`, `target_id` the report id); one row per report, also for a bulk resolve. A rejected resolve writes no row |
| `REPORT_DISMISSED` | A claimed report was closed with outcome `DISMISSED` (`target_type` `REPORT`, `target_id` the report id); one row per report. A rejected dismissal writes no row |
| `REPORTER_REVEALED` | An admin looked up the reporter of one report (`target_type` `REPORT`, `target_id` the report id); `details` never carries the reporter identity. A rejected reveal writes no row |
| `PHOTO_APPROVED` | An admin approved a photo in the review queue (`target_type` `USER_PHOTO` or `CAT_PHOTO`, `target_id` the photo id); `reason` is optional and may be empty, and `details` names the owner user id. Approving an already approved photo writes no row |

A rejected business action (a `409`, a validation `400`) rolls back and writes no row. A sign-in step that cannot name an account (an unparseable or expired challenge) writes no row either.

**Append-only.** Database triggers reject `UPDATE`, `DELETE` and `TRUNCATE` on `admin_audit_log` (D-10). The application code has no path that updates or deletes rows either. The residual: **the database owner can disable the triggers**, so the log is tamper-evident against the application and ordinary roles, not against someone who owns the database. Run the application with a non-owner role and ship the table to external storage if you need stronger guarantees.

**Reading it.** `GET /api/admin/audit` (any signed-in admin; reading is not itself audited) returns `{ "items": [...], "nextCursor": "..." }`, newest first.

| Parameter | Meaning |
|-----------|---------|
| `actor` | Admin UUID that performed the action |
| `action` | One of the action names above; an unknown value is `400` |
| `targetType`, `targetId` | Exact match on the affected object |
| `outcome` | `SUCCESS` or `FAILURE` |
| `from` | ISO-8601 instant, inclusive |
| `to` | ISO-8601 instant, exclusive; `from` after `to` is `400` |
| `limit` | 1 to 200, default 50; out-of-range values are clamped |
| `cursor` | The `nextCursor` of the previous page |

Rows are ordered by `id` descending (a total, repeatable order). `nextCursor` is `null` on the last page. The cursor is opaque; a tampered or malformed one gets `400`, and an empty `from` or `to` is `400` rather than ignored. All filters combine with AND.

#### Cutover from the shared operator token

This release removes the shared operator secret. There is no compatibility mode.

- `INVITE_ADMIN_TOKEN` (`app.invite.admin-token`) and the `X-Admin-Token` header are **gone**. Setting the old variable has no effect.
- **Every `/api/admin` call now needs the admin sign-in flow.** Existing scripts and cron jobs that send `X-Admin-Token` receive `401`.
- There is **no non-interactive key mode**. Automation has to sign in with an account that has an authenticator, which needs a TOTP generator, and handle the 15-minute access token and the rotating refresh token. Plan for operator tooling rather than a long-lived secret.
- `POST /api/admin/invites` and `POST /api/admin/waitlist/{id}/invite` now require a `reason` in the request body.
- **Before deploying, set `ADMIN_JWT_SECRET` and `ADMIN_TOTP_ENCRYPTION_KEY`.** Startup fails without them, and `ADMIN_JWT_SECRET` must differ from `JWT_SECRET`.
- Create the first account with the [bootstrap](#first-admin-bootstrap), then remove the bootstrap variables.
- The operator throttle is now split: `RATE_LIMIT_ADMIN_CAPACITY` (default 5) covers only `/api/admin/auth/*`, and `RATE_LIMIT_ADMIN_API_CAPACITY` (default 120) covers everything else under `/api/admin`.
- `Authorization` headers on `/api/admin` now matter: a missing, expired or user-issued bearer is `401`.

#### Known residuals

These are accepted limits of the current design, not oversights.

- **No recovery codes.** An admin who loses their authenticator needs another admin's `reset-totp` or the environment recovery above.
- **The audit log read is not itself audited.** Mutations are; who read the log is not recorded.
- **Temporary passwords travel out of band.** The operator chooses and delivers them; if sent over email or chat they travel unencrypted. They are single use in practice because a change is forced at first sign-in.
- **Losing `ADMIN_TOTP_ENCRYPTION_KEY` invalidates every enrolled authenticator**, and rotating it requires re-enrollment for all admins (reset each with `reset-totp` or environment recovery).
- **A sole admin who forgot their password has no environment path** (TOTP recovery never touches passwords).
- **A database owner can disable the audit triggers** (see above).
- **Throttled admin responses are unreadable from a browser** because they carry no CORS grant.

### Waitlist

```yaml
app:
  waitlist:
    confirm-token-ttl-hours: ${WAITLIST_CONFIRM_TTL_HOURS:168}   # 7 days (D-08)
    per-email-capacity: ${WAITLIST_PER_EMAIL_CAPACITY:3}
    per-email-refill-hours: ${WAITLIST_PER_EMAIL_REFILL_HOURS:24}   # 3 per 24 h per email (D-07)
    resend-cooldown-minutes: ${WAITLIST_RESEND_COOLDOWN_MINUTES:15}   # a PENDING re-join inside this window sends nothing (D-07)
    invite-send-timeout-ms: ${WAITLIST_INVITE_SEND_TIMEOUT_MS:10000}   # max wait for the convert invite email; must be > 0 (D-10)
    allowed-origins: ${WAITLIST_ALLOWED_ORIGINS:}   # blank = no CORS (server-to-server only)
```

(The confirm, redirect and invite URL keys are omitted here; see `application.yml`.)

**Joining.** `POST /api/waitlist` always answers the same way, whether or not the address is already on the list.

- **Resend cooldown.** Re-joining with a still-pending address sends a fresh confirmation link only if the last one went out more than `WAITLIST_RESEND_COOLDOWN_MINUTES` (default 15) ago. Inside the cooldown the re-join sends nothing and the previous link stays valid, so a double-submit doesn't invalidate the link the user just received. `0` disables the cooldown.
- **Per-address budget.** At most `WAITLIST_PER_EMAIL_CAPACITY` (3) confirmation emails per `WAITLIST_PER_EMAIL_REFILL_HOURS` (24) go to one normalized address. The budget is spent by every join attempt, including those inside the cooldown, which caps how much mail anyone can direct at a victim's inbox.
- **Address pinned at first insert.** The delivery address is the one stored when the entry was first created. A later join with a different spelling that normalizes to the same address (for example a `+suffix` variant) never changes where confirmation or invite emails go.
- **Confirmation email copy.** The email renders its expiry from `WAITLIST_CONFIRM_TTL_HOURS` (whole days when the value is a multiple of 24, otherwise hours) and the cooldown from `WAITLIST_RESEND_COOLDOWN_MINUTES`. It says only the newest link works.
- **CORS.** Only the origins in `WAITLIST_ALLOWED_ORIGINS` may call the join from a browser. Blank means server-to-server only; see the landing-page note under [Rate Limiting](#rate-limiting).

**Converting an entry to an invite.** `POST /api/admin/waitlist/{id}/invite` (the convert) creates the invite and sends the invite email in one transaction. The send is bounded by `WAITLIST_INVITE_SEND_TIMEOUT_MS` (default 10000). If the send fails or times out, the whole conversion is rolled back and the operator gets a retryable `502 WAITLIST_INVITE_DELIVERY_FAILED`. The log line names only the exception type, never the address or the code.

**Known residual: late delivery after a timeout.** If the mail provider ignores the timeout's interrupt, a timed-out send may still deliver its email later. That code belongs to the rolled-back conversion and was never saved, so redeeming it at sign-up fails with the generic invite error. When the operator retries the convert, the new email carries a valid code. Any real email provider added later must bound its own network I/O (connect and read timeouts) so a send can't hang past the timeout.

### Photo medium rendition backfill

```yaml
app:
  photos:
    medium-backfill:
      enabled: ${PHOTO_MEDIUM_BACKFILL_ENABLED:false}
```

New photos get an 800px card rendition (`medium/...`, JPEG, aspect preserved, long edge capped at 800px, never upscaled) at upload confirm. Photos confirmed before this feature have no medium key, and the discovery feed returns `null` for `catPhotoMedium` / `userPhotoMedium` on them until they are backfilled.

- **Trigger.** Set `PHOTO_MEDIUM_BACKFILL_ENABLED=true` for one deploy. After the application is ready, a single daemon thread named `photo-medium-backfill` processes ACTIVE user and cat photos with no medium key, in batches of 50. Startup and readiness are not delayed, and a failure in the job never stops the app. There is no HTTP endpoint for it.
- **Idempotent and resumable.** Keys are deterministic and the key is written with a guarded update (`WHERE medium_s3_key IS NULL`), so re-running only processes rows still missing a key. A second pass over a fully backfilled database processes zero rows. PENDING photos are never touched.
- **Failures.** A photo whose original cannot be read or decoded is logged at `WARN` (photo id and exception type only), counted as failed, and left with a `NULL` key; the pass continues. Look for the final `Medium rendition backfill finished: ... processed=N failed=M` line.
- **Operating it.** Enable it on a single instance for one deploy, watch the `photo-medium-backfill` log lines, then set the variable back to `false`. Running it on several instances at once is safe but wasteful.

### OpenAPI

```yaml
springdoc:
  api-docs:
    path: /v3/api-docs
  swagger-ui:
    enabled: false
```

Swagger UI is disabled by default. API docs are available as JSON at `/v3/api-docs`. Grouped endpoints: `auth`, `user`, `cats`, `discovery`, `chat`.

### Actuator

```yaml
management:
  endpoint:
    health:
      show-components: when-authorized
      show-details: when-authorized
  endpoints:
    web:
      exposure:
        include: health,metrics
```

`health` stays public: anonymous callers get the aggregate status, and component details (S3 connectivity, WebSocket status) are visible to authenticated users only. `metrics` is exposed only through the operator chain: `GET /actuator/metrics` (meter names) and `GET /actuator/metrics/{name}` need `Authorization: Bearer <admin access token>` and answer 401 for anonymous callers, app-user tokens and revoked admin sessions. No other actuator endpoint is exposed. Meters live in the in-process Micrometer registry; no exporter or registry dependency is added.

### Server

```yaml
server:
  port: 8080
```

## Spring Profiles

### `dev` Profile

Activate with `--spring.profiles.active=dev` or `SPRING_PROFILES_ACTIVE=dev`.

```yaml
spring:
  jpa:
    show-sql: true
    properties:
      hibernate:
        format_sql: true

logging:
  level:
    org.springframework.security: DEBUG
    org.hibernate.SQL: DEBUG
    org.hibernate.type.descriptor.sql.BasicBinder: TRACE
    com.catspell.api: DEBUG
```

Enables SQL logging with formatted output and DEBUG-level logging for security and application code.

## Per-Environment Overrides

| Environment | How to configure |
|-------------|-----------------|
| **Local dev** | `.env` file + `docker-compose.yml` defaults |
| **Dev profile** | `SPRING_PROFILES_ACTIVE=dev` — enables SQL logging |
| **Production** | Set all env vars via deployment platform secrets; override `JWT_SECRET`, `DATABASE_*`, `S3_*`; set `ADMIN_JWT_SECRET` and `ADMIN_TOTP_ENCRYPTION_KEY` (no defaults; startup fails without them); set `RATE_LIMIT_TRUSTED_PROXIES` to your reverse proxy's address when running behind one; set `ADMIN_ALLOWED_ORIGINS` to the operator panel's origin if a browser panel calls `/api/admin`; set `WAITLIST_ALLOWED_ORIGINS` to the landing page's origin if a browser calls the join <!-- VERIFY: production deployment platform and secret management approach --> |

## Gradle Configuration

### `gradle.properties`

```properties
kotlin.code.style=official
org.gradle.parallel=true
```

### Key Build Dependencies

| Dependency | Version | Purpose |
|-----------|---------|---------|
| `spring-boot-starter-web` | 4.0.6 | REST API |
| `spring-boot-starter-data-jpa` | 4.0.6 | JPA / Hibernate |
| `spring-boot-starter-security` | 4.0.6 | Spring Security 7.1 |
| `spring-boot-starter-validation` | 4.0.6 | Bean validation |
| `spring-boot-starter-websocket` | 4.0.6 | WebSocket / STOMP |
| `spring-boot-starter-actuator` | 4.0.6 | Health endpoints |
| `spring-boot-flyway` + `flyway-database-postgresql` | 4.0.6 | Database migrations |
| `jjwt-api` / `jjwt-impl` / `jjwt-jackson` | 0.12.6 | JWT token handling |
| `jackson-module-kotlin` | managed | Kotlin serialization support |
| `hibernate-spatial` | managed | PostGIS geometry types |
| `aws-sdk-s3` | 2.25.60 | S3-compatible object storage |
| `thumbnailator` | 0.4.20 | Server-side image thumbnails |
| `springdoc-openapi-starter-webmvc-api` | 2.8.8 | OpenAPI documentation |
| `bucket4j-core` | 8.10.1 | Rate limiting |
| `caffeine` | managed (3.2.3 via the Spring Boot BOM) | Bounded per-key rate-limit buckets |

## Business Limits

| Limit | Value | Source |
|-------|-------|--------|
| Max photos per user | 6 | `PhotoLimitExceededException` |
| Max cats per user | 5 | `CatLimitExceededException` |
| Max photos per cat | 10 | `CatPhotoLimitExceededException` |
| Allowed photo types | JPEG, PNG | `InvalidPhotoTypeException` |
| Feed default page size | 20 | `DiscoveryController` |
| Min user age | 18 years | `CreateProfileRequest` validation |
| Access token expiry | 1 hour | `jwt.access-token-expiry` |
| Refresh token expiry | 30 days | `jwt.refresh-token-expiry-days` |
| Rate limit (auth endpoints) | 10 req/min per client IP | `rate-limit.capacity` |
| Rate limit (waitlist join, `POST /api/waitlist`) | 10 req/min per client IP | `rate-limit.waitlist-capacity` |
| Rate limit (operator auth, `/api/admin/auth/*`) | 5 req/min per client IP, every request | `rate-limit.admin-capacity` |
| Rate limit (operator API, rest of `/api/admin`) | 120 req/min per client IP, every request, `OPTIONS` exempt | `rate-limit.admin-api-capacity` |
| Admin access token expiry | 15 minutes | `AdminJwtService.ACCESS_TTL` |
| Admin session cap | 8 hours from sign-in, refresh cannot extend it | `AdminSessionService.SESSION_CAP` |
| Admin challenge lifetime | 5 minutes | `AdminJwtService.CHALLENGE_TTL` |
| Admin lockout | 5 failures in 15 minutes lock the account for 30 minutes | `AdminLockoutPolicy` |
| Admin password | 12 characters minimum, 72 bytes maximum | `AdminPasswordService` |
| Audit list page size | 1 to 200, default 50 | `AuditQueryService` |
| Audit/mutation `reason` | 1 to 1000 characters | admin request DTOs |
| Waitlist confirmation emails | 3 per 24 h per normalized address | `app.waitlist.per-email-capacity` / `app.waitlist.per-email-refill-hours` |
| Waitlist resend cooldown | 15 min | `app.waitlist.resend-cooldown-minutes` |
