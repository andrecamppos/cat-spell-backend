# Phase 21: Admin Actions & User Notices - Pattern Map

**Mapped:** 2026-12-13
**Files analyzed:** 22 (new/modified)
**Analogs found:** 21 / 22 (all tracked source under `src/main/kotlin/com/catspell/api/`)

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match |
|---|---|---|---|---|
| `admin/action/AdminModerationActions.kt` | service (audited orchestrator) | CRUD, transactional | `admin/action/AdminOperatorActions.kt` | exact |
| `moderation/controller/AdminModerationController.kt` | controller | request-response | `invite/controller/InviteAdminController.kt` | exact |
| `moderation/model/AdminModerationDtos.kt` | model (DTO) | request-response | `admin/account/AdminAccountDtos.kt` (`CreateAdminRequest`) | exact |
| `admin/audit/AdminAuditAction.kt` (modify) | model (enum) | n/a | itself (append 5 names) | exact |
| `moderation/model/UserWarning.kt`, `UserWarningRepository.kt` | model | CRUD append-only | `moderation/model/UserSanction.kt` | exact |
| `moderation/service/WarningService.kt` | service | CRUD | `moderation/service/SanctionService.kt` | role-match |
| `moderation/service/PhotoRemovalService.kt` | service | CRUD | `profile/service/PhotoService.kt`, `cat/service/CatPhotoService.kt` | role-match |
| `moderation/service/PhotoQuarantineService.kt` | service | file-I/O (S3) | `profile/service/StorageService.kt` | role-match |
| `moderation/event/ModerationNoticeEvents.kt` | event | event-driven | `moderation/event/SanctionEvents.kt` | exact |
| `moderation/event/ModerationNoticeListener.kt` | listener | event-driven async | `moderation/event/ReportNotificationListener.kt` | exact |
| `moderation/event/PhotoQuarantineListener.kt` | listener | event-driven async | `moderation/event/ReportNotificationListener.kt` | exact |
| `email/service/ModerationNoticeEmailRenderer.kt` | utility (renderer) | transform | `email/service/ReportEmailRenderer.kt` (add HtmlUtils escaping) | exact |
| `common/scheduling/PhotoQuarantineSweeper.kt` | job | batch | `common/scheduling/PendingPhotoCleanupJob.kt` | exact |
| `push/service/PushNotificationService.kt` (modify) | service | event-driven | itself (`pushToAllDevices`, lines 72-77) | exact |
| `profile/model/UserPhoto.kt`, `cat/model/CatPhoto.kt` (modify) | model | CRUD | itself (add 5 columns) | exact |
| `profile/service/PhotoService.kt`, `cat/service/CatPhotoService.kt` (modify `deletePhoto`) | service | CRUD | itself (refuse REMOVED, filter renumber) | exact |
| `cat/service/CatProfileService.kt` (modify `deleteCatProfile`) | service | CRUD | itself | exact |
| `db/migration/V29__moderation_warnings_and_photo_removal.sql` | migration | schema | `V27__*.sql` (user_sanctions) | exact |
| `application.yml`, test `application.yml`, `.env.example`, `docs/*` | config | n/a | existing `app.report.operator-email` entries | role-match |
| Tests: `AdminSanctionActionsIntegrationTest`, `AdminWarnIntegrationTest`, `AdminPhotoRemovalIntegrationTest`, `PhotoQuarantineSweeperIntegrationTest`, `ModerationNotice*` | test | request-response | `moderation/ReportNotificationIntegrationTest.kt`, `admin/AdminTestSupport.kt` | role-match |
| `ModerationV29MigrationTest` | test | schema | `moderation/sanction/UserSanctionMigrationTest.kt` | exact |
| Edits: `AdminAuditIntegrationTest.table()`, `AdminDocsConsistencyTest.ADMIN_ROUTES`, `docs/openapi.yaml`, `docs/CONFIGURATION.md` | test/docs | n/a | existing entries | exact |

Package root: `src/main/kotlin/com/catspell/api/`. All analog paths below are relative to it.

## Pattern Assignments

### `admin/action/AdminModerationActions.kt` (service, transactional)

**Analog:** `admin/action/AdminOperatorActions.kt`

