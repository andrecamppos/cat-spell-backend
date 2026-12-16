# Phase 23: Photo Review Queue - Pattern Map

**Mapped:** 2026-12-16
**Files analyzed:** 17 (9 new, 8 modified)
**Analogs found:** 17 / 17 (all analog paths verified git-tracked under `src/main/...`; base `src/main/kotlin/com/catspell/api/` abbreviated `K/`)

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match |
|---|---|---|---|---|
| `db/migration/V31__photo_review_queue.sql` (new) | migration | batch | `V29__moderation_warnings_and_photo_removal.sql` | exact |
| `K/profile/model/UserPhoto.kt` (mod) | model | CRUD | itself (removal columns, lines 57-71) | exact |
| `K/cat/model/CatPhoto.kt` (mod) | model | CRUD | `UserPhoto.kt` | exact |
| `K/profile/service/PhotoService.kt` (mod, line 114) | service | CRUD | itself | exact |
| `K/cat/service/CatPhotoService.kt` (mod, line 117) | service | CRUD | itself | exact |
| `K/moderation/service/PhotoReviewService.kt` (new) | service | CRUD | `K/moderation/service/PhotoRemovalService.kt` | exact |
| `K/admin/photo/AdminPhotoReviewActions.kt` (new) | service (audited tx wrapper) | CRUD | `K/admin/action/AdminModerationActions.kt` `removePhoto` | exact |
| `K/admin/photo/AdminPhotoReviewController.kt` (new) | controller | request-response | `K/moderation/controller/AdminModerationController.kt` + `K/admin/report/AdminReportQueueController.kt` | exact |
| `K/admin/photo/PhotoReviewQueueSql.kt` (new) | utility (constant SQL) | request-response | `K/admin/report/ReportGroupSql.kt` | exact |
| `K/admin/photo/PhotoReviewQueueQueryService.kt` (new) | service (read-only) | request-response | `K/admin/report/ReportQueueQueryService.kt` | exact |
| `K/admin/photo/PhotoReviewQueueDtos.kt` (new, incl. cursor) | model/DTO | request-response | `K/admin/report/ReportQueueDtos.kt` (`ReportGroupCursor`) | exact |
| `K/admin/audit/AdminAuditAction.kt` (mod) | model (enum) | n/a | itself (add `PHOTO_APPROVED`) | exact |
| `K/common/scheduling/PhotoReviewQueueDepthJob.kt` (new) | job | batch/scheduled | `K/common/scheduling/PhotoQuarantineSweeper.kt` | role-match (no gauge analog in repo) |
| `K/admin/config/AdminSecurityConfig.kt` (mod) | config | request-response | itself, line 38 | exact |
| `K/common/security/JwtAuthenticationFilter.kt` (mod) | middleware | request-response | itself, `shouldNotFilter` lines 29-50 | exact |
| `application.yml` main + test, `docs/CONFIGURATION.md`, `docs/openapi.yaml`, `AdminDocsConsistencyTest` `ADMIN_ROUTES` | config/docs/test | n/a | existing quarantine-sweep key and existing admin route entries | exact |
| Tests (queue, approve, V31 upgrade, gauge, actuator security) | test | n/a | `ModerationTestSupport`, `PhotoQuarantineSweeperIntegrationTest`, `ReportTriageTestSupport` | role-match |

## Pattern Assignments

### `V31__photo_review_queue.sql` (migration)
**Analog:** `V29__moderation_warnings_and_photo_removal.sql` lines 22-38. Same two-table ALTER, `REFERENCES admins(id)` FK, partial index per table.
```sql
ALTER TABLE user_photos
    ADD COLUMN removed_at          TIMESTAMPTZ,
    ADD COLUMN removed_by_admin_id UUID REFERENCES admins(id), ...
CREATE INDEX idx_user_photos_quarantine_pending ON user_photos (removed_at) WHERE quarantine_state = 'PENDING';
```
Differences to apply: `review_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED'` (the default is the backfill, so no UPDATE), plus `reviewed_at` and `reviewed_by_admin_id`, a CHECK per table, and partial indexes `ON (created_at, id) WHERE review_status = 'PENDING_REVIEW'`. V29's header comment says "nothing is backfilled"; V31 must say the opposite.

