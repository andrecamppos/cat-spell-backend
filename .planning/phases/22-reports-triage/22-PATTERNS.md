# Phase 22: Reports Triage - Pattern Map

**Mapped:** 2026-12-15
**Files analyzed:** 22 (new/modified)
**Analogs found:** 21 / 22
All analogs are git-tracked source under `src/` (verified `git ls-files` on repositories; no capability mirrors involved).

Base path for Kotlin: `src/main/kotlin/com/catspell/api/` (abbrev `K/`). Tests: `src/test/kotlin/com/catspell/api/` (abbrev `T/`).

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match |
|---|---|---|---|---|
| `src/main/resources/db/migration/V30__reports_triage.sql` | migration | schema | `V21__create_reports_table.sql` (+ V29 style) | role-match |
| `K/moderation/model/Report.kt` (EDIT) | model | CRUD | itself; `UserWarning.kt` for plain-UUID admin refs | exact |
| `K/moderation/model/ReportStatus.kt`, `ReportOutcome.kt` | model (enum) | n/a | `PhotoKind.kt`, `SanctionReasonCode.kt` | role-match |
| `K/moderation/model/ReportRepository.kt` (EDIT) | repository | CRUD / conditional update | `profile/model/UserPhotoRepository.kt` (`markQuarantineDone`, `findByIdForUpdate`) | exact |
| `K/moderation/model/PhotoReportRequest.kt` | DTO | request-response | `ReportRequest.kt` | exact |
| `K/moderation/service/ReportService.kt` (EDIT `reportPhoto`) | service | request-response | itself `report()` | exact |
| `K/moderation/controller/ReportController.kt` (EDIT) | controller | request-response | itself `report()` | exact |
| `K/moderation/event/ReportEvents.kt` (EDIT) | event | event-driven | itself | exact |
| `K/profile/model/UserPhotoRepository.kt`, `K/cat/model/CatPhotoRepository.kt` (EDIT `findActiveOwnerId`) | repository | CRUD | same files (`@Query` style) | exact |
| `K/admin/audit/AdminAuditAction.kt` (EDIT) | enum | n/a | itself | exact |
| `K/admin/report/ReportTriageService.kt` | service | CRUD, audited mutation | `K/admin/action/AdminModerationActions.kt` | exact |
| `K/admin/report/AdminReportController.kt` | controller | request-response | `K/moderation/controller/AdminModerationController.kt` | exact |
| `K/admin/report/ReportQueueQueryService.kt` | service | read-only keyset list | `K/admin/audit/AuditQueryService.kt` | role-match (native SQL instead of Criteria) |
| `K/admin/report/ReportTriageDtos.kt` (requests, responses, cursors) | DTO | request-response | `moderation/model/AdminModerationDtos.kt` + `admin/audit/AuditDtos.kt` | exact |
| `K/moderation/model/ReportRepository` category-count query | repository | aggregate | `AuditQueryService` EntityManager use | partial |
| `T/moderation/triage/ReportTriageTestSupport.kt` | test support | seed | `T/moderation/ModerationTestSupport` + `T/admin/AdminTestSupport.kt` | role-match |
| `T/moderation/triage/ReportsV30MigrationTest.kt` | test | migration | `T/moderation/sanction/BannedEmailV28UpgradeTest.kt`, `T/moderation/admin/ModerationV29MigrationTest.kt` | exact |
| `T/moderation/triage/Report*IntegrationTest.kt` (claim, race, resolve, bulk, reveal, groups, detail) | test | request-response | `T/admin/AdminAccountLifecycleIntegrationTest.kt` (race), `AdminWarnIntegrationTest` | role-match |
| `T/moderation/triage/PhotoReportEndpointIntegrationTest.kt` | test | request-response | `ReportEndpointIntegrationTest` | exact |
| `T/admin/AdminAuditIntegrationTest.kt` (EDIT `table()`) | test | coverage table | itself `Entry`/`Prepared` | exact |
| `T/admin/AdminDocsConsistencyTest.kt` (EDIT `ADMIN_ROUTES`) | test | docs | itself | exact |
| `docs/openapi.yaml`, `docs/CONFIGURATION.md`, `src/main/resources/application.yml` (EDIT) | docs/config | n/a | existing admin ops, audit-action table rows | exact |

