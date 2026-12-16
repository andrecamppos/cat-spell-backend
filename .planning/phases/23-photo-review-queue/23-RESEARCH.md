# Phase 23: Photo Review Queue - Research

**Researched:** 2026-12-16
**Domain:** Kotlin / Spring Boot 4.0.6 admin moderation API, PostgreSQL keyset SQL over two tables, Flyway V31, Micrometer cached gauge, actuator exposure and security
**Confidence:** HIGH (codebase facts read this session), MEDIUM on two Spring Boot 4 test-time behaviours flagged for a Wave 0 spike

## Summary

Phase 23 is almost entirely a recombination of patterns Phases 19, 21 and 22 already established. The queue is a new keyset-paged native-SQL read (mirror `ReportQueueQueryService` + `ReportGroupSql`), approve is a new audited admin mutation (mirror `PhotoRemovalService` + `AdminModerationActions.removePhoto`), and the metric is a cached Micrometer gauge refreshed by a `@Scheduled` job beside the two existing jobs in `common/scheduling`. Removal from the queue needs no new code (Phase 21 route); the only requirement is that a REMOVED row drops out through the `status = 'ACTIVE'` filter.

Three findings the planner must act on, none of them in CONTEXT.md:
1. **`/actuator/metrics` is NOT exposed today and the user chain would expose it to every logged-in end user.** Only `health` is exposed; the order-2 user chain ends in `anyRequest().authenticated()`. Simply adding `metrics` to `management.endpoints.web.exposure.include` would let any registered user read it. The fix is to claim `/actuator/metrics/**` in the order-1 admin chain (three coordinated edits, see Pattern 5).
2. **The test schema is built by Hibernate `create-drop` with no database defaults** (documented in V30 and `ReportTriageTestSupport`). A `NOT NULL` `review_status` without an entity-level `@ColumnDefault` breaks every existing raw-JDBC photo seed (`ModerationTestSupport.seed`, `AdminAuditIntegrationTest:246`). Use `DEFAULT 'APPROVED'` in V31 AND `@ColumnDefault("'APPROVED'")` on both entities; the confirm paths then set `PENDING_REVIEW` explicitly (D-02).
3. **"Upload time" is `created_at`, which is the presign time, not the confirm time** (up to `app.photos.pending-expiry-minutes` = 30 earlier). There is no `activated_at`. Order by `created_at` as D-05 says and accept the skew; it does not affect correctness.

**Primary recommendation:** Add V31 (`review_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED'` + reviewer columns + CHECKs + two partial indexes, no UPDATE needed because the column default is the backfill), set `PENDING_REVIEW` in both `confirmUpload` methods, build `admin/photo` package (queue query + approve) copying the Phase 22 cursor/SQL-constants style, add `PHOTO_APPROVED` to `AdminAuditAction`, add one `common/scheduling` job that owns four `AtomicLong`s and the four gauges, and expose `metrics` only through the admin chain.

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

### Review state model
- **D-01:** Review state is a **column on both `user_photos` and `cat_photos`**: `review_status` (`PENDING_REVIEW` / `APPROVED`) plus `reviewed_at` and `reviewed_by_admin_id`, mirroring Phase 21's removal columns. A partial index per table (`WHERE review_status = 'PENDING_REVIEW'`) backs the queue. No separate review table.
- **D-02:** A photo enters the queue when it transitions to `ACTIVE` on confirm (`PhotoService` / `CatPhotoService`): app code sets `PENDING_REVIEW` explicitly there. Presigned-but-unconfirmed (`PENDING` status) uploads never appear. Queue = visible-but-unreviewed.
- **D-03:** Migration (after V30) adds the columns and **backfills every existing row (all statuses, incl. REMOVED) to `APPROVED`**, so the queue starts empty. The queue query additionally filters `status = 'ACTIVE'`; a photo removed via Phase 21 drops out by status.

### Queue API & ordering
- **D-04:** `GET /api/admin/photos/review-queue` under the admin JWT chain, listing user and cat photos together, optional `photoType=user|cat` filter, bounded page size, **keyset cursor** (Phase 19 D-11 style).
- **D-05:** Ordering: **open-report count desc**, then **oldest upload first** (FIFO). Reported photos therefore sort ahead of unreported ones; unreported are pure FIFO.
- **D-06:** "Open report" = a Phase 22 photo report (`reports.photo_type` + `photo_id`) with status `OPEN` or `IN_REVIEW` (anything not `RESOLVED`).
- **D-07:** Each row returns: photo type, photo id, owner summary (user id; for cat photos the cat + owner), rendition URLs, uploadedAt, `openReportCount`. No reporter fields (Phase 22 D-14).

### Approve / remove semantics
- **D-08:** `POST /api/admin/photos/{type}/{photoId}/approve` (`type` = `user` | `cat`, same convention as Phase 21 remove). **Reason optional**, idempotent: approving an already-approved photo is a no-op (no audit row); a `REMOVED` photo returns 409. Otherwise sets `APPROVED` + reviewer fields and writes an `AdminAuditService` row in the same transaction (new `AdminAuditAction`).
- **D-09:** Removal from the queue **reuses the Phase 21 endpoint** `POST /api/admin/photos/{type}/{photoId}/remove` (mandatory reason + reasonCode, notice, quarantine). No new queue-scoped route; removed photos leave the queue by the `ACTIVE` filter.
- **D-10:** Approve/remove **never auto-resolve reports** (consistent with Phase 22 D-11). An approved photo with open reports stays in the reports queue until an admin resolves them (outcome `PHOTO_REMOVED` / `NO_ACTION`). Approve is not blocked by open reports.

### Queue-depth metric
- **D-11:** Micrometer gauge `photo.review.queue.depth` tagged `type=user|cat` and `reported=true|false` (low cardinality); sum = total depth.
- **D-12:** Values are **cached**: a scheduled job (alongside `common/scheduling`) runs the count queries every ~30–60s (planner picks) into atomics read by the gauges, so scrapes never hit the DB.
- **D-13:** Register via `MeterRegistry` only; **no new Prometheus dependency**. Planner verifies which `/actuator` endpoints are exposed and how they are secured today and wires only what is needed to read the metric.

### Cross-cutting (carried forward, not re-asked)
- **D-14:** Admin mutations audit in the same transaction under `/api/admin/**` with admin JWT (Phase 19). Photo visibility to users is unchanged by review state (PENDING_REVIEW photos are fully visible). Migrations continue after V30.

### Claude's Discretion
Column/index names, enum storage, cursor format and page size, scrape-refresh interval, DTO field names, new `AdminAuditAction` names, error codes, whether the count queries use one grouped query, test layout.

### Deferred Ideas (OUT OF SCOPE)
None — discussion stayed within phase scope. (Pre-approval gate, AI auto-screening and moderator/admin role split remain out of scope per REQUIREMENTS.md.)
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| ADM-02 | Admin can list the photo review queue across user and cat photos. Photos stay visible immediately, reported photos come first, and queue depth is exposed as a metric. | Queue SQL (Pattern 1), cursor (Pattern 2), cached gauge (Pattern 4), actuator wiring (Pattern 5), confirm-path entry (Pattern 3) |
| PHOTO-02 | Admin can approve a photo. Legacy photos are seeded as approved so deploy does not flood the queue. | V31 migration with `DEFAULT 'APPROVED'` (Pattern 3), approve service + audited wrapper (Pattern 6), V31 upgrade test |
</phase_requirements>

## Project Constraints (from CLAUDE.md / AGENTS.md)