**Imports** (lines 1-13):
```kotlin
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
```

**Core pattern** (lines 38-52): one `@Transactional` method per action; domain call first, then the audit row. Business rejections throw BEFORE the audit write.
```kotlin
@Transactional
fun convertWaitlistEntry(principal: AdminPrincipal, entryId: UUID, reason: String, meta: AdminRequestMeta): String {
    val code = waitlistService.convertToInvite(entryId)
    auditService.record(
        action = AdminAuditAction.WAITLIST_CONVERTED,
        outcome = AdminAuditOutcome.SUCCESS,
        actorAdminId = principal.adminId,
        meta = meta,
        targetType = TARGET_WAITLIST_ENTRY,
        targetId = entryId.toString(),
        reason = reason.trim(),
        details = null
    )
    return code
}
```
Phase 21 additions (RESEARCH Patterns 2/3 and "Wrapper skeleton"):
- Inject `Clock`, `UserRepository`, `UserSanctionRepository`, `ApplicationEventPublisher`.
- Lock first: `userRepository.lockById(userId).isEmpty()` -> `ResourceNotFoundException("User not found")`.
- No-op checks (ban with open BAN, lift returning 0, photo already REMOVED) return early with no audit and no event.
- `suspend`: `endsAt = clock.instant().plus(Duration.ofDays(durationDays.toLong()))`; reject if the user has an open BAN with `AdminConflictException("USER_ALREADY_BANNED", ...)`.
- Publish ONE `ModerationNoticeEvent` from the wrapper (not from `SanctionService`). Lift publishes none.
- Target constants: `USER`, `USER_PHOTO`, `CAT_PHOTO`. Put ids in `details`, never a report or reporter id.

---

### `moderation/controller/AdminModerationController.kt` (controller, request-response)

**Analog:** `invite/controller/InviteAdminController.kt` (domain-package controller calling `admin/action`).

**Core pattern** (lines 28-45 of the analog):
```kotlin
@RestController
@RequestMapping("/api/admin/invites")
class InviteAdminController(
    private val adminOperatorActions: AdminOperatorActions,
    private val metaResolver: AdminRequestMetaResolver
) {
    @PostMapping
    fun issue(
        @Valid @RequestBody body: IssueInviteRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<IssueInviteResponse> {
        val code = adminOperatorActions.issueInvite(
            principal = principal, referrerUserId = body.referrerUserId,
            reason = body.reason!!.trim(), meta = metaResolver.from(request)
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(IssueInviteResponse(code))
    }
}
```
Use `@RequestMapping("/api/admin")` with `@PostMapping("/users/{id}/suspend")` etc. and `@PathVariable`. Parse `{type}` with an explicit `when` over `"user"`/`"cat"`, otherwise 400. The admin JWT chain already covers `/api/admin/**` (hasRole ADMIN), so there is no per-route auth code.

---

### `moderation/model/AdminModerationDtos.kt` (DTO)

**Analog:** `admin/account/AdminAccountDtos.kt` (`CreateAdminRequest`, lines 27-40): nullable-with-default fields plus `@field:` annotations, so a missing value yields a 400 with violations instead of a deserialization error.
```kotlin
data class CreateAdminRequest(
    @field:NotBlank @field:Size(max = 255) val email: String? = null,
    @field:NotBlank @field:Size(max = 1000) val reason: String? = null
)
```
Apply to `SuspendUserRequest(reasonCode, reason, durationDays @Min(1) @Max(365))`, `BanUserRequest`, `WarnUserRequest`, `RemovePhotoRequest(reasonCode, reason)`, `LiftSanctionRequest(reason)`. Use `@field:NotNull` on the enum.

---

### `admin/audit/AdminAuditAction.kt` (modify)

Append to the enum, which currently ends `INVITE_ISSUED, WAITLIST_CONVERTED`: `USER_SUSPENDED, USER_BANNED, SANCTIONS_LIFTED, USER_WARNED, PHOTO_REMOVED`. Every name must also be added as a backticked token in `docs/CONFIGURATION.md` and to the `docs/openapi.yaml` audit `action` enum (`AdminDocsConsistencyTest`).