## Pattern Assignments

### `V30__reports_triage.sql` (migration)
**Analog:** `src/main/resources/db/migration/V21__create_reports_table.sql` (current schema, all 9 lines)
```sql
CREATE TABLE reports (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id  UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    reported_id  UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    category VARCHAR(32) NOT NULL, details VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_reports_no_self CHECK (reporter_id <> reported_id), ...);
CREATE INDEX idx_reports_reported ON reports(reported_id);
```
Constraint naming: `chk_reports_*`, indexes `idx_reports_*`. Use the full DDL in 22-RESEARCH.md "V30 migration (shape)" (ADD COLUMN status NOT NULL DEFAULT 'OPEN' makes legacy rows OPEN; drop NOT NULL on reporter_id; FK re-created `ON DELETE SET NULL`). The inline FK name `reports_reporter_id_fkey` is assumed; the migration test must confirm (or use a `DO $$` lookup).

### `Report.kt` (EDIT)
**Analog:** current `K/moderation/model/Report.kt` lines 1-40: constructor-property JPA entity, `@ManyToOne(fetch = LAZY) @JoinColumn(name="reporter_id", nullable=false) var reporter: User`, `@Enumerated(EnumType.STRING) @Column(name="category", nullable=false, length=32)`, `equals` on id, `hashCode = javaClass.hashCode()`.
Change: `reporter: User?` with `nullable = true`; append new fields **with defaults** after `createdAt` so existing `Report(reporter=, reported=, category=, details=)` calls still compile (test schema is Hibernate create-drop, so Kotlin defaults carry `status`). Admin refs are plain `UUID?` columns (no `@ManyToOne`), as in `UserWarning.kt`.

### `ReportRepository.kt` (EDIT)
**Analog:** `K/profile/model/UserPhotoRepository.kt` lines 31-32 (`@Query("SELECT p FROM UserPhoto p WHERE p.id = :id") findByIdForUpdate`, with `@Lock(PESSIMISTIC_WRITE)` above) and lines 42-49 (conditional `@Modifying @Query("UPDATE ... WHERE ... AND p.quarantineState = 'PENDING'") fun markQuarantineDone(...): Int`). Current repo is 8 lines: `interface ReportRepository : JpaRepository<Report, UUID> { fun countByReportedId(...) }`.
Add: `claim/release/takeover` as `@Modifying(clearAutomatically = true, flushAutomatically = true)` returning `Int`, enum values bound as `:from/:to` params; `@Lock(PESSIMISTIC_WRITE) @Query("SELECT r FROM Report r WHERE r.id IN :ids ORDER BY r.id") fun findAllByIdForUpdate(ids: List<UUID>)`. On 0 rows: `existsById` -> `AdminConflictException` else `ResourceNotFoundException`.

### `ReportService.kt` `reportPhoto` (EDIT)
**Analog:** `K/moderation/service/ReportService.kt` lines 21-70. Key excerpts to keep/extend:
```kotlin
private val reporterBuckets = RateLimitBuckets(perReporterCapacity, Duration.ofHours(perReporterRefillHours), maxTrackedKeys)
private fun reporterBucket(reporterId: UUID): Bucket = reporterBuckets.bucketFor(reporterId.toString())
@Transactional
fun report(...): UUID {
    if (reporterId == reportedId) throw SelfReportException()
    if (!userRepository.existsById(reportedId)) throw ResourceNotFoundException("User not found")
    if (!reporterBucket(reporterId).tryConsume(1)) {
        throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports. Try again later.")
    }
    val saved = reportRepository.save(Report(reporter = userRepository.getReferenceById(reporterId), reported = ..., category = category, details = details))
    if (alsoBlock) blockService.block(reporterId, reportedId)
    eventPublisher.publishEvent(ReportCreatedEvent(saved.id!!, reporterId, reportedId, category.name, details, saved.createdAt))
    return saved.id!!
}
```
Add `reportPhoto` in the SAME class (shares `reporterBuckets`); extract the tail (save/block/publish) into a private `persistAndNotify(... photoType, photoId)`. Constructor gains `UserPhotoRepository`, `CatPhotoRepository`, `InteractionPolicy`. Guard order: ACTIVE photo owner lookup (404) -> self (`SelfReportException`) -> `interactionPolicy.isHidden(reporterId, ownerId)` (404, see `InteractionPolicy.kt:21`: `gate.isRestricted(target) || gate.isRestricted(viewer) || blockRepository.existsBlockBetween`; used identically in `discovery/service/DiscoveryService.kt:120,165,229`) -> bucket (429). Open question A4: isHidden also hides sanctioned owners; confirm.