No `CLAUDE.md` exists; `AGENTS.md` at the repo root is the project instruction file. `.windsurf/rules` is referenced by `claude_md_path` in config but was not needed. Directives:
- **Podman, not Docker.** Use `podman compose ...`; do not assume Docker. Verified running here: `podman ps` shows the Testcontainers-style postgis and minio containers up.
- Stack: Kotlin 2.4 / JVM 17, Spring Boot 4.0.6, PostgreSQL 16 + PostGIS 3.4, Flyway. Custom config keys are bound via `@Value` / `@ConditionalOnProperty`; **no `@ConfigurationProperties`**, no config processor.
- `./gradlew test` integration tests start their own containers via Testcontainers.
- User global rule: concise outcomes, targeted checks before full suites.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Review state persistence + backfill | Database / Storage (Flyway V31) | API / Backend (entities) | Column default is the backfill; CHECKs guard state |
| Entering the queue on confirm | API / Backend (`PhotoService` / `CatPhotoService`) | — | D-02: app code sets `PENDING_REVIEW` at the PENDING to ACTIVE transition |
| Queue listing, ordering, keyset paging | API / Backend (native SQL query service) | Database (partial indexes, report join) | Same stance as `ReportQueueQueryService` |
| Approve action + audit | API / Backend (service + audited wrapper, one transaction) | Database (row lock) | Phase 21 pattern; audit row commits with the mutation |
| Queue-depth metric | API / Backend (scheduled job + Micrometer) | Database (grouped count) | Scrapes read atomics, never the DB (D-12) |
| Metric read access control | API / Backend (admin security chain) | — | Only the admin chain is a trusted operator boundary |
| Photo visibility to end users | unchanged | — | D-14: readers filter on `status = 'ACTIVE'` only, never on review state |

## Standard Stack

No new libraries. Everything is already on the classpath.

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| Spring Boot | 4.0.6 [VERIFIED: AGENTS.md "Spring Boot 4.0.6"; ~/.gradle cache dir `org.springframework.boot/spring-boot-starter-actuator/4.0.6`] | Web, JPA, Security, Scheduling | Existing |
| `spring-boot-starter-actuator` | 4.0.6 [VERIFIED: build.gradle.kts:39 `implementation("org.springframework.boot:spring-boot-starter-actuator")`] | Pulls `spring-boot-starter-micrometer-metrics` -> `spring-boot-micrometer-metrics` + `micrometer-core` [VERIFIED: starter pom lines 52 and 58 read from Gradle cache] | `MeterRegistry` bean and `/actuator/metrics` endpoint already available; no Prometheus dependency |
| Micrometer core | 1.16.5 [VERIFIED: `~/.gradle/caches/.../io.micrometer/micrometer-core/1.16.5`] | `Gauge`, `MeterRegistry` | D-13 |
| Flyway | existing | V31 migration | Migrations continue after V30 |
| Hibernate `@ColumnDefault` | via Spring Data JPA | Keeps `create-drop` test schema identical to Flyway default | Needed so raw-JDBC seeds keep working |

### Supporting
| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| Awaitility, MockK, Testcontainers 1.20.6, spring-security-test | existing (build.gradle.kts:58-64) | Test infra | All new tests |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| Admin-chain exposure of `/actuator/metrics` | Separate `management.server.port` | Boot's child management context plus Spring Security interplay was not verified; the admin chain is the already-proven operator boundary. Not recommended. |
| Admin-chain exposure of `/actuator/metrics` | Do not expose over HTTP; metric lives only in `MeterRegistry` | Smallest change, but nothing can read it in production without a registry dependency. Acceptable fallback only if the owner confirms (Open Question 1). |
| Cached atomics | `MeterBinder` with live DB query in the gauge supplier | Violates D-12 (scrape would hit the DB). Rejected by decision. |

**Installation:** none.

## Package Legitimacy Audit