---

### `moderation/model/UserWarning.kt` + `UserWarningRepository.kt` (model, append-only)

**Analog:** `moderation/model/UserSanction.kt` (lines 1-67). Plain UUID columns with no relationship mapping, `@GeneratedValue(strategy = GenerationType.UUID)`, id-based equals/hashCode.
```kotlin
@Entity
@Table(name = "user_sanctions")
class UserSanction(
    @Id @GeneratedValue(strategy = GenerationType.UUID) var id: UUID? = null,
    @Column(name = "user_id", nullable = false) var userId: UUID,
    @Enumerated(EnumType.STRING) @Column(name = "reason_code", nullable = false, length = 32) var reasonCode: SanctionReasonCode,
    @Column(name = "reason_text", length = 1000) var reasonText: String? = null,
    @Column(name = "created_by_admin_id", nullable = false) var createdByAdminId: UUID,
    @Column(name = "report_id") var reportId: UUID? = null
) {
    override fun equals(other: Any?): Boolean { if (this === other) return true
        if (other !is UserSanction) return false
        return id != null && id == other.id }
    override fun hashCode(): Int = javaClass.hashCode()
}
```
`created_at` is `Instant` set from the injected `Clock` (the service supplies it, as `startsAt` is in the sanction).

---

### `moderation/service/WarningService.kt` and `PhotoRemovalService.kt` (service, CRUD)

**Analog:** `moderation/service/SanctionService.kt` (`@Transactional` methods at lines 41, 81, 126; takes `reasonCode` and `reasonText`, appends a row). Read lines 41-140 before implementing. Warn is a plain append (no limits, no access change). `PhotoRemovalService` follows RESEARCH Pattern 5, using `findById` (not the owner-scoped finder) and the raw string statuses `"ACTIVE"`, `"PENDING"`, `"REMOVED"` (as in `PhotoService.kt:114` `photo.status = "ACTIVE"`).

---

### `moderation/service/PhotoQuarantineService.kt` (service, S3 file-I/O)

**Analog:** `profile/service/StorageService.kt` (lines 14-60). Copy the constructor injection and the `@PostConstruct` create-bucket-if-missing shape, and DROP `setPublicReadPolicy()` (D-14: never call `putBucketPolicy`).
```kotlin
@PostConstruct
fun createBucketIfNotExists() {
    try {
        s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
    } catch (e: NoSuchBucketException) {
        s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
    } catch (e: Exception) {
        log.warn("Could not check/create S3 bucket '{}': {}", bucket, e.message)
    }
    // NO setPublicReadPolicy() here
}
```
Inject `@Value("\${storage.s3.bucket}")` and `@Value("\${storage.s3.quarantine-bucket}")`. Copy-then-delete per key: see the RESEARCH "Copy-then-delete" example. The `markDone` update runs in its own short `@Transactional`, never across S3 I/O.

---

### `moderation/event/ModerationNoticeEvents.kt` (event)

**Analog:** `moderation/event/SanctionEvents.kt` (a data class of ids/primitives):
```kotlin
data class SanctionChangedEvent(val userId: UUID, val closeSessions: Boolean)
```
Define `ModerationNoticeEvent(userId, kind, referenceId, reasonCode, reasonText, endsAt)` and `PhotoQuarantineRequestedEvent(kind, photoId)`. Ids and strings only, no entities, no email address, no report fields.

---

### `moderation/event/ModerationNoticeListener.kt` and `PhotoQuarantineListener.kt` (listener, async)

**Analog:** `moderation/event/ReportNotificationListener.kt` (lines 1-42).

**Imports:**
```kotlin
import com.catspell.api.email.service.EmailSender
import com.catspell.api.email.service.sendLogged
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
```
**Core pattern:**
```kotlin
@Async
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
fun onReportCreated(event: ReportCreatedEvent) {
    try {
        emailSender.sendLogged(reportEmailRenderer.render(operatorEmail, event), "operator-report")
    } catch (e: Exception) {
        log.warn("Operator report email failed for report {}: {}", event.reportId, e.message)
    }
}
```
Differences: the notice listener resolves the address with `userRepository.findById(event.userId)` and uses TWO separate try/catch blocks (email, then push) so an email failure does not skip the push. Log kind and ids only; do NOT log `e.message` (it may carry an address) or the reason text. The appeal address comes from `@Value("\${app.moderation.appeal-email}")` with an `init { require(appealEmail.isNotBlank()) }` (D-10).