### `ReportController.kt` (EDIT) + `PhotoReportRequest.kt`
**Analog:** `K/moderation/controller/ReportController.kt` lines 21-38 (`@RequestMapping("/api/reports")`, `@PostMapping fun report(@Valid @RequestBody request)`, `ResponseEntity.status(HttpStatus.CREATED).body(ReportResponse(reportId))`, `extractUserId()` from `SecurityContextHolder`). Add `@PostMapping("/photos")` the same way. `PhotoReportRequest` copies `ReportRequest.kt`:
```kotlin
data class ReportRequest(val reportedUserId: UUID, val category: ReportCategory,
    @field:NotBlank(message = "details is required") @field:Size(max = 1000, message = "details must be at most 1000 characters") val details: String,
    val alsoBlock: Boolean = false)
```
`photoType` as `String` mapped via `PhotoKind.fromPathSegment(...)` (`PhotoKind.kt:186`, case-sensitive `user`/`cat`; null -> `IllegalArgumentException` -> 400). Store `kind.name` ("USER"/"CAT") in `photo_type`, matching the V30 CHECK.

### Photo owner lookups (EDIT `UserPhotoRepository`, `CatPhotoRepository`)
**Analog:** same files, `@Query` JPQL style with `@Param` (e.g. UserPhotoRepository lines 24-25, 31-32). Add `@Query("SELECT p.user.id FROM UserPhoto p WHERE p.id = :id AND p.status = 'ACTIVE'") fun findActiveOwnerId(@Param("id") id: UUID): UUID?`, and `p.catProfile.user.id` for cat photos. Status is a `String` attribute so the literal compare is safe.

### `ReportEvents.kt` (EDIT)
Append `val photoType: String? = null, val photoId: UUID? = null` with defaults (do not reorder positional args; `ReportEmailRenderer`/listener/`ReportNotificationIntegrationTest` depend on it).

### `AdminAuditAction.kt` (EDIT)
**Analog:** `K/admin/audit/AdminAuditAction.kt` (enum tail `... USER_WARNED, USER_SUSPENDED, USER_BANNED, SANCTIONS_LIFTED, PHOTO_REMOVED`). Append `REPORT_CLAIMED, REPORT_RELEASED, REPORT_TAKEN_OVER, REPORT_RESOLVED, REPORT_DISMISSED, REPORTER_REVEALED`. Each must also appear backticked in `docs/CONFIGURATION.md`.

### `ReportTriageService.kt` (service, audited mutation)
**Analog:** `K/admin/action/AdminModerationActions.kt` (243 lines). Imports (lines 3-30) and structure to copy:
```kotlin
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import java.time.Clock
...
@Service
class AdminModerationActions(..., private val auditService: AdminAuditService, private val clock: Clock) {
    @Transactional
    fun warn(principal: AdminPrincipal, userId: UUID, reasonCode: SanctionReasonCode, reason: String, meta: AdminRequestMeta): WarnResult {
        if (!userRepository.existsById(userId)) throw ResourceNotFoundException("User not found")   // business rejection BEFORE audit write
        val text = reason.trim()
        ...
        auditService.record(
            action = AdminAuditAction.USER_WARNED, outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId, meta = meta,
            targetType = TARGET_USER, targetId = userId.toString(), reason = text,
            details = "warningId=$warningId; reasonCode=${reasonCode.name}")
```
Rules: one `@Transactional` method per mutation; `AdminAuditService.record` is `Propagation.MANDATORY` (`AdminAuditService.kt:235`) so audit rolls back with the mutation; `Clock` injected (never `Instant.now()`); result data classes at top of file (`WarnResult` style); `details` never name the reporter; business rejections throw `AdminConflictException(code, msg)` (`common/exception/Exceptions.kt:74`, 409 with code) before any audit write. Resolve/bulk body: Pattern 2 in 22-RESEARCH.md. TTL via `@Value("\${app.report.claim-ttl-minutes:240}")` (inline default, same as `AccountAccessGate`/`ReportService` `@Value("\${app.report.per-reporter-capacity:5}")`). Triage must NOT call WarningService/SanctionService/PhotoRemovalService (record-only, D-01).