No external packages are installed by this phase. `gsd_run query package-legitimacy check` was therefore not run. If the Wave 0 spike (below) shows `@AutoConfigureMetrics` is needed in tests, the artifact `org.springframework.boot:spring-boot-micrometer-metrics-test` is a BOM-managed official Spring Boot module [CITED: https://docs.spring.io/spring-boot/reference/testing/spring-boot-applications.html "@AutoConfigureMetrics ... from the spring-boot-micrometer-metrics-test module"]; if added, run the legitimacy check on it first.

**Packages removed due to [SLOP] verdict:** none
**Packages flagged as suspicious [SUS]:** none

## Architecture Patterns

### System Architecture Diagram

```
 owner app                                   admin panel (admin JWT, order-1 chain)
    |                                              |
    | POST .../photos/{id}/confirm                 | GET  /api/admin/photos/review-queue?photoType&limit&cursor
    v                                              | POST /api/admin/photos/{type}/{id}/approve   (new)
 PhotoService / CatPhotoService                    | POST /api/admin/photos/{type}/{id}/remove    (Phase 21, unchanged)
   status PENDING -> ACTIVE                        | GET  /actuator/metrics/photo.review.queue.depth?tag=type:user
   review_status := PENDING_REVIEW   (D-02)        v
    |                                      AdminPhotoReviewController (new, admin/photo)
    |  photo is live immediately (D-14)         |            |                    |
    v                                           v            v                    v
 user_photos / cat_photos  <---- row lock ---- PhotoReviewService   PhotoReviewQueueQueryService   MetricsEndpoint (Boot)
   status, review_status,                      (approve: REMOVED->409,  (native SQL constants,       reads MeterRegistry
   reviewed_at, reviewed_by_admin_id            PENDING->409, APPROVED    UNION ALL + LEFT JOIN         ^
    ^                ^                          ->no-op, else APPROVED)   open photo reports,          |
    |                |                               |                    keyset cursor)               |
    |                |                          AdminAuditService.record(PHOTO_APPROVED) same tx        |
    |                |                                                                                 |
    |                +---- reports (photo_type, photo_id, status OPEN/IN_REVIEW) -- read only          |
    |                                                                                                  |
    +--- @Scheduled PhotoReviewQueueDepthJob (every ~30s) -- one grouped COUNT -- 4 AtomicLong -- Gauge-+
                                                           photo.review.queue.depth{type,reported}
```

### Recommended Project Structure
```
src/main/kotlin/com/catspell/api/
├── admin/photo/                       # NEW
│   ├── AdminPhotoReviewController.kt  # GET review-queue, POST {type}/{photoId}/approve
│   ├── PhotoReviewQueueQueryService.kt# read-only, native SQL, size+1 paging
│   ├── PhotoReviewQueueSql.kt         # constant SQL fragments (copy of ReportGroupSql style)
│   ├── PhotoReviewQueueDtos.kt        # row/page DTOs + PhotoReviewCursor
│   └── AdminPhotoReviewActions.kt     # @Transactional wrapper: service call + audit record
├── moderation/service/PhotoReviewService.kt   # NEW approve domain logic (no audit), sibling of PhotoRemovalService
├── moderation/model/PhotoReviewStatus (object consts, in UserPhoto.kt next to PhotoStatus)
├── common/scheduling/PhotoReviewQueueDepthJob.kt # NEW gauges + @Scheduled refresh
├── profile/model/UserPhoto.kt, cat/model/CatPhoto.kt  # + review columns
├── profile/service/PhotoService.kt, cat/service/CatPhotoService.kt # confirm sets PENDING_REVIEW
└── admin/audit/AdminAuditAction.kt    # + PHOTO_APPROVED
src/main/resources/db/migration/V31__photo_review_queue.sql
```

### Pattern 1: Queue SQL (UNION ALL + LEFT JOIN open photo reports + keyset)

**What:** One constant native statement family. A CTE `q` unions both photo tables (ACTIVE and PENDING_REVIEW only), `oc` aggregates open photo reports, the outer select exposes `open_count`, and the keyset compares `(-open_count, created_at, photo_type, photo_id)` ascending, exactly as `ReportGroupSql` does with `-g.open_count`.

**Verified source values** (read this session):
- `reports.photo_type` is `VARCHAR(4)`, constraint quoted verbatim from V30: `(photo_type IS NULL AND photo_id IS NULL) OR (photo_type IN ('USER', 'CAT') AND photo_id IS NOT NULL)` [VERIFIED: V30__reports_triage.sql]; value written by `ReportService` is `kind.name` (`photoType = kind.name`) [VERIFIED: ReportService.kt:91] and `PhotoKind` is `USER("user", "USER_PHOTO")`, `CAT("cat", "CAT_PHOTO")` [VERIFIED: PhotoKind.kt].
- `ReportStatus`: `OPEN, IN_REVIEW, RESOLVED` [VERIFIED: ReportStatus.kt]; stored by `.name`.
- Photo status constants: `PENDING = "PENDING"`, `ACTIVE = "ACTIVE"`, `REMOVED = "REMOVED"` [VERIFIED: UserPhoto.kt:9-14].
- Index to reuse: `CREATE INDEX idx_reports_photo ON reports (photo_type, photo_id) WHERE photo_id IS NOT NULL;` [VERIFIED: V30 last lines].
- Owner join columns: `user_profiles.user_id` / `display_name` [VERIFIED: V4__create_user_profiles.sql], `cat_profiles.id / user_id / name` [VERIFIED: V6__create_cat_profiles.sql].

```sql
-- Source: pattern of ReportGroupSql.kt (AGGREGATE_SELECT / CURSOR_WHERE / ORDER_BY); new for Phase 23
WITH q AS (
  SELECT 'USER' AS photo_type, p.id AS photo_id, p.user_id AS owner_id, CAST(NULL AS uuid) AS cat_id,
         CAST(NULL AS varchar) AS cat_name, p.s3_key, p.thumbnail_s3_key, p.medium_s3_key, p.created_at
    FROM user_photos p
   WHERE p.status = 'ACTIVE' AND p.review_status = 'PENDING_REVIEW'
  UNION ALL
  SELECT 'CAT', c.id, cp.user_id, cp.id, cp.name, c.s3_key, c.thumbnail_s3_key, c.medium_s3_key, c.created_at
    FROM cat_photos c JOIN cat_profiles cp ON cp.id = c.cat_profile_id
   WHERE c.status = 'ACTIVE' AND c.review_status = 'PENDING_REVIEW'
), oc AS (
  SELECT r.photo_type, r.photo_id, COUNT(*) AS open_count
    FROM reports r
   WHERE r.photo_id IS NOT NULL AND r.status IN ('OPEN', 'IN_REVIEW')
   GROUP BY r.photo_type, r.photo_id
)
SELECT g.* FROM (
  SELECT q.*, COALESCE(oc.open_count, 0) AS open_count
    FROM q LEFT JOIN oc ON oc.photo_type = q.photo_type AND oc.photo_id = q.photo_id
) g
-- cursor variant only:
WHERE (-g.open_count, g.created_at, g.photo_type, g.photo_id) >
      (CAST(:cNegOpen AS bigint), CAST(:cAt AS timestamptz), CAST(:cType AS varchar), CAST(:cId AS uuid))
ORDER BY g.open_count DESC, g.created_at ASC, g.photo_type ASC, g.photo_id ASC
```

Rules to carry over from Phase 22 (all [VERIFIED: ReportQueueQueryService.kt / ReportGroupSql.kt]):
- SQL text is assembled only from constant fragments chosen by booleans; the request values (`cursor`) are bound parameters only. Because `photoType` is a closed set, express the filter as which UNION branch(es) are included: `ALL` / `USER_ONLY` / `CAT_ONLY` x with/without cursor = 6 constant strings. Never `:photoType IS NULL OR ...` (RESEARCH Pitfall 8, untyped NULL parameter).
- Page size applied with `query.setMaxResults(pageSize + 1)`; `limit.coerceIn(1, 200)` and default 50 as in `AdminReportQueueController` (`@RequestParam(defaultValue = "50") limit`).
- `photo_type` is included in the sort key so two different-table rows with an identical `created_at` can never tie ambiguously (UUIDs are random, but the key is cheap insurance).
- Include `photo_type` in the select list as `'USER'`/`'CAT'` and map to `PhotoKind.valueOf(it).pathSegment` for the response, as `Report.toDetail()` already does.
- Timestamps come back as `Instant`, `OffsetDateTime` or `Timestamp`: copy `toInstant` from `ReportQueueQueryService` (it is `private` there).
- Keep result column order fixed and documented on the SQL object (the mapper indexes columns positionally).

Performance note: queue size is bounded by reviewer throughput and starts empty; the CTE union is fine without extra tuning. `idx_reports_photo` covers the report side. [ASSUMED] no EXPLAIN was run.

### Pattern 2: Cursor

Copy `ReportGroupCursor` (base64url, no padding, `v1:` prefix, fixed "Invalid cursor" message that never echoes input) into `PhotoReviewCursor`: `v1:<openCount>:<createdAtMicros>:<TYPE>:<photoId>`. `epochMicros` / `instantOfMicros` are `private` top-level functions in `ReportQueueDtos.kt` [VERIFIED: ReportQueueDtos.kt lines ~55-62]; either make them `internal` and reuse, or duplicate. Decoding must reject an unknown type (anything but `USER`/`CAT`) with `IllegalArgumentException` (maps to 400 in this codebase: `PhotoKind.fromPathSegment(type) ?: throw IllegalArgumentException("Unknown photo type")` in `AdminModerationController`). Invalid `photoType` query value: exact, case-sensitive `user`|`cat`, otherwise `IllegalArgumentException("Unknown 'photoType' value")`.

Accepted limitation (document in the KDoc): the open-report count is live, so a report resolved between two page fetches can move a row; the keyset still never returns a row twice within a stable sort, but a row whose count changed may be skipped or seen late. Same trade-off Phase 22 accepted.

### Pattern 3: V31 migration, entities, confirm paths

**Migration (recommended; names are Claude's discretion):**
```sql
-- Phase 23 (Photo Review Queue). Flyway applies this file; the default test profile builds the schema from the
-- entities (create-drop), so the CHECKs and partial indexes below are proven only by the Flyway upgrade test.
ALTER TABLE user_photos
    ADD COLUMN review_status         VARCHAR(16) NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN reviewed_at           TIMESTAMPTZ,
    ADD COLUMN reviewed_by_admin_id  UUID REFERENCES admins(id);
ALTER TABLE cat_photos  -- same three columns
...
ALTER TABLE user_photos ADD CONSTRAINT chk_user_photos_review CHECK (
    review_status IN ('PENDING_REVIEW', 'APPROVED')
    AND (review_status = 'APPROVED' OR (reviewed_at IS NULL AND reviewed_by_admin_id IS NULL)));
-- (same for cat_photos)
CREATE INDEX idx_user_photos_review_pending ON user_photos (created_at, id) WHERE review_status = 'PENDING_REVIEW';
CREATE INDEX idx_cat_photos_review_pending  ON cat_photos  (created_at, id) WHERE review_status = 'PENDING_REVIEW';
```
- **The default IS the backfill.** `ADD COLUMN ... NOT NULL DEFAULT 'APPROVED'` assigns APPROVED to every existing row of every status including REMOVED and PENDING, satisfying D-03 with no `UPDATE`, no table rewrite on PostgreSQL 11+ (constant default is a catalog change) [ASSUMED: PG 16 behaviour from training knowledge; the project runs PG16 per AGENTS.md]. No row can be PENDING_REVIEW after the migration, so the queue starts empty. Legacy rows keep `reviewed_at`/`reviewed_by_admin_id` NULL ("approved by migration"); the CHECK above allows that because APPROVED rows may have any reviewer fields.
- `reviewed_by_admin_id` FK follows V29's `removed_by_admin_id UUID REFERENCES admins(id)` [VERIFIED: V29].
- Removed (REMOVED) rows keep whatever `review_status` they had; the queue excludes them by `status = 'ACTIVE'` (D-03). They stay in the partial index; negligible.
- Existing guard: V29 comment states "All columns are nullable and nothing is backfilled" for removal; V31 is the opposite (backfill by default), call it out in the SQL comment.

**Entities:** add to both `UserPhoto` and `CatPhoto` (same style as the removal columns, [VERIFIED: UserPhoto.kt:57-71]):
```kotlin
@ColumnDefault("'APPROVED'")
@Column(name = "review_status", nullable = false, length = 16)
var reviewStatus: String = PhotoReviewStatus.APPROVED,
@Column(name = "reviewed_at") var reviewedAt: Instant? = null,
@Column(name = "reviewed_by_admin_id") var reviewedByAdminId: UUID? = null
```
with `object PhotoReviewStatus { const val PENDING_REVIEW = "PENDING_REVIEW"; const val APPROVED = "APPROVED" }` beside `PhotoStatus`. Kotlin `plugin.jpa` + `plugin.spring` are enabled [VERIFIED: build.gradle.kts:4-6] so the added constructor params with defaults are fine; the entity constructors are called positionally nowhere that matters (`UserPhoto(user=..., s3Key=..., displayOrder=..., contentType=..., status=...)` uses named args in `PhotoService`/`CatPhotoService`).

**Confirm paths:** in `PhotoService.confirmUpload` and `CatPhotoService.confirmUpload`, next to `photo.status = "ACTIVE"` [VERIFIED: PhotoService.kt:114, CatPhotoService.kt:117] add `photo.reviewStatus = PhotoReviewStatus.PENDING_REVIEW`. Nothing else in those services changes; `listPhotos`, `reorderPhotos` and discovery filter on `status == "ACTIVE"` only, so visibility is unchanged (D-14, success criterion 1). Do not touch `requestUploadUrl`: a PENDING row keeps the APPROVED default and is never queued.

**Seed helpers:** `ModerationTestSupport.seed(...)` currently inserts a fixed column list without `review_status`; it keeps working because of `@ColumnDefault`. Add an optional `reviewStatus` parameter (default `"APPROVED"`) for queue tests rather than editing every caller.

### Pattern 4: Cached gauge (Micrometer 1.16.5 on Boot 4.0.6)

**Convention for jobs** [VERIFIED: PendingPhotoCleanupJob.kt, PhotoQuarantineSweeper.kt, application.yml, src/test/resources/application.yml]:
- Jobs are plain `@Component`s in `common/scheduling`; `SchedulingConfig` (`@Configuration @EnableScheduling`) lives in `PendingPhotoCleanupJob.kt`.
- `@Scheduled(initialDelayString = "\${app.photos.<key>:<default>}", fixedDelayString = "\${app.photos.<key>:<default>}")` (fixedDelay, never cron). The quarantine sweeper's quoted form: `initialDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}", fixedDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}"`.
- Body is `try { ... } catch (e: Exception) { log.warn("... failed") }` with no exception message in the log; the unit of work is a public `xxxOnce()` method that tests call directly (`sweeper.sweepOnce()`).
- No `@ConditionalOnProperty` on these jobs; they always run. The test `application.yml` neutralises timing instead: `app.photos.quarantine-sweep-interval-ms: 86400000`. Do the same for the new key(s) (set to `86400000` in `src/test/resources/application.yml`, which fully replaces the main file on the test classpath).
- Config documented in `docs/CONFIGURATION.md` (env var table row + a section) and placed in `application.yml` under `app.photos` with an env placeholder, e.g. `review-queue-refresh-interval-ms: ${PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS:30000}`.

**Micrometer rules** [CITED: https://docs.micrometer.io/micrometer/reference/concepts/gauges.html — "All of the different forms of creating a gauge maintain only a weak reference to the object being observed" and "It is your responsibility to hold a strong reference to the state object that you are measuring with a Gauge"]. Hold the four `AtomicLong`s as `private val` fields of the singleton job bean, never as locals or `registry.gauge(name, AtomicLong())` results that nothing else references. Docs also say never use primitive/`java.lang` wrapper numbers (immutable).

```kotlin
// Source: pattern per Micrometer gauges docs (builder with state object + ToDoubleFunction); new for Phase 23
@Component
class PhotoReviewQueueDepthJob(
    registry: MeterRegistry,
    private val queryService: PhotoReviewQueueQueryService
) {
    private val log = LoggerFactory.getLogger(PhotoReviewQueueDepthJob::class.java)
    private val depth: Map<Pair<String, Boolean>, AtomicLong> =       // strong refs live here
        listOf("user", "cat").flatMap { t -> listOf(true, false).map { r -> (t to r) } }
            .associateWith { AtomicLong(0) }

    init {
        depth.forEach { (key, value) ->
            Gauge.builder("photo.review.queue.depth", value) { it.get().toDouble() }
                .description("Photos visible but not yet reviewed by an admin")
                .tag("type", key.first).tag("reported", key.second.toString())
                .register(registry)
        }
    }

    @Scheduled(initialDelayString = "\${app.photos.review-queue-refresh-interval-ms:30000}",
               fixedDelayString = "\${app.photos.review-queue-refresh-interval-ms:30000}")
    fun refresh() { try { refreshOnce() } catch (e: Exception) { log.warn("Photo review queue depth refresh failed") } }

    fun refreshOnce() {                                    // tests call this directly
        val counts = queryService.depthCounts()            // ONE grouped SQL: (photo_type, reported) -> count
        depth.forEach { (key, atom) -> atom.set(counts[key] ?: 0L) }   // missing group = 0, never stale
    }
}
```
- One grouped query (`SELECT photo_type, (open_count > 0) AS reported, COUNT(*) FROM (<same q/oc CTE>) GROUP BY 1, 2`) satisfies "whether the count queries use one grouped query" discretion. Reuse the same CTE fragments from `PhotoReviewQueueSql` so the metric can never disagree with the queue.
- Zero-fill every missing group, otherwise a drained queue would keep the last non-zero value.
- On failure keep the previous values (do not zero them) and log the fixed message only.
- Gauge reads 0 until the first refresh; with `initialDelay` equal to the interval that is 30 s after boot. If that matters, use a smaller initial delay (a second `@Value` placeholder, e.g. `app.photos.review-queue-refresh-initial-delay-ms:5000`) and set both to `86400000` in the test yml. Planner picks; recommend the second placeholder.
- Multiple instances each compute the same DB-wide value; sum across instances would double count (document: scrape one instance or take max).

### Pattern 5: Actuator wiring and security (D-13)

**Evidence of the current state:**
- Main and test `application.yml` both contain exactly `management.endpoints.web.exposure.include: health` [VERIFIED: both files read]. Docs say the same: "Only the `health` endpoint is exposed." [VERIFIED: docs/CONFIGURATION.md Actuator section].
- User chain (`SecurityConfig`, `@Order(2)`): `it.requestMatchers("/actuator/health").permitAll()` ... `it.anyRequest().authenticated()` [VERIFIED: SecurityConfig.kt]. So any other exposed actuator path would be readable by **every authenticated end user**.
- Existing guard test: `should not expose info endpoint` expects `/actuator/info` anonymous -> `isUnauthorized` [VERIFIED: HealthEndpointIntegrationTest.kt:101-104]; keep it green.
- Admin chain (`AdminSecurityConfig`, `@Order(1)`) is `.securityMatcher("/api/admin/**")` with `anyRequest().hasRole("ADMIN")` and an inline `AdminJwtAuthenticationFilter` that is deliberately not a bean [VERIFIED: AdminSecurityConfig.kt, AdminJwtAuthenticationFilter.kt].
- The user `JwtAuthenticationFilter` is servlet-registered on every path and its `shouldNotFilter` skips `/api/admin` explicitly; its comment states "This servlet-registered copy runs on every path, so it must keep skipping them: an operator token is not a user token and a stale Bearer header must not answer 401 here." [VERIFIED: JwtAuthenticationFilter.kt]. `RateLimitFilter` is registered only for `/api/auth/*`, `/api/waitlist`, `/api/admin/*` [VERIFIED: RateLimitFilter.kt registration line].
- `MetricsEndpoint` response shape [CITED: https://docs.spring.io/spring-boot/api/rest/actuator/metrics.html]: `GET /actuator/metrics/{name}` returns `name`, `measurements[].statistic` (`VALUE` for a gauge), `measurements[].value`, `availableTags`; drill-down via repeated `?tag=name:value`.

**Recommended minimal wiring (three edits + docs), all required together:**
1. `application.yml` (main and test): `include: health,metrics`.
2. `AdminSecurityConfig`: `.securityMatcher("/api/admin/**", "/actuator/metrics/**")` (also the bare `/actuator/metrics`, which lists meter names, so add `"/actuator/metrics"` too). The existing `anyRequest().hasRole("ADMIN")` then protects it; the public-auth POST permit list does not match it. The admin `AdminCorsPolicy` source only registers `/api/admin` mappings, so browsers get no CORS for actuator; fine for operators/curl.
3. `JwtAuthenticationFilter.shouldNotFilter`: add `path == "/actuator/metrics" || path.startsWith("/actuator/metrics/")` so an admin Bearer token is not answered 401 by the user filter before the admin chain sees it. (Verify with a test; Phase 19 pitfall.)
4. Optional belt-and-braces: in the user chain add `it.requestMatchers("/actuator/**").denyAll()` after the `/actuator/health` permitAll, mirroring the existing `/api/admin/**` `denyAll` backstop, so a future `include` change cannot leak an endpoint to end users. Check that `/actuator/info` still returns 401 not 403 for anonymous (the existing test expects 401; `denyAll` on an anonymous request goes through the authentication entry point, which is 401 here, but confirm).

**Tests required for this wiring** (security regression, not optional): anonymous -> 401; end-user token -> not 200 (401 or 403); live admin token -> 200 and body `measurements[0].value` equals the cached value; `/actuator/health` unchanged for anonymous.

Rate limit: actuator requests are not throttled (filter not registered there); the admin session lookup per request is the only cost. Acceptable; note it.

### Pattern 6: Approve (mirror `PhotoRemovalService` + `AdminModerationActions.removePhoto`)

Verified semantics to copy [VERIFIED: PhotoRemovalService.kt, AdminModerationActions.kt, AdminAuditService.kt]:
- Row lock load: `userPhotoRepository.findByIdForUpdate(photoId)` / `catPhotoRepository.findByIdForUpdate(photoId)` (`PESSIMISTIC_WRITE`) so concurrent approve/remove serialize; unknown id -> `ResourceNotFoundException("Photo not found")` (404); an id of the other type is simply absent (404).
- Rules in one place (like `transition`): `REMOVED` -> **409** via `AdminConflictException(code, message)` [VERIFIED signature: `class AdminConflictException(val code: String, message: String) : RuntimeException(message)`, Exceptions.kt:74; handled by `GlobalExceptionHandler.handleAdminConflict`]; recommended code `PHOTO_REMOVED`. Any other non-ACTIVE (a PENDING upload) -> 409 `PHOTO_NOT_ACTIVE` (the same code Phase 21 uses, `throw AdminConflictException("PHOTO_NOT_ACTIVE", "Photo is not active")`). ACTIVE + already `APPROVED` -> no-op `applied=false`. ACTIVE + `PENDING_REVIEW` -> set `APPROVED`, `reviewedAt = clock.instant()`, `reviewedByAdminId = adminId`.
- Check REMOVED before the PENDING-status rule because a removed row is also non-ACTIVE (D-08 asks 409 on REMOVED explicitly).
- Wrapper `AdminPhotoReviewActions.approvePhoto(principal, kind, photoId, reason: String?, meta)` is `@Transactional`, calls the service, returns early without audit when `!applied`, otherwise `auditService.record(action = AdminAuditAction.PHOTO_APPROVED, outcome = AdminAuditOutcome.SUCCESS, actorAdminId = principal.adminId, meta = meta, targetType = kind.auditTargetType, targetId = photoId.toString(), reason = reason?.trim()?.takeIf { it.isNotEmpty() }, details = "ownerUserId=...")`. `record` is `Propagation.MANDATORY`, `reason` is nullable (`reason: String? = null`), `targetType` is truncated to 32 and `targetId` to 64 [VERIFIED: AdminAuditService.kt]. No notice is sent to the owner (approval is silent; not in any decision).
- `AdminAuditAction` currently ends `... PHOTO_REMOVED, REPORT_CLAIMED, REPORT_RELEASED, REPORT_TAKEN_OVER, REPORT_RESOLVED, REPORT_DISMISSED, REPORTER_REVEALED` [VERIFIED: AdminAuditAction.kt:13-43]. Add `PHOTO_APPROVED` (recommended name; discretion). `admin_audit_log.action` is `VARCHAR(64)` with no CHECK on action values [VERIFIED: V26 grep: only `chk_admin_audit_outcome` and `chk_admins_*` constraints], so no migration needed for it.
- Controller: `@PostMapping("/photos/{type}/{photoId}/approve")`, `@RequestBody(required = false)` optional `ApprovePhotoRequest(@field:Size(max = 1000) val reason: String? = null)`, `PhotoKind.fromPathSegment(type) ?: throw IllegalArgumentException("Unknown photo type")`, response `ApprovePhotoResponse(photoId, status="APPROVED", applied)` (shape mirrors `RemovePhotoResponse(photoId, status, applied)` [VERIFIED: AdminModerationDtos.kt:92]). Principal via `@AuthenticationPrincipal principal: AdminPrincipal`, meta via `metaResolver.from(request)` as in `AdminModerationController`.
- Approve does not touch reports (D-10) and is not blocked by open reports.

### Anti-Patterns to Avoid
- **Reading review state in any user-facing reader.** D-14: visibility must not depend on `review_status`.
- **Adding `metrics` to `include` without moving it behind the admin chain.** Leaks to all users.
- **A gauge whose supplier queries the DB** (violates D-12) or whose state object is only weakly reachable (gauge silently disappears).
- **`:photoType IS NULL OR ...` parameters** (untyped NULL) and any SQL built by string-concatenating request values.
- **Backfilling with `UPDATE` on both tables** when the column default already does it.
- **Auto-resolving or touching `reports`** in approve/remove (D-10).
- **Returning reporter fields** or reporter counts per photo beyond `openReportCount` (Phase 22 D-14).

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Keyset cursor encoding | A new ad-hoc format | Copy `ReportGroupCursor` shape (base64url, `v1:`, fixed error text) | Already reviewed for echo/injection and micros precision |
| Row locking / idempotent transition | Manual version checks | `findByIdForUpdate` (`PESSIMISTIC_WRITE`) + transition helper | Proven race behaviour in Phase 21 |
| In-transaction audit | Separate audit write after commit | `AdminAuditService.record` (MANDATORY propagation) | Rolls back with the mutation |
| Metric exposition | Custom JSON endpoint or Prometheus dependency | `MeterRegistry` + Boot `/actuator/metrics` | D-13 |
| Admin authentication for the metric | Basic auth / API key for actuator | Order-1 admin chain (`ROLE_ADMIN`, live session lookup) | Single trust boundary, already tested |
| Test schema defaults | Editing all seeds | `@ColumnDefault` on entities | Keeps `create-drop` schema equal to Flyway |

**Key insight:** every hard part (cursor, SQL parameter hygiene, lock + audit, scheduled job, docs consistency) already exists in a reviewed form; the risk is in the seams (test schema defaults, actuator exposure, docs-consistency tests), not in new algorithms.

## Common Pitfalls

### Pitfall 1: `create-drop` test schema has no DB defaults
**What goes wrong:** `NOT NULL review_status` without a default makes `ModerationTestSupport.seed` and `AdminAuditIntegrationTest:246` (`INSERT INTO user_photos (id, user_id, s3_key, display_order, content_type, file_size_bytes, status, created_at)`) fail with a not-null violation, in dozens of Phase 21/22 tests.
**Why:** test yml sets `ddl-auto: create-drop` and `flyway.enabled: false` [VERIFIED: src/test/resources/application.yml]; V30's own header comment says the same.
**How to avoid:** `@ColumnDefault("'APPROVED'")` on both entity fields; run the whole `moderation` + `admin` test packages after the entity change.
**Warning signs:** `null value in column "review_status"` in unrelated tests.

### Pitfall 2: Metrics endpoint readable by end users
**What goes wrong:** exposing `metrics` leaves it behind `anyRequest().authenticated()` of the user chain.
**How to avoid:** Pattern 5 (admin chain match + user filter skip + tests with a user token).
**Warning signs:** a user JWT gets 200 from `/actuator/metrics`.

### Pitfall 3: Admin token answered 401 by the user filter
**What goes wrong:** after widening the admin `securityMatcher`, an admin Bearer token to `/actuator/metrics/...` gets 401 because the servlet-registered user `JwtAuthenticationFilter` runs first and cannot validate it.
**How to avoid:** extend `shouldNotFilter` as above and assert it.

### Pitfall 4: Gauge garbage collected
**What goes wrong:** gauge reports for a while then vanishes / NaN. **How to avoid:** `AtomicLong`s as bean fields (Pattern 4) [CITED: Micrometer gauges doc].

### Pitfall 5: `MeterRegistry` in `@SpringBootTest`
**What goes wrong:** Boot 4 states "Regardless of your classpath, meter registries, except the in-memory backed, are not auto-configured when using `@SpringBootTest`" [CITED: Spring Boot testing reference]. It implies the in-memory registry is still present but the page never says it outright, and `/actuator/metrics` through `MockMvc` additionally needs the endpoint auto-config active in the test context.
**How to avoid:** Wave 0 spike test: autowire `MeterRegistry`, assert the bean exists and that `GET /actuator/metrics` through `MockMvc` (admin token) returns 200 once `metrics` is exposed. If the registry is absent, add `@AutoConfigureMetrics` (`org.springframework.boot.micrometer.metrics.test.autoconfigure`, artifact `spring-boot-micrometer-metrics-test`) to the metric tests only, after a legitimacy check [CITED same page]. Also note the global registry is off by default in tests, so always read the injected `MeterRegistry`, never `Metrics.globalRegistry`.

### Pitfall 6: Scheduled job firing during tests
**What goes wrong:** with a 30 s interval a refresh can run mid-test and race `TRUNCATE` in `BaseIntegrationTest.cleanDatabase`, or overwrite atomics a test set. **How to avoid:** set the new interval keys to `86400000` in the test yml (the sweeper's convention) and drive `refreshOnce()` directly.

### Pitfall 7: Docs-consistency tests fail the build
`AdminDocsConsistencyTest` fails when: an admin route exists in docs but not in its `ADMIN_ROUTES` list (or vice versa); `docs/openapi.yaml` lacks the `operationId`; a new audit action is not a backticked token in `docs/CONFIGURATION.md`; the audit list `action` query parameter enum in `openapi.yaml` lacks `PHOTO_APPROVED`; an admin operation lacks `adminBearer`. [VERIFIED: AdminDocsConsistencyTest.kt]. Required edits: add `"get" to "/api/admin/photos/review-queue"` and `"post" to "/api/admin/photos/{type}/{photoId}/approve"` to `ADMIN_ROUTES`; openapi operations (e.g. `listPhotoReviewQueue`, `approvePhoto`) with `security: - adminBearer: []`, parameters (`$ref: '#/components/parameters/photoType'` exists for the path segment, with `name: type`, `in: path`; the new query parameter is a different thing, define inline as `photoType` query), schemas, `PHOTO_APPROVED` in the audit `action` enum; `docs/CONFIGURATION.md` section plus `` `PHOTO_APPROVED` `` token plus env-var row; update the Actuator section and `docs/ARCHITECTURE.md` / `docs/API.md` mentions. The expected-schema list in `the admin schemas are defined` is a minimum, extending it with the new schemas is recommended.

### Pitfall 8: Untyped NULL / timestamp mapping
Reuse the four-variants (here six) constant-SQL approach; bind cursor values with explicit `CAST(... AS ...)`; map `Instant|OffsetDateTime|Timestamp`.

### Pitfall 9: Upload-time ordering skew
`created_at` is set when the presigned URL is requested [VERIFIED: PhotoService.requestUploadUrl creates the row; `createdAt: Instant = Instant.now()` default in entity]. Expose it as `uploadedAt` but document it. Do not add `activated_at` (not in scope, no decision).

### Pitfall 10: Cat profile deleted / photo deleted by owner while in the queue
Owner `deletePhoto` hard-deletes the row; approve then returns 404 and the queue simply omits it. Cat profile delete cascades. No special handling; add one test for 404 after owner delete.

## Code Examples

### Approve rules (service)
```kotlin
// Source: pattern of PhotoRemovalService.transition (VERIFIED), adapted
private fun transition(photoId: UUID, ownerUserId: UUID, status: String, review: String, mark: () -> Unit): ApproveOutcome {
    if (status == PhotoStatus.REMOVED) throw AdminConflictException("PHOTO_REMOVED", "Photo is removed")
    if (status != PhotoStatus.ACTIVE) throw AdminConflictException("PHOTO_NOT_ACTIVE", "Photo is not active")
    if (review == PhotoReviewStatus.APPROVED) return ApproveOutcome(photoId, ownerUserId, applied = false)
    mark()
    return ApproveOutcome(photoId, ownerUserId, applied = true)
}
```

### Admin chain widening (Pattern 5)
```kotlin
// AdminSecurityConfig.kt - was: .securityMatcher("/api/admin/**")
.securityMatcher("/api/admin/**", "/actuator/metrics", "/actuator/metrics/**")
```
```kotlin
// JwtAuthenticationFilter.shouldNotFilter - add alongside the /api/admin skip
path == "/actuator/metrics" || path.startsWith("/actuator/metrics/") ||
```

### Metric assertion in a test
```kotlin
meterRegistry.get("photo.review.queue.depth").tags("type", "user", "reported", "true").gauge().value()
mockMvc.perform(get("/actuator/metrics/photo.review.queue.depth?tag=type:user")
    .header("Authorization", support.bearer(acting.token)))
    .andExpect(status().isOk).andExpect(jsonPath("$.measurements[0].statistic").value("VALUE"))
```
(`measurements[].statistic` `VALUE` [CITED: Boot actuator metrics API]. The `tag=type:user` query form is quoted from the same page.)

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| Boot 3: metrics classes in `spring-boot-actuator-autoconfigure` | Boot 4 modules `spring-boot-micrometer-metrics` etc.; test support `@AutoConfigureMetrics` in `spring-boot-micrometer-metrics-test` | Boot 4.0 | Import packages for tests differ; main code only needs `io.micrometer.core.instrument.*` |
| `@WebMvcTest`-style test packages | `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc` | Boot 4 | Already used in this repo [VERIFIED: tests] |
| Jackson 2 `com.fasterxml` | `tools.jackson.databind.ObjectMapper` in tests | Boot 4 | Already used [VERIFIED: tests] |

**Deprecated/outdated:** none relevant.

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT 'const'` is a metadata-only change on PG 16 (no rewrite, no long lock) | Pattern 3 | Brief table lock on a large `user_photos`; acceptable for this app size, still flag for deploy |
| A2 | The in-memory `MeterRegistry` is present in `@SpringBootTest` contexts and `/actuator/metrics` is served through `MockMvc` when exposed | Pitfall 5, Validation | Metric tests need `@AutoConfigureMetrics` (+ a test dependency); resolved by the Wave 0 spike |
| A3 | `/actuator/**` `denyAll` in the user chain returns 401 (not 403) for anonymous requests, keeping `should not expose info endpoint` green | Pattern 5 step 4 | One existing test asserts the status; verify before adopting the optional backstop |
| A4 | No EXPLAIN/perf measurement of the UNION + LEFT JOIN query; fine for queue sizes bounded by reviewer throughput | Pattern 1 | Slow queue page if the backlog grows to hundreds of thousands (not expected: starts empty) |
| A5 | Approval needs no owner notification | Pattern 6 | None of the locked decisions mention a notice; if product wants one, it is a new decision |
| A6 | Recommended names (`PHOTO_APPROVED`, `PHOTO_REMOVED` conflict code, `uploadedAt`, config key `app.photos.review-queue-refresh-interval-ms`, env `PHOTO_REVIEW_QUEUE_REFRESH_INTERVAL_MS`) | throughout | Discretion items per CONTEXT.md; cosmetic |
| A7 | Rendition fields should be storage keys, not URLs: the codebase has no URL builder and returns keys (`OwnerPhotoResponse(s3Key, thumbnailS3Key)`), and the bucket has a public-read policy (`setPublicReadPolicy` in `StorageService`) | Pattern 1 / Open Questions | Admin panel may expect absolute URLs; D-07 says "rendition URLs" |

## Open Questions (RESOLVED)

> All four resolved at plan-phase 2026-12-16: Q1 admin-chain HTTP exposure adopted; Q2 user confirmed storage keys (CONTEXT D-07 amended); Q3 accepted; Q4 two config keys adopted.

1. **(RESOLVED: admin-chain exposure) Should the metric be readable over HTTP at all, and by admin JWT?**
   - What we know: only `health` is exposed; any other exposed path would be user-readable; the admin chain is the safe boundary; a Prometheus scraper cannot do TOTP login (irrelevant now, no Prometheus dependency).
   - What's unclear: whether operators will read `/actuator/metrics/...` with an admin token, or only via a future scraper.
   - Recommendation: implement Pattern 5 (admin-chain exposure). If the owner prefers the smallest change, ship the `MeterRegistry` meter only and document that HTTP exposure is a follow-up; this still meets "exposed as a metric" at the Micrometer level but is weaker operationally.
2. **(RESOLVED: user confirmed storage keys) Rendition URLs vs keys (D-07).** Recommend returning `s3Key`, `thumbnailS3Key`, `mediumS3Key` exactly like existing DTOs; the panel resolves them against the public bucket. Confirm if absolute URLs are wanted (would need a new public base URL config key).
3. **(RESOLVED: accepted) `uploadedAt` semantics.** `created_at` is presign time; accepted (Pitfall 9).
4. **(RESOLVED: two keys) Initial-delay key.** One interval key, or two (interval + short initial delay) so the gauge is correct soon after boot. Recommend two.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 | build/test | yes | OpenJDK 17.0.21.1 [VERIFIED: `java -version`] | — |
| Podman | Testcontainers | yes | 5.8.10; postgis + minio containers up [VERIFIED: `podman --version`, `podman ps`] | — |
| Docker CLI | — | no (`docker: command not found`) | — | Not needed; project uses Podman (AGENTS.md) and `build.gradle.kts` auto-configures the socket per docs/TESTING.md |
| Gradle wrapper | build | yes (`gradlew` present) | — | — |
| Prometheus | — | not needed | — | D-13 forbids adding it |

**Missing dependencies with no fallback:** none.

## Validation Architecture

(`workflow.nyquist_validation` is `true` in `.planning/config.json` [VERIFIED].)

### Test Framework
| Property | Value |
|----------|-------|
| Framework | JUnit 5 via `spring-boot-starter-test` + `spring-boot-starter-webmvc-test`, MockK 1.13.11, Awaitility, Testcontainers 1.20.6 (Postgres `imresamu/postgis:16-3.4-alpine`, MinIO) [VERIFIED: build.gradle.kts:58-64, BaseIntegrationTest.kt] |
| Config file | `src/test/resources/application.yml` (replaces main yml; `create-drop`, Flyway off) |
| Quick run command | `./gradlew test --tests "com.catspell.api.admin.photo.*"` |
| Full suite command | `./gradlew test` |

Conventions to follow: extend `BaseIntegrationTest` (truncates every public table before each test), `@SpringBootTest @AutoConfigureMockMvc @Import(AdminTestConfig::class)`, admin token via `support.authenticated("x@example.com")` -> `AdminSeed.token`, header `support.bearer(token)`, `MutableClock` anchored at `ADMIN_TEST_ANCHOR` (reset in `@BeforeEach` via `support.resetClock()`), JDBC seeding via `ModerationTestSupport` / `ReportTriageTestSupport` (`seedReport(reportedId, photoType = "USER", photoId = ...)`), real upload flow via `SanctionTestSupport.addUserPhoto`, races via `ReportTriageTestSupport.race(...)` (max 3 threads, Hikari pool 4). Flyway-real tests do NOT extend `BaseIntegrationTest` and create private databases (pattern of `ReportsV30MigrationTest` / `ReportsV30UpgradeTest`).

### Phase Requirements to Test Map
| Req ID | Behavior | Test Type | Automated Command | File Exists? |
|--------|----------|-----------|-------------------|-------------|
| PHOTO-02 / D-03 | V31 on a V30 database with PENDING, ACTIVE and REMOVED rows in both tables: all rows APPROVED, none PENDING_REVIEW, queue empty; CHECK rejects `PENDING_REVIEW` with reviewer fields set and unknown status; both partial indexes exist in `pg_indexes` | Flyway upgrade (plain JUnit, private DB) | `./gradlew test --tests "*PhotoReviewV31UpgradeTest"` | Wave 0 |
| ADM-02 / D-01 | Boot with Flyway enabled and `ddl-auto=validate` accepts the new entity fields | integration | `./gradlew test --tests "*PhotoReviewV31MigrationTest"` | Wave 0 |
| ADM-02 / D-02, SC1 | After real upload + confirm, user and cat photos are `ACTIVE` + `PENDING_REVIEW`, visible via owner/discovery readers, and listed in the queue; a presigned-but-unconfirmed photo is absent | integration (MinIO) | `./gradlew test --tests "*PhotoReviewEntryIntegrationTest"` | Wave 0 |
| ADM-02 / D-04..D-07, SC2 | Queue lists both types; reported first (count desc), then `created_at` asc; RESOLVED reports ignored, IN_REVIEW counted; `photoType` filter; limit clamp; keyset paging visits every row exactly once through ties; bad cursor and bad `photoType` are 400 without echo; ACTIVE-only (PENDING and REMOVED excluded); no reporter fields in JSON; 401 without admin token | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` | Wave 0 |
| PHOTO-02 / D-08, SC3 | Approve: 200, `APPROVED` + `reviewed_at` (clock) + reviewer, one `PHOTO_APPROVED` audit row in same tx (target type `USER_PHOTO`/`CAT_PHOTO`); optional reason; repeat is no-op `applied=false` with no second audit row; REMOVED -> 409; PENDING-status -> 409 `PHOTO_NOT_ACTIVE`; unknown -> 404; wrong type segment -> 400; concurrent approvals produce one audit row; leaves the queue | integration | `./gradlew test --tests "*PhotoReviewApproveIntegrationTest"` | Wave 0 |
| ADM-02 / D-09, SC4 | Phase 21 remove on a queued photo removes it from the queue; no new route | integration | `./gradlew test --tests "*PhotoReviewQueueIntegrationTest"` (case) | Wave 0 |
| D-10 | Approve and remove leave the photo's reports' status untouched | integration | `./gradlew test --tests "*PhotoReviewApproveIntegrationTest"` (case) | Wave 0 |
| ADM-02 / D-11, D-12, SC2 | `refreshOnce()` sets four gauges from seeded data (zero-fill when empty, drained queue returns to 0), values equal queue contents; failure keeps previous value | integration | `./gradlew test --tests "*PhotoReviewQueueDepthIntegrationTest"` | Wave 0 |
| D-13 | `GET /actuator/metrics/photo.review.queue.depth?tag=type:user`: anon 401, end-user token not 200, admin token 200 with `VALUE`; `/actuator/health` anon still 200; `/actuator/info` anon still 401 | integration | `./gradlew test --tests "*PhotoReviewMetricsSecurityIntegrationTest"` plus existing `HealthEndpointIntegrationTest` | Wave 0 + existing |
| Docs | New routes in `ADMIN_ROUTES`, openapi operations/schemas, `PHOTO_APPROVED` in docs + audit enum filter, new env var documented | plain JUnit | `./gradlew test --tests "com.catspell.api.admin.AdminDocsConsistencyTest"` | exists, must be edited |
| Regression | Route sweeps pick up the new admin routes automatically via `AdminRouteDiscovery` (token isolation, rate limit, chain boundary tests) | integration | `./gradlew test --tests "com.catspell.api.admin.*"` | exists |

### Sampling Rate
- **Per task commit:** the single new test class touched (`--tests "*PhotoReview*"`).
- **Per wave merge:** `./gradlew test --tests "com.catspell.api.admin.*" --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.profile.*" --tests "com.catspell.api.cat.*" --tests "com.catspell.api.common.*"`.
- **Phase gate:** `./gradlew test` fully green before `/gsd-verify-work`.

### Wave 0 Gaps
- [ ] Spike: autowire `MeterRegistry` in a `@SpringBootTest` and hit `/actuator/metrics` through `MockMvc` with `metrics` exposed (resolves A2 before any metric test is written).
- [ ] `PhotoReviewV31UpgradeTest`, `PhotoReviewV31MigrationTest` (copy structure of `ReportsV30UpgradeTest` / `ReportsV30MigrationTest`).
- [ ] `ModerationTestSupport.seed*`: add optional `reviewStatus` and reviewer params (queue tests need PENDING_REVIEW rows); keep defaults so existing callers compile unchanged.
- [ ] A `PhotoReviewTestSupport` or additions for seeding photo reports (`ReportTriageTestSupport.seedReport(... photoType = "USER", photoId = id)` already supports it).
- [ ] Edit `AdminDocsConsistencyTest.ADMIN_ROUTES` and `docs/openapi.yaml` together with the controller (otherwise the existing test breaks).
- [ ] Test yml: `include: health,metrics` and `86400000` for the new refresh keys.

## Security Domain

(`security_enforcement` is `true`, ASVS level 1 in config [VERIFIED: .planning/config.json].)

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | yes (inherited) | Admin JWT + live session lookup per request (`AdminJwtAuthenticationFilter`); no new login surface |
| V3 Session Management | inherited | Phase 19 admin sessions |
| V4 Access Control | yes | Order-1 admin chain `hasRole("ADMIN")` for the queue, approve and (new) `/actuator/metrics`; user tokens rejected; fail-closed backstop |
| V5 Input Validation | yes | Exact `type` / `photoType` matching, UUID path variable, `limit` clamp 1..200, opaque cursor decoded with fixed error text, reason `@Size(max = 1000)`, bound parameters only in SQL |
| V7 Error handling / logging | yes | Fixed error messages never echo input; job logs fixed text only; audit row per approve |
| V8 Data protection | yes | No reporter identity in queue rows; only `openReportCount` |
| V14 Configuration | yes | Actuator exposure limited to `health,metrics`; metrics behind admin chain; no Prometheus endpoint |

### Known Threat Patterns for this stack

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Metric endpoint readable by end users | Information disclosure | Claim `/actuator/metrics/**` in the admin chain; test with a user token |
| SQL injection via cursor / photoType | Tampering | Constant SQL fragments + bound, cast parameters (Phase 22 pattern) |
| Cursor tampering to enumerate | Information disclosure | Cursor only repositions inside an admin-only list; decode rejects malformed input |
| Concurrent approve vs remove | Tampering / race | `PESSIMISTIC_WRITE` row lock, REMOVED rechecked after lock |
| Approve without accountability | Repudiation | `PHOTO_APPROVED` audit row, same transaction, actor from `AdminPrincipal` only |
| Reporter de-anonymization via queue | Information disclosure | No reporter fields; count only; `reports` read only through aggregate |
| Oversized page / DoS | DoS | `limit.coerceIn(1, 200)`, size+1 paging, admin-API rate limit (`/api/admin/*` bucket) |
| Metric endpoint scraping load | DoS | Gauges read atomics; no DB per scrape (D-12) |

## Sources

### Primary (HIGH confidence) — read this session
- Repository: `23-CONTEXT.md`, `PhotoService.kt`, `CatPhotoService.kt`, `UserPhoto.kt`, `CatPhoto.kt`, `PhotoRemovalService.kt`, `AdminModerationActions.kt`, `AdminModerationController.kt` (remove route), `AdminAuditService.kt`, `AdminAuditAction.kt`, `PhotoKind.kt`, `Report.kt`, `ReportStatus.kt`, `ReportQueueQueryService.kt`, `ReportGroupSql.kt`, `ReportQueueDtos.kt`, `AdminReportQueueController.kt`, `SecurityConfig.kt`, `AdminSecurityConfig.kt`, `JwtAuthenticationFilter.kt`, `AdminJwtAuthenticationFilter.kt`, `RateLimitFilter.kt` (registration), `PendingPhotoCleanupJob.kt`, `PhotoQuarantineSweeper.kt`, both `application.yml`, `build.gradle.kts`, migrations V4/V5/V6/V7/V26/V29/V30, `AdminDocsConsistencyTest.kt`, `SanctionDocsConsistencyTest.kt`, `AdminRouteDiscovery.kt`, `BaseIntegrationTest.kt`, `ReportsV30MigrationTest.kt`, `ReportsV30UpgradeTest.kt`, `ReportTriageTestSupport.kt`, `ModerationTestSupport.kt`, `AdminTestConfig.kt`, `HealthEndpointIntegrationTest.kt`, `docs/CONFIGURATION.md`, `docs/openapi.yaml` (remove route), Gradle cache poms for `spring-boot-starter-actuator` 4.0.6 / `spring-boot-starter-micrometer-metrics`.

### Secondary (MEDIUM confidence)
- https://docs.micrometer.io/micrometer/reference/concepts/gauges.html (weak reference rule, builder forms)
- https://docs.spring.io/spring-boot/api/rest/actuator/metrics.html (metrics endpoint shape, `tag=name:value`)
- https://docs.spring.io/spring-boot/reference/testing/spring-boot-applications.html (metrics in tests, `@AutoConfigureMetrics`)
- https://docs.spring.io/spring-boot/reference/actuator/metrics.html (MeterRegistry injection, `MeterBinder`)

### Tertiary (LOW confidence)
- Training knowledge: PostgreSQL metadata-only `ADD COLUMN ... DEFAULT` (A1).

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH, no new dependencies; versions read from the build and Gradle cache.
- Architecture: HIGH, direct mirrors of Phase 21/22 code that was read in full.
- Pitfalls: HIGH for repo-derived ones (test schema defaults, docs consistency tests, user filter skip); MEDIUM for Boot 4 test-time `MeterRegistry` availability (A2, gated by a spike).

**Research date:** 2026-12-16
**Valid until:** 30 days (stable stack; re-check only if Boot is upgraded)