### `UserPhoto.kt` / `CatPhoto.kt` (entities)
**Analog:** `UserPhoto.kt` lines 9-14 (`PhotoStatus` object) and 57-71 (removal columns). Put `object PhotoReviewStatus` next to `PhotoStatus`/`QuarantineState`.
```kotlin
@Column(name = "removed_at") var removedAt: Instant? = null,
@Column(name = "removed_by_admin_id") var removedByAdminId: UUID? = null,
```
Add `@ColumnDefault("'APPROVED'") @Column(name="review_status", nullable=false, length=16) var reviewStatus: String = PhotoReviewStatus.APPROVED`, `reviewedAt: Instant?`, `reviewedByAdminId: UUID?`. The `@ColumnDefault` is required because the test schema is Hibernate `create-drop` with no DB defaults. Without it every raw-JDBC photo seed fails.

### `PhotoService.kt:114` / `CatPhotoService.kt:117` (queue entry, D-02)
Add one line beside the existing transition, in `confirmUpload` only:
```kotlin
photo.status = "ACTIVE"
photo.reviewStatus = PhotoReviewStatus.PENDING_REVIEW   // new
photo.fileSizeBytes = originalBytes.size.toLong()
```
Do not touch `requestUploadUrl`. Do not add review state to any reader.

### `PhotoReviewService.kt` (approve domain logic)
**Analog:** `PhotoRemovalService.kt` (whole file, 87 lines). Copy these pieces:
- Imports (lines 3-15), `@Service`, constructor `(userPhotoRepository, catPhotoRepository, clock: Clock)`.
- Outcome data class: `data class PhotoRemovalOutcome(val photoId: UUID, val ownerUserId: UUID, val applied: Boolean)`.
- Lock and kind dispatch (lines 49-78):
```kotlin
@Transactional
fun remove(kind: PhotoKind, photoId: UUID, ...) = when (kind) {
    PhotoKind.USER -> {
        val photo = userPhotoRepository.findByIdForUpdate(photoId) ?: throw ResourceNotFoundException("Photo not found")
        transition(photoId, requireNotNull(photo.user.id), photo.status) { ...; userPhotoRepository.save(photo) }
    }
    PhotoKind.CAT -> { ... requireNotNull(photo.catProfile.user.id) ... }
}
```
- Single rules function (lines 81-86). For approve, the order is: REMOVED throws `AdminConflictException("PHOTO_REMOVED", ...)` (409), any other non-ACTIVE throws `AdminConflictException("PHOTO_NOT_ACTIVE", "Photo is not active")`, already APPROVED returns `applied=false`, otherwise `mark()` sets `reviewStatus=APPROVED`, `reviewedAt=clock.instant()`, `reviewedByAdminId=adminId`. Note this inverts Phase 21, where REMOVED is a no-op. Here REMOVED is a 409 (D-08).

### `AdminPhotoReviewActions.kt` (audited wrapper)
**Analog:** `AdminModerationActions.kt` `removePhoto` (lines 223-250); class KDoc lines 46-57.
```kotlin
val outcome = photoRemovalService.remove(kind, photoId, principal.adminId, reasonCode, text)
if (!outcome.applied) return RemovePhotoResult(photoId, applied = false)
auditService.record(
    action = AdminAuditAction.PHOTO_REMOVED, outcome = AdminAuditOutcome.SUCCESS,
    actorAdminId = principal.adminId, meta = meta,
    targetType = kind.auditTargetType, targetId = photoId.toString(),
    reason = text, details = "ownerUserId=${outcome.ownerUserId}; reasonCode=${reasonCode.name}")
```
Imports to copy: lines 3-7, 15, 25-26. Differences: class is `@Service` with `@Transactional` on the method. `reason` is nullable (`reason?.trim()?.takeIf { it.isNotEmpty() }`). Use `PHOTO_APPROVED`. Publish NO notice event and NO quarantine event. Do not touch reports (D-10). A no-op writes no audit row.

### `AdminPhotoReviewController.kt`
**Analog (approve route):** `AdminModerationController.kt` lines 112-130.
```kotlin
@PostMapping("/photos/{type}/{photoId}/remove")
fun removePhoto(@PathVariable type: String, @PathVariable photoId: UUID,
    @Valid @RequestBody body: RemovePhotoRequest,
    @AuthenticationPrincipal principal: AdminPrincipal, request: HttpServletRequest): ResponseEntity<RemovePhotoResponse> {
    val kind = PhotoKind.fromPathSegment(type) ?: throw IllegalArgumentException("Unknown photo type")
    ... meta = metaResolver.from(request)
    return ResponseEntity.ok(RemovePhotoResponse(result.photoId, "REMOVED", result.applied))
```
Use `@RequestBody(required = false)` with optional `ApprovePhotoRequest(@field:Size(max = 1000) val reason: String? = null)`. The response is `ApprovePhotoResponse(photoId, "APPROVED", applied)`. Inject `AdminRequestMetaResolver` as that controller does.

