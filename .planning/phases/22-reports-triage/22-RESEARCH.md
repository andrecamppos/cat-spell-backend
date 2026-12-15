# Phase 22: Reports Triage - Research

**Researched:** 2026-12-15
**Domain:** Admin moderation queue on an existing Spring Boot 4 / Kotlin / JPA / PostgreSQL service (state machine, atomic claim, keyset-paginated grouped listing, audited reveal, photo reports)
**Confidence:** HIGH for in-repo findings (all read this session), MEDIUM for three Hibernate/PostgreSQL binding details tagged `[ASSUMED]` (a spike test in Wave 0 resolves them)

## Summary

Phase 22 is almost entirely an extension of code that already exists in this repository. No new library is needed: the `reports` table, `ReportService` (per-reporter `RateLimitBuckets`), `AdminAuditService` (MANDATORY-propagation audit writer), the admin JWT filter chain, the Phase 19 keyset-cursor pattern, `AdminConflictException` (409 with a machine-readable `code`), `PhotoKind` (`user`/`cat` path segments) and the Phase 21 `WarningService`/`SanctionService`/`PhotoRemovalService` are all in place. The work is: one Flyway migration (V30) that turns `reports` into a state machine and adds a photo reference, a triage service with conditional-UPDATE claim/release/takeover and lock-ordered resolve, a native-SQL grouped listing, an audited reveal, and a `POST /api/reports/photos` path that shares `ReportService`'s rate-limit bucket.

The single most expensive trap is not technical but structural: three existing tests are written to fail when a new mutating admin route is added without ceremony. `AdminAuditIntegrationTest` requires every mutating `/api/admin/**` route to appear in its coverage table and to reject a missing, blank or over-1000-char `reason` with 400 and write exactly one SUCCESS audit row per valid call; `AdminDocsConsistencyTest` requires every admin route to have an `operationId` in `docs/openapi.yaml` (and an exact match against a hard-coded `ADMIN_ROUTES` list) and every `AdminAuditAction` to appear as a backticked token in `docs/CONFIGURATION.md`. Consequence for the open "Claude's Discretion" item: **claim must require a `reason`** (otherwise the coverage test must be rewritten), and every new route needs a test-table entry whose single call produces exactly one audit row (bulk-resolve with one id satisfies this).

Concurrency is solved with PostgreSQL row semantics, not application locks: claim, release and takeover are single conditional `UPDATE ... WHERE status = ...` statements (READ COMMITTED re-evaluates the WHERE after the winner commits, so the loser sees 0 rows); resolve and bulk-resolve take `SELECT ... WHERE id IN (...) ORDER BY id FOR UPDATE` (pessimistic write, consistent lock order, no deadlock between overlapping bulks), validate every row, then mutate and audit, all in one transaction so any failure rolls back everything including audit rows.

**Primary recommendation:** Add V30 (status + claim + outcome + photo columns, nullable `reporter_id` with `ON DELETE SET NULL`), put triage in a new `com.catspell.api.admin.report` package that mirrors `AdminModerationActions` (one `@Transactional` method per mutation, audit row via `AdminAuditService.record`, injected `Clock`, `AdminPrincipal` from the JWT), implement claim/release/takeover as `@Modifying` conditional UPDATEs, resolve via lock-ordered `findAllByIdForUpdate`, the group queue as dynamic-but-constant native SQL with a `(-open_count, sort_at, reported_id)` row-value keyset, and the photo report as `ReportService.reportPhoto` so the same `reporterBuckets` instance is used.

## Project Constraints (from AGENTS.md)

No `./CLAUDE.md` exists; `AGENTS.md` is the equivalent. Directives the planner must honour: [VERIFIED: AGENTS.md, read from the system context this session]
- Containers are Podman, not Docker: `podman compose up -d`; never assume Docker. Tests: `./gradlew test` (Testcontainers starts its own Postgres + MinIO).
- Stack: Kotlin 2.4 / JVM 17, Spring Boot 4.0.6, PostgreSQL 16 + PostGIS 3.4, Flyway migrations.
- Custom config keys are bound with `@Value` / `@ConditionalOnProperty` only (no `@ConfigurationProperties`, no config-processor). IDE "Unknown property" warnings are cosmetic.
- `.planning/config.json` has `claude_md_path: ./.windsurf/rules`; no skills directories exist (`.claude/skills`, `.agents/skills` absent).
- Global user preference: concise answers, batch independent reads, avoid repeated scans.

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

**Resolve outcome & actions**
- **D-01:** Resolve is **record-only**. The admin runs the Phase 21 action (warn/suspend/ban/photo remove) through its own endpoint; resolve takes an `outcome` enum (e.g. `WARNED`, `SUSPENDED`, `BANNED`, `PHOTO_REMOVED`, `NO_ACTION`, `DISMISSED`) plus an optional link to the resulting sanction/warning id. Phase 21's `user_warnings.report_id` is the existing link for warnings.
- **D-02:** Dismiss is **not a 4th status**: it is `RESOLVED` with outcome `DISMISSED`, and requires a reason. Status set stays exactly `OPEN` / `IN_REVIEW` / `RESOLVED`.
- **D-03:** Bulk-resolve applies **one outcome + one reason to many report ids**, capped (planner picks, e.g. 100), **all-or-nothing** in one transaction with one audit row per report. Any invalid or already-resolved id fails the whole call (409).
- **D-04:** Resolve/dismiss (single and bulk) require the report to be `IN_REVIEW` **claimed by the calling admin** (409 otherwise).

**Claim lifecycle**
- **D-05:** Claim unit is a **single report** (atomic conditional `UPDATE ... WHERE status='OPEN'`; exactly one of two concurrent claimers wins, the loser gets 409). Stores claiming admin id and claimed_at.
- **D-06:** Claimer can **release** a report back to `OPEN`. Any admin can **take over a stale claim** (`IN_REVIEW` older than a configured TTL, planner picks default e.g. 4h). Release and takeover are audited with a reason.

**Grouped queue shape**
- **D-07:** Group list is ordered by **open-report count desc, then oldest open report**, with **keyset pagination** and a bounded page size (same style as Phase 19 D-11).
- **D-08:** Each group row returns reported-user summary, **counts per status**, latest report time, category counts, and distinct-reporter count. The `status` filter keeps groups that have >=1 report in that status. A separate per-user detail endpoint lists that user's reports (filterable by status).