---

### `email/service/ModerationNoticeEmailRenderer.kt` (renderer, transform)

**Analog:** `email/service/ReportEmailRenderer.kt` (lines 1-50): `@Component`, `render(...)` returns `EmailMessage(to, subject, htmlBody, textBody)` with `trimIndent()` raw-string bodies.
```kotlin
return EmailMessage(to = operatorEmail, subject = subject, htmlBody = htmlBody, textBody = textBody)
```
Required deviations: the analog interpolates `${event.details}` unescaped, so do NOT copy that. Wrap every interpolated value in the HTML body with `org.springframework.web.util.HtmlUtils.htmlEscape`, keep the subject fixed text per kind, and map `SanctionReasonCode` to labels with an exhaustive `when`.

---

### `common/scheduling/PhotoQuarantineSweeper.kt` (job, batch)

**Analog:** `common/scheduling/PendingPhotoCleanupJob.kt` (lines 18-37). `SchedulingConfig` already carries `@EnableScheduling`.
```kotlin
@Component
class PendingPhotoCleanupJob(private val photoService: PhotoService, private val catPhotoService: CatPhotoService) {
    private val log = LoggerFactory.getLogger(PendingPhotoCleanupJob::class.java)

    @Scheduled(
        initialDelayString = "\${app.photos.cleanup-interval-ms:900000}",
        fixedDelayString = "\${app.photos.cleanup-interval-ms:900000}"
    )
    fun expireStalePending() {
        try { ... } catch (e: Exception) { log.warn("Pending photo cleanup failed: {}", e.message) }
    }
}
```
Use property `app.photos.quarantine-sweep-interval-ms:300000`, an outer try/catch, plus a per-row try/catch inside the batch loop.

---

### `push/service/PushNotificationService.kt` (modify)

**Analog:** itself. Lines 28-30 and 51 show the gate; lines 72-77 the fan-out:
```kotlin
if (userIds.any { accountAccessGate.isRestricted(it) }) return   // line 30, notifyMatch
...
private fun pushToAllDevices(userId: UUID, payload: PushPayload) {
    deviceTokenRepository.findAllByUserIdAndActiveTrue(userId).forEach { device ->
        pushSendService.send(device.token, payload)
    }
}
```
Add `fun notifyModerationNotice(userId: UUID, payload: PushPayload) = pushToAllDevices(userId, payload)` with NO `isRestricted` check (D-12). `data = mapOf("type" to "moderation_notice", "kind" to ...)`; leave the existing methods unchanged.

---

### `profile/model/UserPhoto.kt` and `cat/model/CatPhoto.kt` (modify)

**Analog:** `UserPhoto.kt` lines 14-48 (nullable `var` columns with an explicit `@Column(name=...)`). Add `removedAt: Instant?`, `removedByAdminId: UUID?`, `removalReasonCode: String?` (length 32), `removalReason: String?` (length 1000), `quarantineState: String?` (length 10). Main config uses `ddl-auto: validate`, so entity columns must match V29 exactly.

---

### Modify owner delete paths (Pitfall 1)

Files: `profile/service/PhotoService.kt` and `cat/service/CatPhotoService.kt` (`deletePhoto`), and `cat/service/CatProfileService.kt` (`deleteCatProfile`). Read each before editing. Required changes: `deletePhoto` throws `ResourceNotFoundException` when `status == "REMOVED"`; the `display_order` renumber filters out REMOVED rows; `deleteCatProfile` makes a best-effort synchronous quarantine of the cat's PENDING-state REMOVED photos before the cascade.

---

### `db/migration/V29__moderation_warnings_and_photo_removal.sql` (migration)