**Analog (queue route):** `AdminReportQueueController.kt` lines 16-27.
```kotlin
@RestController @RequestMapping("/api/admin/reports")
@GetMapping("/groups")
fun listGroups(@RequestParam(required = false) status: String?,
    @RequestParam(defaultValue = "50") limit: Int,
    @RequestParam(required = false) cursor: String?) = ResponseEntity.ok(queryService.listGroups(status, limit, cursor))
```
Map `GET /api/admin/photos/review-queue` with `photoType`, `limit`, `cursor`. Both controllers can share the `/api/admin` prefix, since the remove route lives in a different class. Use `@RequestMapping("/api/admin")`, or match the existing remove controller's mapping.

### `PhotoReviewQueueSql.kt`
**Analog:** `ReportGroupSql.kt` (73 lines). Copy:
- `internal object`, constant fragments assembled with `+`, a KDoc stating the fixed result-column order (the mapper is positional), and the "never `:x IS NULL OR`" rationale.
- Cursor fragment (lines 44-48):
```kotlin
" WHERE (-g.open_count, g.sort_at, g.reported_id) > (CAST(:cNegOpen AS bigint), CAST(:cSort AS timestamptz), CAST(:cUser AS uuid))"
private const val ORDER_BY = " ORDER BY g.open_count DESC, g.sort_at ASC, g.reported_id ASC"
```
- Variant selector `fun list(...) = when {...}`. Here that means 3 type scopes (ALL, USER_ONLY, CAT_ONLY) x with/without cursor = 6 constant strings. The CTE `q` (UNION ALL of the two photo tables) and `oc` (open reports) are in RESEARCH Pattern 1. Key becomes `(-open_count, created_at, photo_type, photo_id)`, with `:cType` cast to varchar. Expose a `depthCounts` grouped SQL from the same `q`/`oc` fragments so the metric and queue cannot disagree.

### `PhotoReviewQueueQueryService.kt`
**Analog:** `ReportQueueQueryService.kt` lines 25-73 and 179-184.
```kotlin
@Transactional(readOnly = true)
fun listGroups(status: String?, limit: Int, cursor: String?): ReportGroupPage {
    val pageSize = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
    val after = cursor?.let { ReportGroupCursor.decode(it) }
    val query = entityManager.createNativeQuery(ReportGroupSql.list(...))
    if (after != null) { query.setParameter("cNegOpen", -after.first); ... }
    query.setMaxResults(pageSize + 1)           // size+1 tells us if another page exists
    val rows = query.resultList.map { toGroupRow(it as Array<*>) }
    val hasMore = rows.size > pageSize; val page = rows.take(pageSize)
    val nextCursor = if (hasMore) page.last().let { Cursor.encode(...) } else null
private fun toInstant(value: Any?): Instant = when (value) {
    is Instant -> value; is OffsetDateTime -> value.toInstant(); is Timestamp -> value.toInstant()
    else -> error("Unexpected temporal type ${value?.javaClass}") }
```
Constructor takes `EntityManager` only. Parse `photoType` strictly (`user`/`cat`, else `IllegalArgumentException("Unknown 'photoType' value")`). Map `photo_type` through `PhotoKind.valueOf(..).pathSegment`. Never read a reporter field (D-14). Reading is not audited.

### `PhotoReviewQueueDtos.kt` (page DTOs and cursor)
**Analog:** `ReportQueueDtos.kt` lines 52-99.
```kotlin
data class ReportDetailPage(val items: List<ReportDetailResponse>, val nextCursor: String?)
object ReportGroupCursor { PREFIX="v1:"; INVALID="Invalid cursor"
  encode = Base64.getUrlEncoder().withoutPadding().encodeToString("$PREFIX$openCount:${epochMicros(sortAt)}:$userId"...)
  decode: try { ... } catch (_: RuntimeException) { null }
  if (decoded == null || encode(decoded...) != raw) throw IllegalArgumentException(INVALID)   // canonical re-encode check
```
`epochMicros` and `instantOfMicros` (lines 54-62) are `private` top-level. Make them `internal` and reuse, or duplicate. Cursor format: `v1:<openCount>:<createdAtMicros>:<USER|CAT>:<uuid>`. Reject unknown type. The error message is fixed and never echoes input.

### `AdminAuditAction.kt`
Append `PHOTO_APPROVED` after `PHOTO_REMOVED` (the enum currently ends `REPORTER_REVEALED`). There is no DB CHECK on action values. `AdminDocsConsistencyTest` requires the backticked token in `docs/CONFIGURATION.md` and in the openapi audit-list `action` enum.