### `AdminReportController.kt`
**Analog:** `K/moderation/controller/AdminModerationController.kt` lines 33-70:
```kotlin
@RestController
@RequestMapping("/api/admin")
class AdminModerationController(private val adminModerationActions: AdminModerationActions, private val metaResolver: AdminRequestMetaResolver) {
    @PostMapping("/users/{id}/warn")
    fun warn(@PathVariable id: UUID, @Valid @RequestBody body: WarnUserRequest,
             @AuthenticationPrincipal principal: AdminPrincipal, request: HttpServletRequest): ResponseEntity<WarnUserResponse> {
        val result = adminModerationActions.warn(principal = principal, userId = id, reasonCode = body.reasonCode!!,
            reason = body.reason!!.trim(), meta = metaResolver.from(request))
        return ResponseEntity.ok(WarnUserResponse(result.warningId))
```
GET list endpoints mirror `K/admin/audit/AuditController.kt` 171-199: `@RequestMapping`, `@RequestParam(defaultValue = "50") limit: Int`, `@RequestParam(required = false) cursor: String?`, `ResponseEntity.ok(service.list(...))`. Reveal response adds `.header("Cache-Control", "no-store")`. No auth code needed: `/api/admin/**` chain already enforces admin JWT.

### `ReportQueueQueryService.kt`
**Analog:** `K/admin/audit/AuditQueryService.kt` lines 98-154: `@Service`, `EntityManager`, `@Transactional(readOnly = true)`, `limit.coerceIn(MIN_LIMIT, MAX_LIMIT)` (1..200), fetch `pageSize + 1`, `hasMore = rows.size > pageSize`, `nextCursor` null on last page, `parseEnum` with fixed-message `IllegalArgumentException("Unknown 'x' value")`, `ceilToMicros` helper for Instant bounds. Differences: group list uses `entityManager.createNativeQuery` with the constant SQL in RESEARCH Pattern 3 (4 constant variants, bound params only); per-user detail may use Criteria/JPQL exactly like `AuditQueryService`. Spike-test native Instant/UUID binding first (A3).

### Cursor objects (`ReportTriageDtos.kt`)
**Analog:** `AuditCursor` in `K/admin/audit/AuditDtos.kt:48-70`:
```kotlin
object AuditCursor {
    private const val PREFIX = "v1:"; private const val INVALID = "Invalid cursor"
    fun encode(id: Long): String = Base64.getUrlEncoder().withoutPadding().encodeToString("$PREFIX$id".toByteArray(Charsets.US_ASCII))
    fun decode(raw: String): Long {
        val id = try { val text = String(Base64.getUrlDecoder().decode(raw), Charsets.US_ASCII)
            if (!text.startsWith(PREFIX)) throw IllegalArgumentException(INVALID); text.substring(PREFIX.length).toLongOrNull()
        } catch (_: IllegalArgumentException) { null }
        if (id == null || id <= 0 || encode(id) != raw) throw IllegalArgumentException(INVALID)   // canonical re-encode
        return id }
}
```
Group cursor payload `v1:<openCount>:<sortAtMicros>:<userId>`; detail cursor `v1:<createdAtMicros>:<reportId>`. Page wrapper: `data class AuditPage(items, nextCursor: String?)`.