**Analog:** `V27__*.sql` (user_sanctions): a header comment explaining intent, `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`, FKs with no `ON DELETE` on `users`/`admins`, `report_id UUID REFERENCES reports(id) ON DELETE SET NULL`, `TIMESTAMPTZ ... DEFAULT NOW()`, and a partial index.
```sql
CREATE TABLE user_sanctions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id),
    reason_code VARCHAR(32) NOT NULL,
    reason_text VARCHAR(1000),
    created_by_admin_id UUID NOT NULL REFERENCES admins(id),
    report_id UUID REFERENCES reports(id) ON DELETE SET NULL
);
CREATE INDEX idx_user_sanctions_active ON user_sanctions (user_id) WHERE lifted_at IS NULL;
```
Use the full V29 sketch in RESEARCH Pattern 7. Do NOT add a BEFORE TRUNCATE trigger (`BaseIntegrationTest.cleanDatabase` truncates all tables).

---

### Tests

- **Async notice IT:** `src/test/kotlin/com/catspell/api/moderation/ReportNotificationIntegrationTest.kt` (`@Primary` MockK `EmailSender` in a `@TestConfiguration`, Awaitility `await().atMost(...).untilAsserted`). Tests must NOT be `@Transactional`.
- **Admin HTTP tests:** `src/test/kotlin/com/catspell/api/admin/AdminTestSupport.kt` (`authenticated()` gives a real admin row; FKs need real admins in Flyway-backed tests).
- **V29 migration test:** `src/test/kotlin/com/catspell/api/moderation/sanction/UserSanctionMigrationTest.kt` (`spring.flyway.enabled=true`, `ddl-auto=validate`, does not extend `BaseIntegrationTest`).
- **Startup-failure test:** model on `AdminPropertiesStartupTest`.
- **Drift guards to edit:** `AdminAuditIntegrationTest.table()` (+5 entries), `AdminDocsConsistencyTest.ADMIN_ROUTES` (+5 routes).

## Shared Patterns

### Same-transaction audit
**Source:** `admin/action/AdminOperatorActions.kt` lines 38-52. `AdminAuditService.record` is MANDATORY propagation, so the wrapper must own the `@Transactional`. Limits: targetType 32, targetId 64, reason 1000.
**Apply to:** all five admin actions.

### Async AFTER_COMMIT, swallow-logged
**Source:** `moderation/event/ReportNotificationListener.kt` lines 28-37. No custom `Executor` bean (it would hijack every `@Async`).
**Apply to:** the notice and quarantine listeners.

### Admin auth boundary and acting admin
**Source:** `invite/controller/InviteAdminController.kt`. The admin comes only from `@AuthenticationPrincipal AdminPrincipal`; the meta from `AdminRequestMetaResolver.from(request)`.
**Apply to:** the new controller.

### Required-property fail-fast
**Source:** `WaitlistService` init `require(...)` and `AdminBeansConfig`. The main `application.yml` uses `${ENV:}`, the test `application.yml` fully shadows main (add `app.moderation.appeal-email` and `storage.s3.quarantine-bucket` there), and `.env.example` and `docs/CONFIGURATION.md` get entries.
**Apply to:** the notice listener (appeal email) and the quarantine service (bucket).

### Email send
**Source:** `email/service/EmailSender.kt` (`EmailMessage`, extension `sendLogged`). Never log the address or body.

## No Analog Found

| File | Role | Reason |
|---|---|---|
| S3 `copyObject` copy-then-delete | service | No existing copy code; use the RESEARCH "Copy-then-delete" example (verified against s3-2.25.60). `StorageService.objectExists` catches `NoSuchKeyException` from `headObject`, so mirror that. |

## Metadata

**Analog search scope:** `admin/`, `moderation/`, `invite/`, `email/`, `push/`, `profile/`, `cat/`, `common/scheduling/`, `db/migration`, `src/test`
**Files read:** AdminOperatorActions, ReportNotificationListener, PendingPhotoCleanupJob, InviteAdminController, ReportEmailRenderer, UserSanction, PushNotificationService (excerpt), UserPhoto, StorageService (excerpt), AdminAccountDtos, AdminAuditAction, SanctionEvents, V27 (excerpt)
**Tracked-source check:** all analogs live under `src/main` and `src/test`. No `.gsd/capabilities` mirror paths are used.
**Pattern extraction date:** 2026-12-13