### `PhotoReviewQueueDepthJob.kt`
**Analog:** `PhotoQuarantineSweeper.kt` lines 25-50 (convention only). There is no Micrometer usage in the repo, so take the gauge shape from RESEARCH Pattern 4.
```kotlin
@Component
class PhotoQuarantineSweeper(...) {
    private val log = LoggerFactory.getLogger(PhotoQuarantineSweeper::class.java)
    @Scheduled(initialDelayString = "\${app.photos.quarantine-sweep-interval-ms:300000}",
               fixedDelayString   = "\${app.photos.quarantine-sweep-interval-ms:300000}")
    fun sweep() { try { sweepOnce() } catch (e: Exception) { log.warn("Photo quarantine sweep failed") } }
    fun sweepOnce(): Int { ... }     // tests call this directly
```
Copy the `@Scheduled` fixedDelay placeholders, the try/catch with a fixed log message that never includes the exception, and the public `refreshOnce()`. Hold the four `AtomicLong`s as bean fields (Micrometer keeps only a weak reference). Zero-fill missing groups. On failure keep the old values. The test `application.yml` must set the new keys to `86400000`.

### `AdminSecurityConfig.kt` and `JwtAuthenticationFilter.kt` (metric access)
`AdminSecurityConfig.kt:38`: `.securityMatcher("/api/admin/**")` becomes `.securityMatcher("/api/admin/**", "/actuator/metrics", "/actuator/metrics/**")`. The existing `anyRequest().hasRole("ADMIN")` then covers it.

`JwtAuthenticationFilter.shouldNotFilter` (lines 44-50) skips admin paths so a stale or admin Bearer is not answered 401:
```kotlin
path == "/api/admin" ||
path.startsWith("/api/admin/") ||
path.startsWith("/v3/api-docs")
```
Add `path == "/actuator/metrics" || path.startsWith("/actuator/metrics/") ||` and extend the comment. Also set `management.endpoints.web.exposure.include: health,metrics` in both yml files. `HealthEndpointIntegrationTest` "should not expose info endpoint" (anonymous `/actuator/info` returns 401) must stay green.

## Shared Patterns

### In-transaction audit
**Source:** `AdminModerationActions.kt` lines 46-57 and 234-243 (`AdminAuditService.record`, MANDATORY propagation). **Apply to:** `AdminPhotoReviewActions`. The audit row commits or rolls back with the mutation.

### Bound-parameter-only SQL
**Source:** `ReportGroupSql.kt` KDoc lines 3-12 and `ReportQueueQueryService.kt` lines 55-66. **Apply to:** queue and metric SQL. Constant fragments are chosen by booleans, every request value is a bound parameter with an explicit CAST, and there is no untyped NULL.

### Admin errors and conflicts
`AdminConflictException(code, message)` yields 409 via `GlobalExceptionHandler`. `ResourceNotFoundException("Photo not found")` yields 404. `IllegalArgumentException` yields 400 (bad type or cursor).

### Admin auth
Everything under `/api/admin/**` is protected by the order-1 chain. Controllers take `@AuthenticationPrincipal principal: AdminPrincipal`, and no per-route annotation is needed.

### Docs-consistency (build-breaking)
`AdminDocsConsistencyTest.ADMIN_ROUTES` needs `"get" to "/api/admin/photos/review-queue"` and `"post" to "/api/admin/photos/{type}/{photoId}/approve"`. `docs/openapi.yaml` needs operationIds with `security: - adminBearer: []`, plus `PHOTO_APPROVED` in the audit action enum. `docs/CONFIGURATION.md` needs the env var row, the new action token, and an updated Actuator section.

## No Analog Found

| File | Role | Data Flow | Reason |
|---|---|---|---|
| Micrometer `Gauge` registration (inside `PhotoReviewQueueDepthJob`) | job | metrics | No `MeterRegistry`/`Gauge` use exists in the repo. Use RESEARCH Pattern 4. |
| Actuator metrics security tests | test | request-response | The only actuator test is `HealthEndpointIntegrationTest.kt` (anonymous health and info). Extend it for anonymous 401, user token not 200, admin token 200. |

## Metadata

**Analog search scope:** `admin/report`, `admin/action`, `admin/config`, `admin/audit`, `moderation/{service,controller}`, `common/{scheduling,security}`, `profile/{model,service}`, `cat/service`, `db/migration/V29`.
**Files read:** 11 (targeted ranges).
**Tracked-source check:** all paths above come from `git ls-files` output or are existing tracked files. No mirror paths.
**Pattern extraction date:** 2026-12-16