**Photo reports (ADM-07)**
- **D-09:** New endpoint `POST /api/reports/photos` with `{photoType: user|cat, photoId, category, details, alsoBlock}`. `reports` table gains nullable `photo_type` + `photo_id`; the **reported user is derived server-side** from the photo owner (cat photo -> cat's owner). Photo reports land in the same queue and group under the owner.
- **D-10:** Reuses `ReportCategory`, the **same per-reporter rate-limit bucket** as `ReportService`, self-report (own photo) rejected with the same `SelfReportException`, no dedupe (Phase 14 D-04).
- **D-11:** Only `ACTIVE` photos are reportable; `REMOVED`/missing returns 404. Removing a photo later does **not** auto-resolve its reports; admins resolve them with outcome `PHOTO_REMOVED`.
- **D-12:** Reporter must be able to see the photo: existing block/interaction rules apply (blocked by the owner -> pretend-not-exist 404). No match/swipe requirement.

**Reporter reveal (RPT-03)**
- **D-13:** Reveal is **per report**: `POST /api/admin/reports/{id}/reveal-reporter` with mandatory `reason`, writes one audit row per call. No bulk or per-group reveal.
- **D-14:** Default lists/details contain **no reporter fields at all** (no id, email, pseudonym); only the distinct-reporter count at group level.
- **D-15:** Reveal on a report whose reporter was deleted/anonymized returns `reporter = null` and still writes the audit row (no 404).

**Cross-cutting**
- **D-16:** All admin mutations (claim, release, takeover, resolve, dismiss, bulk, reveal) write an `AdminAuditService` row in the same transaction with a mandatory reason (Phase 19 D-08/D-09), under `/api/admin/**` with admin JWT. Migrations continue after V29.

### Claude's Discretion
Table/column names, outcome enum final values, TTL default, bulk cap, page size, cursor format, DTO field names, error codes, migration layout, new `AdminAuditAction` names, whether claim needs a reason (reason on claim is optional unless planner finds consistency demands it), test layout.

### Deferred Ideas (OUT OF SCOPE)
None - discussion stayed within phase scope. (Reporter feedback and report anonymization remain out of scope per REQUIREMENTS.md.)
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| ADM-03 | Admin can list reports grouped by reported user and filter by status (`OPEN`, `IN_REVIEW`, `RESOLVED`). Legacy reports become `OPEN`. | V30 `status ... NOT NULL DEFAULT 'OPEN'`; native grouped SQL with `COUNT(*) FILTER` + row-value keyset; per-user detail via JPQL keyset; Flyway stepwise migration test proves legacy rows read `OPEN` |
| RPT-02 | Admin can claim a report atomically so two admins cannot take the same item. Resolving a report records the action taken. | `@Modifying` conditional UPDATE claim (0 rows -> 409); `outcome` + `outcome_ref_id` + `resolution_reason` columns; lock-ordered resolve; two-thread race test |
| RPT-03 | Admin can dismiss or bulk-resolve reports. The reporter's identity is shown to admins only as an audited reveal. | dismiss = RESOLVED/DISMISSED; bulk in one `@Transactional` with `findAllByIdForUpdate`; reporter-free DTOs + canary test; `reveal-reporter` writes `REPORTER_REVEALED` audit row |
| ADM-07 | A user can report a specific photo (user or cat), feeding the same queue. | `ReportService.reportPhoto` (shared bucket), ACTIVE-owner lookups on `UserPhotoRepository`/`CatPhotoRepository`, `InteractionPolicy.isHidden`, `reports.photo_type/photo_id` |
</phase_requirements>

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Report status machine (OPEN/IN_REVIEW/RESOLVED), claim/release/takeover/resolve | API / Backend (`admin.report` service) | Database (conditional UPDATE, row locks, CHECK) | Race safety must come from the database statement, not JVM state |
| Grouped queue + keyset pagination + counts | Database (native SQL aggregate) | API (cursor encode/decode, DTO assembly) | One aggregate pass; per-status counts via `FILTER` |
| Reporter reveal + audit | API / Backend | Database (audit row, same tx) | Identity read and its evidence row must commit together |
| Reporter hiding by default | API (DTO shape: no reporter fields) | — | Hide by omission in the type, not by nulling at runtime |
| Photo report intake | API / Backend (`ReportService`) | Database (photo owner lookup) | Owner derivation and rate limit are server-side; client never names the reported user |
| Admin authentication/authorization | API (admin filter chain `/api/admin/**`, order 1) | — | Already built (Phase 19); new routes inherit `hasRole("ADMIN")` |
| Documentation contract (openapi, CONFIGURATION.md) | Repo docs | Test (`AdminDocsConsistencyTest`) | Enforced by a test, so it is a delivery task, not an afterthought |

No browser, SSR or CDN tier is involved.

## Standard Stack

No new dependencies. Everything below is already on the classpath. [VERIFIED: build.gradle.kts dependency block read this session]

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| Spring Boot (web, data-jpa, security, validation) | 4.0.6 | Controllers, JPA repos, bean validation, admin chain | Project baseline [VERIFIED: AGENTS.md] |
| Hibernate ORM (via data-jpa) | Boot-managed (7.x) `[ASSUMED]` | JPQL, `@Lock`, `@Modifying`, native queries via `EntityManager` | Already used by `AuditQueryService`, `DiscoveryService` |
| Flyway (`flyway-core`, `flyway-database-postgresql`) | Boot-managed | V30 migration | Existing convention (V1-V29) |
| bucket4j-core | 8.10.1 | Per-reporter rate limit through the existing `RateLimitBuckets` | Already wrapped; do not add a second bucket store |
| Testcontainers (`postgresql`, `junit-jupiter`) | 1.20.6 | Real PostgreSQL + MinIO for every integration test | Existing `BaseIntegrationTest` |
| JUnit 5 + MockMvc (`spring-boot-starter-webmvc-test`) + mockk 1.13.11 | Boot-managed / 1.13.11 | Test stack | Existing convention |

### Supporting
| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| Caffeine | Boot-managed | Already behind `RateLimitBuckets` / `AccountAccessGate` | Nothing new; `AccountAccessGate.restrictedAmong` can flag restricted users in group rows |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| `EntityManager` native query for grouped list | jOOQ / `JdbcTemplate` | Neither is used in `src/main`; the project's DB access is JPA + `EntityManager` native/Criteria (`AuditQueryService`, `DiscoveryService`). Do not introduce a third access style. |
| `SELECT ... FOR UPDATE` resolve | One conditional UPDATE with `IN (:ids)` | UPDATE-with-IN gives no per-id failure reason and can deadlock on overlapping sets; lock-ordered SELECT first is deterministic. Claim/release/takeover are single-row, so conditional UPDATE is correct there. |
| Separate `claims` table | Columns on `reports` | Claim is 1:1 with the report and the audit log already records history; columns keep the atomic UPDATE a single statement. |

**Installation:** none. **Version verification:** not applicable (no packages added).

## Package Legitimacy Audit

No external packages are installed by this phase, so the `gsd-tools query package-legitimacy check` gate has no inputs. All libraries above are pre-existing dependencies read from `build.gradle.kts`.

**Packages removed due to [SLOP] verdict:** none
**Packages flagged as suspicious [SUS]:** none

## Architecture Patterns

### System Architecture Diagram

```
                      USER SIDE (app JWT, chain order 2)                       ADMIN SIDE (admin JWT, chain order 1, /api/admin/**)
 POST /api/reports        POST /api/reports/photos                    GET groups   GET group detail   POST claim|release|takeover|resolve|dismiss|bulk-resolve|reveal-reporter
        |                          |                                       |             |                         |
        v                          v                                       v             v                         v
  ReportController ---------> ReportService  (one reporterBuckets)    AdminReportController  (@AuthenticationPrincipal AdminPrincipal, @Valid body, metaResolver.from(request))
                               guard order (photo):                          |                         |
                               1 photo lookup (ACTIVE?) -> 404               v                         v
                               2 owner == reporter -> SelfReportException  ReportQueueQueryService   ReportTriageService (@Transactional per mutation)
                               3 interactionPolicy.isHidden -> 404          (read-only, native SQL     |  claim/release/takeover: conditional UPDATE (rows==0 -> 409)
                               4 rate-limit bucket -> 429                    + JPQL keyset)             |  resolve/bulk: findAllByIdForUpdate(sorted ids) -> validate all -> mutate
                               5 save Report(reported = owner,               |                          |  reveal: load reporter -> audit row (even when reporter null)
                                  photo_type, photo_id)                      |                          |  every path: AdminAuditService.record(...) in the SAME transaction
                               6 alsoBlock -> blockService.block             |                          v
                               7 publish ReportCreatedEvent (AFTER_COMMIT)   |                  admin_audit_log (append-only, trigger-enforced)
                                        |                                    v
                                        +---------------------->  reports  (V30: status, claim_*, resolved_*, outcome, outcome_ref_id, photo_type, photo_id)
                                                                     ^ FK (nullable)                   ^ record-only link
                                              user_warnings.report_id / user_sanctions.report_id   <-- Phase 21 actions (admin runs them first; optional reportId plumbing)
```

### Recommended Project Structure
```
src/main/kotlin/com/catspell/api/
├── admin/report/                       # NEW: triage (admin side)
│   ├── AdminReportController.kt        # /api/admin/reports/**, mirrors AdminModerationController style
│   ├── ReportTriageService.kt          # audited mutations (like AdminModerationActions)
│   ├── ReportQueueQueryService.kt      # read-only grouped list + per-user detail (like AuditQueryService)
│   └── ReportTriageDtos.kt             # requests (nullable + @NotNull style), responses, cursor objects
├── moderation/model/
│   ├── Report.kt                       # EDIT: status/claim/outcome/photo fields, reporter nullable
│   ├── ReportStatus.kt, ReportOutcome.kt   # NEW enums
│   ├── ReportRepository.kt             # EDIT: conditional UPDATEs, findAllByIdForUpdate
│   └── PhotoReportRequest.kt           # NEW user-side DTO
├── moderation/service/ReportService.kt # EDIT: reportPhoto(...) sharing reporterBuckets
├── moderation/controller/ReportController.kt  # EDIT: POST /api/reports/photos
├── moderation/event/ReportEvents.kt    # EDIT: optional photoType/photoId with defaults
├── admin/audit/AdminAuditAction.kt     # EDIT: new action names
└── resources/db/migration/V30__reports_triage.sql   # NEW
```

### Pattern 1: Conditional-UPDATE claim (atomic, single statement)
**What:** `UPDATE reports SET status='IN_REVIEW', claimed_by_admin_id=:admin, claimed_at=:now WHERE id=:id AND status='OPEN'`; return value is the number of rows. In PostgreSQL READ COMMITTED the second concurrent UPDATE blocks on the row lock, then re-checks `status = 'OPEN'` against the committed row and updates 0 rows. [CITED: postgresql.org/docs/16/transaction-iso.html#XACT-READ-COMMITTED]
**When to use:** claim (`status = OPEN`), release (`status = IN_REVIEW AND claimed_by_admin_id = :caller`), takeover (`status = IN_REVIEW AND claimed_at <= :staleCutoff`).
**Example:**
```kotlin
// Source: repo convention, cf. UserPhotoRepository.markQuarantineDone (conditional @Modifying UPDATE) [VERIFIED: UserPhotoRepository.kt]
interface ReportRepository : JpaRepository<Report, UUID> {
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Report r SET r.status = :to, r.claimedByAdminId = :admin, r.claimedAt = :now " +
           "WHERE r.id = :id AND r.status = :from")
    fun claim(@Param("id") id: UUID, @Param("admin") admin: UUID, @Param("now") now: Instant,
              @Param("from") from: ReportStatus, @Param("to") to: ReportStatus): Int
}
// Service: rows == 1 -> audit row; rows == 0 -> exists? 409 REPORT_NOT_OPEN : 404. Loser writes NO audit row.
```
Bind the enum values as parameters (`:from`, `:to`) rather than writing `'OPEN'` in JPQL against an `@Enumerated(STRING)` attribute: literal-vs-enum comparisons are rejected by Hibernate 6+ type checking `[ASSUMED]`; the existing repositories only compare `String` attributes against literals (`p.status = 'ACTIVE'`), where it is safe. Alternatively keep `status` a `String` column with a constants `object` like `PhotoStatus` (`PENDING`/`ACTIVE`/`REMOVED`) — either is acceptable; pick one and be consistent.

### Pattern 2: Lock-ordered resolve (single and bulk share one code path)
**What:** `@Lock(PESSIMISTIC_WRITE) @Query("SELECT r FROM Report r WHERE r.id IN :ids ORDER BY r.id")`; validate every row (exists, `IN_REVIEW`, `claimedByAdminId == caller`), mutate entities, write one audit row each, all inside the same `@Transactional` method. Any violation throws `AdminConflictException`, rolling back mutations *and* audit rows (the audit writer is `Propagation.MANDATORY`, so it cannot commit independently). [VERIFIED: AdminAuditService.kt]
**Why not UPDATE...IN:** two bulks over overlapping ids could lock rows in different plan orders and deadlock (40P01 surfaces as 500). Sorting ids and locking via ordered SELECT removes that.
**Example:**
```kotlin
// Source: pattern of PhotoRemovalService.remove + AdminModerationActions.removePhoto [VERIFIED: PhotoRemovalService.kt, AdminModerationActions.kt]
@Transactional
fun resolve(principal: AdminPrincipal, ids: List<UUID>, outcome: ReportOutcome, refId: UUID?, reason: String, meta: AdminRequestMeta, bulk: Boolean): List<UUID> {
    val sorted = ids.distinct().sorted()
    val rows = reportRepository.findAllByIdForUpdate(sorted).associateBy { it.id!! }
    // single call, id unknown -> ResourceNotFoundException (404); bulk, any unknown -> 409 (D-03)
    val bad = sorted.filter { id -> rows[id].let { it == null || it.status != ReportStatus.IN_REVIEW || it.claimedByAdminId != principal.adminId } }
    if (bad.isNotEmpty()) throw AdminConflictException("REPORT_NOT_RESOLVABLE", "Reports are not in review under your claim: ${bad.take(20)}")
    val now = clock.instant()
    sorted.forEach { id ->
        val r = rows.getValue(id)
        r.status = ReportStatus.RESOLVED; r.outcome = outcome; r.outcomeRefId = refId
        r.resolutionReason = reason; r.resolvedByAdminId = principal.adminId; r.resolvedAt = now
        auditService.record(
            action = if (outcome == ReportOutcome.DISMISSED) AdminAuditAction.REPORT_DISMISSED else AdminAuditAction.REPORT_RESOLVED,
            outcome = AdminAuditOutcome.SUCCESS, actorAdminId = principal.adminId, meta = meta,
            targetType = "REPORT", targetId = id.toString(), reason = reason,
            details = "reportedUserId=${r.reported.id}; outcome=${outcome.name}; outcomeRefId=$refId; bulk=$bulk"
        ) // details NEVER name the reporter
    }
    return sorted
}
```

### Pattern 3: Grouped queue — aggregate subquery + row-value keyset
**What:** Aggregate per `reported_id` with `COUNT(*) FILTER (WHERE status = ...)`, wrap in a subquery so the keyset predicate can use the aggregated columns, order `open_count DESC, sort_at ASC, reported_id ASC`. A row-value comparison needs uniform direction, so compare on `-open_count` (all ascending). Groups with no OPEN report sort last through `sort_at = COALESCE(MIN(created_at) FILTER (WHERE status='OPEN'), 'infinity')`-style sentinel (use a fixed far-future constant, see pitfall 8).
```sql
-- Source: derived from D-07/D-08; PostgreSQL aggregate FILTER and row-value comparison [CITED: postgresql.org/docs/16/sql-expressions.html#SYNTAX-AGGREGATES, #ROW-WISE-COMPARISON]
SELECT g.reported_id, g.open_count, g.in_review_count, g.resolved_count,
       g.latest_report_at, g.oldest_open_at, g.distinct_reporters
FROM (
  SELECT r.reported_id,
         COUNT(*) FILTER (WHERE r.status = 'OPEN')      AS open_count,
         COUNT(*) FILTER (WHERE r.status = 'IN_REVIEW') AS in_review_count,
         COUNT(*) FILTER (WHERE r.status = 'RESOLVED')  AS resolved_count,
         MAX(r.created_at)                              AS latest_report_at,
         MIN(r.created_at) FILTER (WHERE r.status = 'OPEN') AS oldest_open_at,
         COALESCE(MIN(r.created_at) FILTER (WHERE r.status = 'OPEN'), TIMESTAMPTZ '9999-12-31 00:00:00+00') AS sort_at,
         COUNT(DISTINCT r.reporter_id)                  AS distinct_reporters
  FROM reports r
  GROUP BY r.reported_id
  /* status filter fragment, appended only when a status was requested (constant text, value bound): */
  HAVING COUNT(*) FILTER (WHERE r.status = :status) > 0
) g
/* cursor fragment, appended only when a cursor was supplied: */
WHERE (-g.open_count, g.sort_at, g.reported_id) > (:cNegOpen, :cSort, :cUser)
ORDER BY g.open_count DESC, g.sort_at ASC, g.reported_id ASC
LIMIT :limitPlusOne
```
Build the SQL as one of up to four constant strings (with/without status, with/without cursor) so no untyped-NULL parameter (`:status IS NULL`) ever reaches PostgreSQL; bind every value as a parameter, never concatenate request input. `COUNT(DISTINCT r.reporter_id)` ignores NULL reporters, which is the right behaviour after V30 makes `reporter_id` nullable.
Page enrichment (<= page size rows, so no N+1 explosion): one query for category counts `SELECT reported_id, category, COUNT(*) FROM reports WHERE reported_id IN (:ids) GROUP BY reported_id, category`, one JPQL for display names (`UserProfile.displayName` by `user.id IN :ids`), and optionally `AccountAccessGate.restrictedAmong(ids)` for a `restricted` flag.

### Pattern 4: Cursor objects (mirror `AuditCursor`)
`AuditCursor` is base64url, no padding, `v1:<id>`, with canonical re-encode comparison so each position has exactly one valid string and malformed input is a fixed-message `IllegalArgumentException` (-> 400). [VERIFIED: AuditDtos.kt]
- Group cursor: `v1:<openCount>:<sortAtEpochMicros>:<reportedUserId>`. Decode -> `cNegOpen = -openCount`, `cSort = Instant` (micros precision is exact because stored timestamps are microsecond-aligned, the same reasoning as `ceilToMicros` in `AuditQueryService`), `cUser = UUID`; reject non-canonical input via re-encode comparison.
- Per-user detail cursor: `v1:<createdAtEpochMicros>:<reportId>` ordering `created_at DESC, id DESC` with predicate `(r.createdAt < :t OR (r.createdAt = :t AND r.id < :id))`.
- Page size: default 50, clamp 1..200 (same constants as `AuditQueryService`: `MIN_LIMIT = 1`, `MAX_LIMIT = 200`, controller default `"50"`). [VERIFIED: AuditQueryService.kt, AuditController.kt] Fetch `limit + 1`, `hasMore`, `nextCursor` null on last page.

### Pattern 5: Admin controller / DTO conventions
Request DTOs use nullable fields with `@field:NotNull` / `@field:NotBlank @field:Size(max = 1000)` so a missing value is a validation 400, not a Jackson failure; controller trims `reason`, passes `@AuthenticationPrincipal principal: AdminPrincipal` and `metaResolver.from(request)`. [VERIFIED: AdminModerationDtos.kt, AdminModerationController.kt] Business conflicts throw `AdminConflictException(code, message)` -> 409 ProblemDetail with `code`; unknown ids throw `ResourceNotFoundException` -> 404; bad enum/cursor throws `IllegalArgumentException` -> 400.

### Pattern 6: Photo report in `ReportService`
Add `reportPhoto(reporterId, photoKind, photoId, category, details, alsoBlock): UUID` beside `report(...)` so it reads the same `reporterBuckets` field (D-10: "same per-reporter rate-limit bucket"). Factor the shared tail (save, optional block, publish event) into a private method. Guard order, all before the token is consumed except the last: photo lookup (ACTIVE only, else 404) -> owner == reporter -> `SelfReportException` (400) -> `interactionPolicy.isHidden(reporterId, ownerId)` -> `ResourceNotFoundException` (404, pretend-not-exist, mirrors `DiscoveryService`) -> `reporterBucket(reporterId).tryConsume(1)` else 429. Owner lookups: `SELECT p.user.id FROM UserPhoto p WHERE p.id = :id AND p.status = 'ACTIVE'` and `SELECT p.catProfile.user.id FROM CatPhoto p WHERE p.id = :id AND p.status = 'ACTIVE'`. `photoType` arrives as the lowercase string `user`/`cat`; map it with the existing `PhotoKind.fromPathSegment` (null -> `IllegalArgumentException` -> 400). [VERIFIED: PhotoKind.kt]

### Anti-Patterns to Avoid
- **Read-then-write claim** (`findById`, check status, `save`): two admins both read OPEN. Use the conditional UPDATE.
- **Putting reporter fields on list/detail DTOs and nulling them**: D-14 wants no reporter fields at all; keep reporter out of the response *types* so a future mapper change cannot leak it.
- **Writing the reporter id into audit `details`, logs or exception messages**: `AdminModerationActions` documents "Audit `details` never name a reporter" and the `AccountRestrictionProblem` KDoc says report ids/reporter identity never appear. [VERIFIED: AdminModerationActions.kt KDoc, AccountRestrictionProblem.kt]
- **`Instant.now()`**: use the injected `Clock` (the test `MutableClock` is how stale-claim TTL is tested).
- **Making Phase 21 admin actions depend on the report queue**: D-01 says resolve is record-only; the triage service must not call warn/suspend/ban/remove.
- **A new bucket store for photo reports**: it would double a reporter's allowance.

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Audit trail | Custom log table/writes | `AdminAuditService.record` (MANDATORY propagation) | Same-transaction guarantee and truncation of oversized values already solved; DB trigger makes rows immutable |
| Optimistic/pessimistic claim locking in JVM | `synchronized`, in-memory maps, `ConcurrentHashMap` claim registry | Conditional `UPDATE ... WHERE status` | Multi-instance safe; the DB is the arbiter |
| Cursor encoding | Ad-hoc string concat | Copy the `AuditCursor` shape (versioned prefix, base64url, canonical re-encode check) | Already hardened against padding/leading-zero/whitespace variants |
| Rate limiting per reporter | New Bucket4j map | Existing `RateLimitBuckets` instance in `ReportService` | Bounded Caffeine store, access-expiry; separate buckets would multiply the limit |
| Hidden-pair (block/sanction) visibility | Own block query | `InteractionPolicy.isHidden(viewer, target)` | "The single hidden-pair predicate every visibility surface calls" [VERIFIED: InteractionPolicy.kt KDoc] |
| Photo type parsing | New enum/mapper | `PhotoKind` + `fromPathSegment` | Already case-sensitive lowercase `user`/`cat` |
| Admin identity, request meta | Reading headers/JWT by hand | `@AuthenticationPrincipal AdminPrincipal`, `AdminRequestMetaResolver.from(request)` | Trusted-proxy-aware IP, bounded column sizes |
| Conflict responses | New exception + handler | `AdminConflictException(code, message)` | Existing handler yields 409 with `code` property |

**Key insight:** every cross-cutting concern in this phase already has a Phase 19-21 building block; the phase's risk is in wiring them in the existing guard order and satisfying the repo's consistency tests, not in inventing mechanisms.

## Runtime State Inventory

Phase 22 changes the schema of an existing table with live rows (`reports`, V21). It is an extension, not a rename, but the "legacy reports become OPEN" requirement makes data state explicit:

| Category | Items Found | Action Required |
|----------|-------------|------------------|
| Stored data | `reports` rows created since V21 have no status. They must read `OPEN` after V30. | Data migration via column default: `ADD COLUMN status VARCHAR(12) NOT NULL DEFAULT 'OPEN'` (Postgres fills existing rows; no backfill statement needed). Proven by a stepwise Flyway test (seed at V29, migrate to latest). |
| Live service config | None - verified: no external service stores report state; the operator email listener is stateless (`ReportNotificationListener.kt`). | None |
| OS-registered state | None - verified by absence of any scheduler/pm2/launchd reference in the report code (`ReportEvents.kt`, `ReportNotificationListener.kt`). | None |
| Secrets/env vars | None for the data model. One new optional config key for the stale-claim TTL (see Open Questions) - `@Value` with an inline default because the test `application.yml` shadows main (the `AccountAccessGate` pattern). | Add key to `application.yml`, document in `docs/CONFIGURATION.md`; **not** an `ADMIN_`/`RATE_LIMIT_ADMIN_` placeholder so `AdminDocsConsistencyTest` placeholder check is unaffected, but document it anyway. |
| Build artifacts / installed packages | None - Gradle build from source. | None |

**Canonical question answered:** after every file is updated, the only runtime state that still holds the old shape is existing `reports` rows (handled by the column default) and any in-flight `ReportCreatedEvent` instances (events are in-process, AFTER_COMMIT; adding optional fields with defaults keeps old publishers valid).

## Common Pitfalls

### Pitfall 1: The audit coverage test fails the moment a new mutating admin route exists
**What goes wrong:** `AdminAuditIntegrationTest` asserts `discovered == covered` for every mutating `/api/admin/**` route; each table entry must write exactly one SUCCESS audit row with the supplied reason and a non-null `target_id`, and must answer 400 (no audit row, no state change) to a missing / `null` / empty / whitespace / 1001-char reason, while accepting a 1000-char reason. [VERIFIED: AdminAuditIntegrationTest.kt, read this session: `Entry` class, `table()`, tests "a missing blank or oversized reason is a 400...", "every discovered mutating admin route is in the coverage table"]
**Why it happens:** the test discovers routes from live handler mappings (`AdminRouteDiscovery`), so it cannot be skipped.
**How to avoid:** (1) give **every** new mutating route a mandatory `reason` (this resolves the discretion item: claim, release, takeover, resolve, dismiss, bulk-resolve, reveal-reporter all require `reason`); (2) add one `Entry` per route (`REPORT_CLAIMED` etc., `targetType "REPORT"`, `prepare` seeds a report in the right state via JDBC and returns `Prepared(path, body, expectedTargetId, state)`); (3) bulk-resolve entry uses a single id so one call = one audit row; (4) `prepare` must create a *fresh* report each call because the test calls `prepare()` repeatedly (once per rejected reason variant plus the accepted run); (5) takeover entry must seed a claim older than the TTL relative to `support.clock.instant()`; resolve/dismiss/bulk entries must seed an `IN_REVIEW` report claimed by `acting.admin`.
**Warning signs:** `mutating admin route(s) [...] have no audit coverage entry`.

### Pitfall 2: Docs consistency tests
**What goes wrong:** `AdminDocsConsistencyTest` (plain JUnit) fails when (a) an `AdminAuditAction` name lacks a backticked token in `docs/CONFIGURATION.md`, (b) a real admin route has no `operationId` in `docs/openapi.yaml`, or (c) `docs/openapi.yaml` documents an admin route not in the hard-coded `ADMIN_ROUTES` set (the set lists e.g. `"post" to "/api/admin/users/{id}/warn"`, `"get" to "/api/admin/audit"`). Every admin operation must also carry `security: [adminBearer]`. [VERIFIED: AdminDocsConsistencyTest.kt]
**How to avoid:** the plan must include a docs task: add routes to `ADMIN_ROUTES` in the test, add operations + schemas to `docs/openapi.yaml` (including `/api/reports/photos`, which is user-side and not covered by the admin test but belongs next to `reportUser`), add each new audit action as `` `ACTION` `` in the CONFIGURATION.md audit-actions table (existing rows look like `` | `USER_WARNED` | An admin warned a user ... `` ), and document the TTL key.

### Pitfall 3: The test schema is Hibernate `create-drop`, not Flyway
**What goes wrong:** the default test profile has `spring.jpa.hibernate.ddl-auto: create-drop` and `spring.flyway.enabled: false` [VERIFIED: src/test/resources/application.yml]. Database defaults, CHECK constraints, foreign keys and partial indexes from V30 do **not** exist in ordinary tests. `ModerationV29MigrationTest` states the same ("The default test profile builds the schema with Hibernate create-drop (no foreign keys, no partial index)"). [VERIFIED: ModerationV29MigrationTest.kt]
**Consequence:** (a) the entity must carry Kotlin defaults (`status: ReportStatus = ReportStatus.OPEN`); (b) JDBC seed inserts in tests must supply every NOT NULL column including `status` (the same note appears in `ModerationTestSupport.seed`); (c) legacy-OPEN, CHECK constraints, FK `ON DELETE SET NULL` and indexes are provable only in a dedicated Flyway test.
**How to avoid:** write `ReportsV30MigrationTest` modelled on `BannedEmailV28UpgradeTest` (private database, `Flyway.configure()...target("29")`, seed a user pair + report with `INSERT INTO reports (id, reporter_id, reported_id, category, details)`, then migrate to latest and assert `status = 'OPEN'`, claim/outcome columns null; then assert CHECK rejection of an inconsistent row and that deleting the reporter user sets `reporter_id` NULL). Also boot the V30 DDL under `ddl-auto=validate` like `ModerationV29MigrationTest` so entity and migration agree.

### Pitfall 4: `@Modifying` queries and the persistence context
**What goes wrong:** after a bulk JPQL UPDATE, entities already loaded in the same session are stale; later reads in the same transaction return the old status.
**How to avoid:** `@Modifying(clearAutomatically = true, flushAutomatically = true)` on claim/release/takeover; return the row count and re-read only what the response needs. The existing `@Modifying @Transactional` queries in `UserPhotoRepository` show the style. [VERIFIED: UserPhotoRepository.kt]

### Pitfall 5: Distinguishing 404 from 409 after a 0-row UPDATE
**What goes wrong:** returning 409 for a non-existent id, or 404 for a lost race.
**How to avoid:** on `rows == 0`, `existsById(id)` -> 409 (`REPORT_NOT_OPEN`) else `ResourceNotFoundException` (404). Neither writes an audit row (matches the Phase 21 rule "a business rejection throws before the audit write and leaves no row").

### Pitfall 6: Reporter leak through the side doors
**What goes wrong:** reporter id/email appearing in audit `details`, exception messages, log lines, the per-user detail DTO, or a `toString()` of an entity.
**How to avoid:** DTOs for lists/details have no reporter property; the reveal response is the only type with reporter data and is served with `Cache-Control: no-store`; add a canary test that registers a reporter with a distinctive email, files reports, runs every list/detail/claim/resolve call, and asserts the reporter's id, email and display name occur nowhere in any response body and nowhere in `admin_audit_log` (except the reveal call's response, and even there not in the audit row). Note the pre-existing operator email (`ReportEmailRenderer`) *does* contain the reporter id; that is the out-of-band operator channel, not the admin API, and is unchanged.

### Pitfall 7: Reveal on a deleted reporter must not 404
**What goes wrong:** with V21's `reporter_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`, deleting the reporter deletes the report, so "reporter = null" can never occur and D-15 is untestable. [VERIFIED: V21__create_reports_table.sql]
**How to avoid:** V30 relaxes the column: `ALTER COLUMN reporter_id DROP NOT NULL` and re-create the FK as `ON DELETE SET NULL`; make `Report.reporter` nullable (`User?`). The `chk_reports_no_self` CHECK stays valid because `NULL <> x` evaluates to NULL (CHECK passes). There is currently no account-deletion feature (no `DeleteMapping`/`userRepository.delete` in `auth`), so this is forward-compatible plumbing; tests set `reporter_id = NULL` by JDBC to exercise the branch. Flag: the FK constraint name is implicit (`reports_reporter_id_fkey`) `[ASSUMED]`; the migration test must confirm it, or look the name up in the migration with a `DO $$` block.

### Pitfall 8: Native-query parameter typing
**What goes wrong:** `:status IS NULL OR ...` or `COALESCE(x, :param)` with an untyped bind makes PostgreSQL fail to infer the type; `'infinity'` timestamps are awkward to read back through JDBC into `Instant`.
**How to avoid:** assemble one of a fixed set of constant SQL strings (with/without filter, with/without cursor) so every bound parameter is always present and typed by context; use a far-future constant (`TIMESTAMPTZ '9999-12-31 00:00:00+00'`) rather than `'infinity'`; add `CAST(:p AS timestamptz)` where inference is ambiguous. Binding `java.time.Instant` and `UUID` to a native `EntityManager` query under Hibernate 7 `[ASSUMED]` works but must be proven by the first grouped-list integration test (Wave 0 spike).

### Pitfall 9: Stale-claim TTL tested against the wrong clock
**What goes wrong:** takeover cutoff computed with `Instant.now()` makes tests time-dependent and non-deterministic.
**How to avoid:** `cutoff = clock.instant().minus(ttl)` from the injected `Clock`; tests `@Import(AdminTestConfig::class)` to get `MutableClock` anchored at `ADMIN_TEST_ANCHOR` (2030-01-15T10:00:00Z) and call `support.resetClock()` in `@BeforeEach`, then `support.clock.advance(...)`. [VERIFIED: AdminTestConfig.kt]. Seeded `claimed_at` values must be computed from the same clock. The condition is `claimed_at <= :cutoff` (stale means *at least* TTL old), tested at TTL-1s (refused) and TTL (allowed).

### Pitfall 10: Event shape drift breaks the operator email
**What goes wrong:** changing `ReportCreatedEvent` positional constructor args breaks `ReportEmailRenderer`, the listener and `ReportNotificationIntegrationTest`.
**How to avoid:** append `val photoType: String? = null, val photoId: UUID? = null` with defaults, extend the renderer conditionally (a "Photo:" line only when present). [VERIFIED: ReportEvents.kt, ReportEmailRenderer.kt] Note the renderer interpolates `details` into HTML unescaped (pre-existing); do not widen that surface (photo ids are UUIDs and the type is an enum string, so the new lines are safe).

### Pitfall 11: Test pool and truncation
**What goes wrong:** `BaseIntegrationTest` truncates every public table (including `admins`, `reports`) before each test and the Hikari pool is capped at 4 per context; a race test with many threads can starve. [VERIFIED: BaseIntegrationTest.kt, test application.yml]
**How to avoid:** race tests use 2-3 threads via the `race(vararg tasks)` helper pattern (start latch, fixed thread pool) from `AdminAccountLifecycleIntegrationTest`; call service methods directly (not inside a test-managed transaction) so each thread gets its own committed transaction; seed admins/reports inside the test, never rely on state from earlier tests.

### Pitfall 12: Duplicate or oversized bulk input
**What goes wrong:** the same id twice yields two audit rows for one report or a spurious conflict; a huge list holds locks for long.
**How to avoid:** `@field:NotEmpty @field:Size(max = 100)` on `reportIds`; reject duplicates with a fixed-message 400 (`IllegalArgumentException("reportIds must be distinct")`); the cap constant is a code constant (like the 1..365 suspension bound) not configuration.

## Code Examples

### V30 migration (shape)
```sql
-- Source: designed from V21/V29 conventions [VERIFIED: V21__create_reports_table.sql, V29__moderation_warnings_and_photo_removal.sql]
ALTER TABLE reports
    ADD COLUMN status               VARCHAR(12)   NOT NULL DEFAULT 'OPEN',
    ADD COLUMN claimed_by_admin_id  UUID REFERENCES admins(id),
    ADD COLUMN claimed_at           TIMESTAMPTZ,
    ADD COLUMN resolved_by_admin_id UUID REFERENCES admins(id),
    ADD COLUMN resolved_at          TIMESTAMPTZ,
    ADD COLUMN outcome              VARCHAR(20),
    ADD COLUMN outcome_ref_id       UUID,                -- polymorphic (warning / sanction / photo): deliberately no FK
    ADD COLUMN resolution_reason    VARCHAR(1000),
    ADD COLUMN photo_type           VARCHAR(4),
    ADD COLUMN photo_id             UUID;                -- two source tables, so no FK; a deleted photo leaves the report intact

ALTER TABLE reports
    ADD CONSTRAINT chk_reports_status CHECK (status IN ('OPEN','IN_REVIEW','RESOLVED')),
    ADD CONSTRAINT chk_reports_photo_ref CHECK ((photo_type IS NULL AND photo_id IS NULL) OR (photo_type IN ('USER','CAT') AND photo_id IS NOT NULL)),
    ADD CONSTRAINT chk_reports_state CHECK (
        (status = 'OPEN'      AND claimed_by_admin_id IS NULL     AND claimed_at IS NULL     AND outcome IS NULL)
     OR (status = 'IN_REVIEW' AND claimed_by_admin_id IS NOT NULL AND claimed_at IS NOT NULL AND outcome IS NULL)
     OR (status = 'RESOLVED'  AND outcome IS NOT NULL AND resolved_at IS NOT NULL AND resolved_by_admin_id IS NOT NULL));

-- D-15: a deleted reporter must not delete the report; reveal then answers reporter = null.
ALTER TABLE reports ALTER COLUMN reporter_id DROP NOT NULL;
ALTER TABLE reports DROP CONSTRAINT reports_reporter_id_fkey;     -- implicit name [ASSUMED], confirm in migration test
ALTER TABLE reports ADD CONSTRAINT reports_reporter_id_fkey FOREIGN KEY (reporter_id) REFERENCES users(id) ON DELETE SET NULL;

CREATE INDEX idx_reports_reported_status ON reports (reported_id, status);          -- group aggregate / per-user detail
CREATE INDEX idx_reports_photo ON reports (photo_type, photo_id) WHERE photo_id IS NOT NULL;  -- Phase 23 reported-first ordering
```
`outcome` is validated by the Kotlin enum only (V29 stance: "reason_code is validated by a Kotlin enum only (no CHECK) so later phases can add codes without a migration"); `status` gets a CHECK because the set is closed by D-02. RESOLVED rows keep their `claimed_*` columns as claim history (the state CHECK does not constrain them for RESOLVED).

### Entities and enums (shape)
```kotlin
// Source: extends Report.kt [VERIFIED: Report.kt]; style of UserWarning.kt plain UUID columns for admin refs [VERIFIED: UserWarning.kt]
enum class ReportStatus { OPEN, IN_REVIEW, RESOLVED }
enum class ReportOutcome { WARNED, SUSPENDED, BANNED, PHOTO_REMOVED, NO_ACTION, DISMISSED }

// Added to Report (all with defaults so existing Report(reporter=, reported=, category=, details=) calls compile unchanged):
@Enumerated(EnumType.STRING) @Column(name = "status", nullable = false, length = 12) var status: ReportStatus = ReportStatus.OPEN,
@Column(name = "claimed_by_admin_id") var claimedByAdminId: UUID? = null,
@Column(name = "claimed_at") var claimedAt: Instant? = null,
@Column(name = "resolved_by_admin_id") var resolvedByAdminId: UUID? = null,
@Column(name = "resolved_at") var resolvedAt: Instant? = null,
@Enumerated(EnumType.STRING) @Column(name = "outcome", length = 20) var outcome: ReportOutcome? = null,
@Column(name = "outcome_ref_id") var outcomeRefId: UUID? = null,
@Column(name = "resolution_reason", length = 1000) var resolutionReason: String? = null,
@Column(name = "photo_type", length = 4) var photoType: String? = null,   // "USER" | "CAT" = PhotoKind.name
@Column(name = "photo_id") var photoId: UUID? = null,
// and: reporter -> @JoinColumn(name = "reporter_id") var reporter: User?   (nullable, D-15)
```

### Audit actions (append to `AdminAuditAction`, then document each in docs/CONFIGURATION.md)
`REPORT_CLAIMED`, `REPORT_RELEASED`, `REPORT_TAKEN_OVER`, `REPORT_RESOLVED`, `REPORT_DISMISSED`, `REPORTER_REVEALED`. Existing enum tail for reference (verbatim): `USER_WARNED, USER_SUSPENDED, USER_BANNED, SANCTIONS_LIFTED, PHOTO_REMOVED`. [VERIFIED: AdminAuditAction.kt:1-35] Stored by `.name` in `admin_audit_log.action`; no CHECK constraint on that column was found by grep of V26 (only `chk_admin_audit_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE'))`), so no migration is needed for new action names. [VERIFIED: grep of db/migration for `chk_admin_audit`]

### Routes (all `hasRole("ADMIN")` through the existing order-1 chain)
| Method | Path | Body | Audit action | Success |
|--------|------|------|--------------|---------|
| GET | `/api/admin/reports/groups?status=&limit=&cursor=` | — | none (reads are not audited, cf. audit list) | 200 |
| GET | `/api/admin/reports/groups/{reportedUserId}?status=&limit=&cursor=` | — | none | 200 |
| POST | `/api/admin/reports/{id}/claim` | `{reason}` | `REPORT_CLAIMED` | 200 |
| POST | `/api/admin/reports/{id}/release` | `{reason}` | `REPORT_RELEASED` | 200 |
| POST | `/api/admin/reports/{id}/takeover` | `{reason}` | `REPORT_TAKEN_OVER` | 200 |
| POST | `/api/admin/reports/{id}/resolve` | `{outcome, outcomeRefId?, reason}` | `REPORT_RESOLVED` (or `REPORT_DISMISSED` when outcome is DISMISSED) | 200 |
| POST | `/api/admin/reports/{id}/dismiss` | `{reason}` | `REPORT_DISMISSED` | 200 |
| POST | `/api/admin/reports/bulk-resolve` | `{reportIds[1..100], outcome, outcomeRefId?, reason}` | one `REPORT_RESOLVED`/`REPORT_DISMISSED` per report | 200 |
| POST | `/api/admin/reports/{id}/reveal-reporter` | `{reason}` | `REPORTER_REVEALED` (`details` carries no reporter id; may carry `reporterDeleted=true`) | 200, `Cache-Control: no-store` |
| POST | `/api/reports/photos` (user chain) | `{photoType, photoId, category, details, alsoBlock}` | none (user action) | 201 `{reportId}` |

Error codes (409 unless noted): `REPORT_NOT_OPEN` (claim lost / already claimed), `REPORT_NOT_CLAIMED_BY_YOU` (release by non-owner), `REPORT_CLAIM_NOT_STALE` (takeover too early), `REPORT_NOT_RESOLVABLE` (resolve/dismiss/bulk when not IN_REVIEW under caller's claim, or any bulk id unknown). Unknown id on single-id routes: 404. Bad enum / cursor / duplicate ids: 400. `DISMISSED`/`NO_ACTION` with a non-null `outcomeRefId`: 400.

### Photo report guard sequence
```kotlin
// Source: ReportService.report guard order [VERIFIED: ReportService.kt] extended per D-09..D-12
@Transactional
fun reportPhoto(reporterId: UUID, kind: PhotoKind, photoId: UUID, category: ReportCategory, details: String, alsoBlock: Boolean): UUID {
    val ownerId = when (kind) {
        PhotoKind.USER -> userPhotoRepository.findActiveOwnerId(photoId)
        PhotoKind.CAT  -> catPhotoRepository.findActiveOwnerId(photoId)
    } ?: throw ResourceNotFoundException("Photo not found")
    if (ownerId == reporterId) throw SelfReportException()
    if (interactionPolicy.isHidden(reporterId, ownerId)) throw ResourceNotFoundException("Photo not found")
    if (!reporterBucket(reporterId).tryConsume(1)) throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports. Try again later.")
    return persistAndNotify(reporterId, ownerId, category, details, alsoBlock, photoType = kind.name, photoId = photoId)
}
```

### Optional (recommended) link plumbing for Phase 21 actions
`SanctionService.suspend/ban` and `WarningService.warn` already accept `reportId: UUID? = null` and persist it; `AdminModerationActions` simply never passes one. [VERIFIED: SanctionService.kt:42-64,82-108; WarningService.kt:28; V29 comment "report_id is a nullable link to the report the warning answered (set from Phase 22)"] Because `user_warnings` is append-only (repository is `Repository`, not `JpaRepository`), the link can only be set at creation. To make the link real, add an optional `reportId` to `WarnUserRequest`/`SuspendUserRequest`/`BanUserRequest`, validate it (report exists, `reported_id == userId`), and pass it through. Additive and backward compatible; the existing warn test asserts `report_id` is null only when none is supplied.

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| `reports` is an append-only inbox with an operator email | `reports` is a status-bearing queue with claims and outcomes | Phase 22 | Existing `ReportService.report` and `ReportCreatedEvent` contract stay intact; legacy rows become `OPEN` through the column default |
| Single shared `X-Admin-Token` | Admin JWT (`/api/admin/**`, chain order 1) | Phase 19 | New routes need no auth work, only `@AuthenticationPrincipal AdminPrincipal` |
| Photos removed only by owner | Moderator soft removal (`status = REMOVED`, quarantine) | Phase 21 | Photo reports must filter `status = 'ACTIVE'` (D-11); admins close photo reports with `PHOTO_REMOVED` |

**Deprecated/outdated:** none relevant.

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | Hibernate 6+/7 rejects comparing an `@Enumerated(STRING)` attribute with a string literal in JPQL, so enum values should be bound as parameters | Pattern 1 | Low: either style compiles in a smoke test; worst case one repository method needs rewording |
| A2 | The V21 inline FK on `reporter_id` is named `reports_reporter_id_fkey` | V30 migration | Medium: wrong name makes V30 fail at startup; the migration test catches it before merge. Fallback: look the constraint up in a `DO $$` block |
| A3 | Binding `java.time.Instant`/`UUID` parameters (with `CAST(... AS timestamptz)` where needed) to an `EntityManager` native query works under Hibernate 7 / PostgreSQL | Pattern 3, Pitfall 8 | Medium: a Wave 0 spike test proves it; fallback is binding epoch micros and converting in SQL |
| A4 | Using `InteractionPolicy.isHidden` makes a photo of a currently sanctioned (suspended/banned) owner 404 for reporters, not just photos of owners who blocked the reporter | Pattern 6 | Medium: product-visible. D-12 only says "blocked by the owner -> 404". Alternative is `blockRepository.existsBlockBetween` only, which lets users report a suspended owner's photo. Needs user confirmation (Open Question 3) |
| A5 | Row-value comparison `(-open_count, sort_at, reported_id) > (...)` is evaluated lexicographically by PostgreSQL 16 exactly as expanded boolean logic | Pattern 3 | Low: standard SQL row comparison; covered by a pagination test with ties on count and on timestamp |
| A6 | Defaults: stale-claim TTL 4 hours (config key, e.g. `app.report.claim-ttl-minutes` default 240), bulk cap 100, page size default 50 / max 200 | Discretion items | Low: all are explicitly planner-owned; changing them is local |
| A7 | Nullable `reporter_id` with `ON DELETE SET NULL` is acceptable (changes V21's cascade semantics) | Pitfall 7 | Low-medium: needed to make D-15 reachable; no deletion feature exists today so no behaviour change in production |
| A8 | Kotlin `List<@NotNull UUID>?` with `@field:NotEmpty @field:Size(max=100)` validates element nullness as expected under Spring Boot 4 validation | Routes | Low: if not, validate nulls manually and throw `IllegalArgumentException` |
| A9 | Hibernate version is the Boot-4.0.6-managed 7.x | Standard Stack | Low |

## Open Questions

1. **Does the stale-claim TTL need a config key or a code constant?**
   - What we know: D-06 says "configured TTL", planner picks the default. `AccountAccessGate` uses `@Value("\${app.sanction.gate-ttl-seconds:60}")` with an inline default because the test `application.yml` shadows main. [VERIFIED: AccountAccessGate.kt]
   - Recommendation: `@Value("\${app.report.claim-ttl-minutes:240}")` in the triage service; add the key to main `application.yml` and `docs/CONFIGURATION.md`. Tests that need a short TTL use `@TestPropertySource`.

2. **Should Phase 22 plumb an optional `reportId` into warn/suspend/ban requests?**
   - What we know: the services and columns exist; only the HTTP layer omits it; the V29 comment says the link is "set from Phase 22"; D-01 only requires an optional `outcomeRefId` on the report side.
   - What's unclear: whether the user considers modifying the Phase 21 request DTOs in scope.
   - Recommendation: include it (small, additive). It makes `user_warnings.report_id` / `user_sanctions.report_id` meaningful and lets resolve validate `outcomeRefId` against rows whose `report_id` equals the report.

3. **Photo reports against sanctioned owners (A4).**
   - Recommendation: use `InteractionPolicy.isHidden` (documented single hidden-pair predicate); confirm with the user in discuss/plan checkpoint. If rejected, swap to `blockRepository.existsBlockBetween` in one line.

4. **Group-row aggregate scope when a status filter is active.**
   - Recommendation: aggregates (counts per status, latest report time, distinct reporters, category counts) always cover *all* reports of the group; the filter only decides which groups appear (matches D-08 wording literally and keeps one aggregate pass). The per-user detail endpoint applies the status filter to individual reports.

5. **`outcomeRefId` validation depth.**
   - Recommendation: `NO_ACTION`/`DISMISSED` reject a ref (400); `WARNED` -> row in `user_warnings` with `user_id == report.reported_id`; `SUSPENDED`/`BANNED` -> `user_sanctions` row of the matching type for that user; `PHOTO_REMOVED` -> ref must equal `report.photo_id` when the report is a photo report, otherwise any photo id is accepted unvalidated. Keep record-only: never call the Phase 21 services from triage.

6. **What does reveal return?**
   - Recommendation: `{reportId, reporter: {userId, email, displayName?} | null}` with `Cache-Control: no-store`; the audit row's `details` holds no identity.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 | Gradle build / tests | yes | OpenJDK 17.0.21.1 | — |
| Podman | Testcontainers (PostgreSQL + MinIO) | yes | 5.8.10 (containers `imresamu/postgis:16-3.4-alpine`, `chainguard/minio` already running) | — |
| Docker CLI | — | no (`docker: command not found`) | — | Not needed: `build.gradle.kts` auto-detects the Podman socket [CITED: docs/TESTING.md "Container Runtime"] |
| Gradle wrapper | build | yes (`gradlew`, `gradlew.bat` present) | — | — |

**Missing dependencies with no fallback:** none.
**Missing dependencies with fallback:** none.

## Validation Architecture

### Test Framework
| Property | Value |
|----------|-------|
| Framework | JUnit 5 + Spring Boot test (`@SpringBootTest`, `@AutoConfigureMockMvc`) + Testcontainers 1.20.6 (PostgreSQL/PostGIS + MinIO) + mockk 1.13.11 |
| Config file | `src/test/resources/application.yml` (create-drop schema, Flyway disabled, Hikari pool 4) |
| Quick run command | `./gradlew test --tests "com.catspell.api.moderation.triage.*"` |
| Full suite command | `./gradlew test` |

### Phase Requirements -> Test Map
| Req ID | Behavior | Test Type | Automated Command | File Exists? |
|--------|----------|-----------|-------------------|-------------|
| ADM-03 | Groups ordered by open count desc then oldest open; ties stable; per-status counts, latest time, category counts, distinct reporters correct | integration (MockMvc) | `./gradlew test --tests "com.catspell.api.moderation.triage.ReportGroupListIntegrationTest"` | ❌ Wave 0 |
| ADM-03 | `status` filter keeps groups with >=1 report in status; cursor paging has no gaps/dupes (ties on count and timestamp); bad cursor/status -> 400; page size clamps | integration | same class | ❌ Wave 0 |
| ADM-03 | Per-user detail lists only that user's reports, filterable, keyset paged | integration | `...ReportUserDetailIntegrationTest` | ❌ Wave 0 |
| ADM-03 | Pre-existing reports read `OPEN` after V30; CHECK/FK/`ON DELETE SET NULL`/indexes exist; entity validates against V30 | migration (Flyway stepwise + `ddl-auto=validate`) | `...ReportsV30MigrationTest` | ❌ Wave 0 |
| RPT-02 | Claim: OPEN->IN_REVIEW stores admin and clock time; second claim 409 `REPORT_NOT_OPEN`; unknown 404; one audit row | integration | `...ReportClaimIntegrationTest` | ❌ Wave 0 |
| RPT-02 | Two concurrent claims: exactly one 200 and one 409, one audit row, winner stored | concurrency (2 threads, start latch) | `...ReportClaimRaceIntegrationTest` | ❌ Wave 0 |
| RPT-02 | Release by claimer returns to OPEN and clears claim; release by another admin 409; takeover refused before TTL, allowed at/after TTL (MutableClock); concurrent takeover has one winner | integration | `...ReportReleaseTakeoverIntegrationTest` | ❌ Wave 0 |
| RPT-02 | Resolve requires IN_REVIEW claimed by caller (409 otherwise); records outcome, ref, reason, resolver, time; optional ref validated | integration | `...ReportResolveIntegrationTest` | ❌ Wave 0 |
| RPT-03 | Dismiss = RESOLVED + DISMISSED with mandatory reason, audit `REPORT_DISMISSED` | integration | `...ReportResolveIntegrationTest` | ❌ Wave 0 |
| RPT-03 | Bulk: all-or-nothing (one bad/unclaimed/other-admin/unknown/resolved id -> 409, zero rows changed, zero audit rows); success writes one audit row per report; cap 100 and empty -> 400; duplicates -> 400 | integration | `...ReportBulkResolveIntegrationTest` | ❌ Wave 0 |
| RPT-03 | Overlapping concurrent bulk resolves do not deadlock (ordered locks) | concurrency | `...ReportBulkResolveIntegrationTest` | ❌ Wave 0 |
| RPT-03 | No list/detail/claim/resolve response or audit row contains reporter id/email/name (canary); reveal returns reporter, writes exactly one `REPORTER_REVEALED` audit row each call, mandatory reason, no-store header; deleted reporter -> `reporter: null` + audit row | integration | `...ReportReporterRevealIntegrationTest` | ❌ Wave 0 |
| ADM-07 | `POST /api/reports/photos` for user photo and cat photo: 201, reported = owner, `photo_type/photo_id` stored, appears in group list under owner | integration | `...PhotoReportEndpointIntegrationTest` | ❌ Wave 0 |
| ADM-07 | Guard order: missing/REMOVED/PENDING photo 404; own photo 400 `Bad Request`; blocked/hidden 404; none of those consume a token; 6th report in the hour 429 and the user-report and photo-report share the same bucket; `alsoBlock` blocks owner; no dedupe | integration | same class + `ReportServiceIntegrationTest` additions | ❌ Wave 0 (service tests exist for user reports) |
| D-16 / ADM-12 | Every new mutating route in `AdminAuditIntegrationTest` table; reason rules (400 on missing/blank/1001; 1000 accepted) | integration (existing, extended) | `./gradlew test --tests "com.catspell.api.admin.AdminAuditIntegrationTest"` | ✅ exists, needs entries |
| Docs | New routes in openapi + `ADMIN_ROUTES`; new actions in CONFIGURATION.md | unit (plain JUnit) | `./gradlew test --tests "com.catspell.api.admin.AdminDocsConsistencyTest"` | ✅ exists, needs updates |
| Auth | Admin JWT required, app JWT rejected on new routes; unauthenticated 401 | existing sweeps (`AdminTokenIsolationIntegrationTest`, `AdminChainBoundaryIntegrationTest`) | `./gradlew test --tests "com.catspell.api.admin.*"` | ✅ exist (route-discovery driven) |
| Sanction gate | `POST /api/reports/photos` is swept by `SanctionRouteSweepIntegrationTest` (sanctioned token gets 403) | existing sweep | `./gradlew test --tests "com.catspell.api.moderation.sanction.SanctionRouteSweepIntegrationTest"` | ✅ exists |

### Sampling Rate
- **Per task commit:** the single new test class touched (`./gradlew test --tests "<FQCN>"`).
- **Per wave merge:** `./gradlew test --tests "com.catspell.api.moderation.*" --tests "com.catspell.api.admin.*"`.
- **Phase gate:** full `./gradlew test` green before `/gsd-verify-work`.

### Wave 0 Gaps
- [ ] `src/test/kotlin/com/catspell/api/moderation/triage/ReportTriageTestSupport.kt` — JDBC seeding of reports in every state (supply `status` and all NOT NULL columns because the create-drop schema has no defaults), photo + owner seeding (reuse `ModerationTestSupport.seedUserPhoto/seedCatPhoto`), `race(...)` helper (copy of the `AdminAccountLifecycleIntegrationTest` pattern), admin seeding via `AdminTestSupport.authenticated(email)` (two distinct admins for race/ownership tests).
- [ ] `ReportsV30MigrationTest` — private database, stepwise Flyway to V29 then latest (pattern: `BannedEmailV28UpgradeTest`), plus a `validate` boot (pattern: `ModerationV29MigrationTest`).
- [ ] Spike test (first grouped-list test) that proves native-query `Instant`/`UUID` binding and the row-value keyset (A3, A5) before the remaining list tests are built on it.
- [ ] Extend `AdminAuditIntegrationTest.table()` with seven entries; extend `AdminDocsConsistencyTest.ADMIN_ROUTES`.
- [ ] Framework install: none.

## Security Domain

`security_enforcement` is enabled (key present and not `false`; `security_asvs_level: 1`, `security_block_on: high`). [VERIFIED: .planning/config.json]

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | no (inherited) | Admin JWT + TOTP built in Phase 19; new routes sit behind the order-1 chain |
| V3 Session Management | no (inherited) | Admin sessions live-checked per request (Phase 19) |
| V4 Access Control | yes | `/api/admin/**` -> `hasRole("ADMIN")`; claim ownership enforced in the UPDATE/validation (only the claiming admin may resolve/release); user photo-report endpoint behind the app JWT chain and sanction gate; `InteractionPolicy` pretend-not-exist for hidden pairs |
| V5 Input Validation | yes | Bean validation (`@NotNull`, `@NotBlank`, `@Size(max=1000)` reason, `@Size(max=100)` ids), strict enum parsing, fixed-message cursor errors, bound parameters only (no request value concatenated into SQL; dynamic SQL is limited to constant fragments) |
| V6 Cryptography | no | None added; never hand-roll |
| V7 Logging / Error Handling | yes | Audit row per mutation, same transaction; no reporter identity in audit `details`, logs or error bodies; conflict messages list only ids the admin supplied |
| V8 Data Protection | yes | Reporter identity minimised: absent from list/detail types, revealed only by an audited call, `Cache-Control: no-store` on reveal |
| V11 Business Logic | yes | State machine enforced by conditional UPDATE and a DB CHECK; bulk all-or-nothing; replay/duplicate ids rejected |

### Known Threat Patterns for Spring/JPA/PostgreSQL admin API

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Double-claim / lost update race | Tampering | Conditional `UPDATE ... WHERE status='OPEN'`, row count checked |
| Deadlock via overlapping bulk resolves | Denial of Service | Sorted ids + `SELECT ... ORDER BY id FOR UPDATE`, capped list |
| Reporter de-anonymisation through side channels (audit, logs, exceptions, caching, counts) | Information Disclosure | Reporter-free DTO types, canary test, no-store on reveal, distinct-reporter count only |
| Report-flooding / harassment through photo reports | DoS / Repudiation | Shared per-reporter bucket (5/hour default), guard order that burns no token on invalid input |
| Photo-id enumeration via differing errors | Information Disclosure | 404 for missing, not ACTIVE and hidden alike; the self-report 400 only tells a user about their own photo |
| IDOR on admin routes | Elevation of Privilege | Admin chain is the boundary; claim ownership checked server-side against `AdminPrincipal`, never the request body |
| SQL injection in dynamic grouped query | Tampering | Constant SQL fragments, bound parameters, enum-validated `status` |
| Cursor tampering | Tampering | Versioned, canonical-encoding cursor, fixed 400 message that never echoes input |
| Audit evasion | Repudiation | `AdminAuditService.record` is `Propagation.MANDATORY`; mutation and audit commit or roll back together; table is trigger-protected against UPDATE/DELETE/TRUNCATE (V26) |

## Sources

### Primary (HIGH confidence) - read this session
- `src/main/kotlin/com/catspell/api/moderation/model/Report.kt`, `ReportRepository.kt`, `ReportRequest.kt`, `ReportResponse.kt`, `ReportCategory.kt`, `PhotoKind.kt`, `UserWarning.kt`, `UserWarningRepository.kt`, `UserSanction.kt`, `UserSanctionRepository.kt`, `SanctionReasonCode.kt`, `BlockRepository.kt`, `AdminModerationDtos.kt`
- `src/main/kotlin/com/catspell/api/moderation/service/ReportService.kt`, `WarningService.kt`, `PhotoRemovalService.kt`, `BlockService.kt`, `InteractionPolicy.kt`, `AccountAccessGate.kt`; `controller/ReportController.kt`, `AdminModerationController.kt`; `event/ReportEvents.kt`, `ReportNotificationListener.kt`
- `src/main/kotlin/com/catspell/api/admin/action/AdminModerationActions.kt`, `admin/audit/*` (`AdminAuditService`, `AdminAuditAction`, `AuditQueryService`, `AuditDtos`, `AuditController`, `AdminAuditLogRepository`, `AdminRequestMeta(Resolver)`), `admin/config/AdminSecurityConfig.kt`, `AdminClockConfig.kt`, `admin/security/AdminPrincipal.kt`
- `src/main/kotlin/com/catspell/api/common/exception/Exceptions.kt`, `GlobalExceptionHandler.kt`, `common/ratelimit/RateLimitBuckets.kt`, `common/security/RateLimitFilter.kt`, `common/config/SecurityConfig.kt` (matchers), `profile/model/UserPhoto.kt`, `UserPhotoRepository.kt`, `cat/model/CatPhoto.kt`, `CatPhotoRepository.kt`, `CatProfile.kt`, `auth/model/User.kt`, `UserRepository.kt`, `discovery/service/DiscoveryService.kt` (hidden-pair 404 pattern)
- `src/main/resources/db/migration/V21`, `V26` (grep), `V27`, `V29`; `application.yml` (main and test); `build.gradle.kts`
- Tests: `BaseIntegrationTest`, `AdminAuditIntegrationTest`, `AdminDocsConsistencyTest`, `AdminRouteDiscovery`, `AdminTestSupport`, `AdminTestConfig`, `AdminWarnIntegrationTest`, `ModerationTestSupport`, `ModerationV29MigrationTest`, `BannedEmailV28UpgradeTest`, `AdminAccountLifecycleIntegrationTest` (race helper), `SanctionRouteSweepIntegrationTest`, `ReportEndpointIntegrationTest`
- `.planning/phases/22-reports-triage/22-CONTEXT.md`, `.planning/phases/21-.../21-CONTEXT.md`, `.planning/phases/19-.../19-CONTEXT.md` (D-08..D-11), `.planning/REQUIREMENTS.md`, `.planning/ROADMAP.md` Phase 22, `docs/openapi.yaml` (`/api/reports`), `docs/CONFIGURATION.md` (audit table rows), `docs/TESTING.md`, `AGENTS.md`

### Secondary (MEDIUM confidence)
- [CITED: postgresql.org/docs/16/transaction-iso.html] READ COMMITTED update re-evaluation (cited from training knowledge of the official docs; not re-fetched this session)
- [CITED: postgresql.org/docs/16/sql-expressions.html] aggregate `FILTER`, row-wise comparison (same note)

### Tertiary (LOW confidence)
- Hibernate 7 enum-literal and native-parameter binding behaviours (A1, A3): training knowledge only, to be proven by Wave 0 tests.

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH - no new dependencies; every building block read in the repo
- Architecture: HIGH - mirrors existing, tested Phase 19/21 patterns; concurrency design relies on documented PostgreSQL semantics
- Pitfalls: HIGH for repo-test coupling (read the tests); MEDIUM for Hibernate/Postgres binding details (A1-A3)

**Research date:** 2026-12-15
**Valid until:** 2027-01-14 (stable internal codebase; re-check if Phase 23 or any admin-route change lands first)