### Request DTOs (`ReportTriageDtos.kt`)
**Analog:** `K/moderation/model/AdminModerationDtos.kt:13-24` (nullable-with-default fields so missing -> validation 400):
```kotlin
data class WarnUserRequest(
    @field:NotNull val reasonCode: SanctionReasonCode? = null,
    @field:NotBlank @field:Size(max = 1000) val reason: String? = null)
```
All new routes carry mandatory `reason` (required by `AdminAuditIntegrationTest`). Bulk: `@field:NotEmpty @field:Size(max = 100)` on ids; duplicates -> `IllegalArgumentException`. List/detail response types must contain no reporter property (D-14).

### Tests

**`ReportsV30MigrationTest`** — analogs `T/moderation/sanction/BannedEmailV28UpgradeTest.kt` (private DB, `Flyway.configure()...target("29")`, seed then migrate to latest) and `T/moderation/admin/ModerationV29MigrationTest.kt` (`ddl-auto=validate` boot). Default test profile is Hibernate `create-drop` with Flyway disabled, so defaults/CHECK/FK only provable here; JDBC seeds elsewhere must supply `status`.

**Race tests** — copy the `race(vararg tasks)` helper from `T/admin/AdminAccountLifecycleIntegrationTest.kt` (~line 480-500: `CountDownLatch ready/start`, fixed pool). Use 2-3 threads (Hikari pool 4), call services directly, not inside a test transaction.

**`AdminAuditIntegrationTest`** — `T/admin/AdminAuditIntegrationTest.kt:151-160`:
```kotlin
private class Entry(val method: String, val pattern: String, val action: AdminAuditAction,
                    val targetType: String, val successStatus: Int, val prepare: () -> Prepared)
```
Add one entry per new mutating route (targetType `REPORT`); `prepare` must create a fresh report each call; takeover seeds claim older than TTL from `support.clock`; resolve/dismiss/bulk seed `IN_REVIEW` claimed by the acting admin; bulk entry uses a single id.

**`AdminDocsConsistencyTest`** — add routes to `ADMIN_ROUTES`; add `operationId` + `security: [adminBearer]` per op in `docs/openapi.yaml`; add backticked action names in `docs/CONFIGURATION.md`; document `app.report.claim-ttl-minutes`.

**Clock** — `@Import(AdminTestConfig::class)`, `support.resetClock()` in `@BeforeEach`, `support.clock.advance(...)`.

## Shared Patterns

### Audited admin mutation
**Source:** `K/admin/action/AdminModerationActions.kt` + `AdminAuditService.kt:235-261`. Apply to: every triage mutation (claim, release, takeover, resolve, dismiss, bulk, reveal). `record(action, outcome=SUCCESS, actorAdminId=principal.adminId, meta, targetType="REPORT", targetId=id.toString(), reason, details)`; values truncated to column bounds (targetId 64, reason 1000, details 4000). Rejections throw before the audit write; losers of a race write no audit row.

### Error mapping
**Source:** `common/exception/Exceptions.kt` (`AdminConflictException(code, message)` -> 409 + `code`; `ResourceNotFoundException` -> 404; `IllegalArgumentException` -> 400; `SelfReportException` -> 400). 429 via `ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ...)`.

### Reporter anonymity
**Source:** `AdminModerationActions` KDoc ("Audit `details` never name a reporter"). Apply to all triage DTOs, audit details, exception messages, logs. Only the reveal response type carries reporter data.

### Admin identity / request meta
`@AuthenticationPrincipal principal: AdminPrincipal` + `metaResolver.from(request)` (`AdminRequestMetaResolver`) in every admin controller method.

## No Analog Found

| File / Concern | Reason |
|---|---|
| Native grouped-aggregate SQL with row-value keyset (`ReportQueueQueryService`) | No native SQL aggregate or row-value keyset exists in `src/main`; closest is `AuditQueryService` (Criteria, single-column keyset). Use RESEARCH Pattern 3 and prove with the Wave 0 spike test. |
| `findAllByIdForUpdate` over an id list | Only single-id `FOR UPDATE` lookups exist (`UserPhotoRepository.findByIdForUpdate`); extend with `IN :ids ORDER BY r.id`. |

## Metadata

**Analog search scope:** `K/admin/**`, `K/moderation/**`, `K/profile/model`, `K/cat/model`, `K/discovery/service`, `src/main/resources/db/migration`, `T/admin`, `T/moderation`
**Pattern extraction date:** 2026-12-15
