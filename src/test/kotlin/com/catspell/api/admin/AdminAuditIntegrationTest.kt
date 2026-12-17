package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.triage.ReportTriageTestSupport
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import org.apache.commons.codec.binary.Base32
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * ADM-12 / D-08 / D-09 across the whole operator surface. A coverage table keyed by route and method must list every
 * mutating admin route that is not one of the five own-session auth routes, so a later phase cannot add an unaudited
 * mutation or one without a mandatory reason: the forward-protection test fails and names the route. A canary scan
 * proves no secret pushed through the real flows reaches any column of the audit table.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, AdminAuditIntegrationTest.MockEmailConfig::class)
@TestPropertySource(properties = ["app.waitlist.invite-send-timeout-ms=1000"])
class AdminAuditIntegrationTest : BaseIntegrationTest() {

    @TestConfiguration
    class MockEmailConfig {
        @Bean
        @Primary
        fun emailSender(): EmailSender = mockk(relaxed = true)
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var totpService: TotpService
    @Autowired lateinit var emailSender: EmailSender

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var handlerMapping: RequestMappingHandlerMapping

    private lateinit var acting: AdminSeed
    private var sequence = 0

    @BeforeEach
    fun setUp() {
        support.resetClock()
        clearMocks(emailSender)
        every { emailSender.send(any()) } returns EmailResult(EmailSendStatus.SUCCESS, messageId = "test")
        sequence = 0
        acting = support.authenticated("acting@example.com")
    }

    // ---- helpers ----

    private fun json(result: ResultActions): JsonNode = objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun auditCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Int::class.java)!!

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun latestAudit(): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log ORDER BY id DESC LIMIT 1")

    private fun postJson(path: String, body: Map<String, Any?>, token: String? = null): ResultActions {
        val request = post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun auditList(token: String, query: String = "limit=100"): JsonNode =
        json(mockMvc.perform(get("/api/admin/audit?$query").header("Authorization", support.bearer(token))).andExpect(status().isOk))["items"]

    private fun codeFor(secret: ByteArray): String = totpService.code(secret, totpService.currentStep())

    private fun wrongCodeFor(secret: ByteArray): String =
        (3..40).map { totpService.code(secret, totpService.currentStep() + it) }
            .first { candidate -> (-1..1).none { totpService.code(secret, totpService.currentStep() + it) == candidate } }

    /** Seeds one waitlist row supplying every NOT NULL column (the create-drop test schema has no DB defaults). */
    private fun seedEntry(email: String, status: String): UUID {
        val id = UUID.randomUUID()
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        jdbcTemplate.update(
            """
            INSERT INTO waitlist_entries (id, email, normalized_email, status, confirm_token_hash, confirm_token_expires_at,
                                          confirmed_at, invited_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id, email, email.lowercase(), status, "hash-$id".take(64), Timestamp.from(now.plus(7, ChronoUnit.DAYS)),
            if (status == "PENDING") null else Timestamp.from(now),
            if (status == "INVITED") Timestamp.from(now) else null,
            Timestamp.from(now), Timestamp.from(now)
        )
        return id
    }

    /** Seeds one users row supplying every NOT NULL column (the create-drop test schema has no DB defaults). */
    private fun seedUser(email: String): UUID {
        val id = UUID.randomUUID()
        val now = Timestamp.from(Instant.now().truncatedTo(ChronoUnit.SECONDS))
        jdbcTemplate.update(
            "INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, email, "hash", now, now
        )
        return id
    }

    // ---- the coverage table ----

    /** A prepared call: where to send it, its body without a reason, the target it should name and a state probe. */
    private class Prepared(
        val path: String,
        val body: Map<String, Any?>,
        val expectedTargetId: String?,
        val state: () -> String
    )

    /** One mutating admin route and the audit evidence a valid call must leave. */
    private class Entry(
        val method: String,
        val pattern: String,
        val action: AdminAuditAction,
        val targetType: String,
        val successStatus: Int,
        val prepare: () -> Prepared
    ) {
        val route: String get() = "$method $pattern"
    }

    private fun adminState(id: UUID): () -> String = {
        jdbcTemplate.queryForList("SELECT t::text FROM admins t WHERE id = ?", String::class.java, id).joinToString()
    }

    private fun newTarget(prefix: String, enabled: Boolean = true): UUID {
        val email = "$prefix-${++sequence}@example.com"
        return requireNotNull(support.createAdmin(email = email, enabled = enabled, totpSecret = totpService.generateSecret()).id)
    }

    private fun table(): List<Entry> = listOf(
        Entry("POST", "/api/admin/invites", AdminAuditAction.INVITE_ISSUED, "INVITE", 201) {
            Prepared("/api/admin/invites", emptyMap(), null) { "invites=${count("invites")}" }
        },
        Entry("POST", "/api/admin/waitlist/{id}/invite", AdminAuditAction.WAITLIST_CONVERTED, "WAITLIST_ENTRY", 201) {
            val id = seedEntry("waiting-${++sequence}@example.com", "CONFIRMED")
            Prepared("/api/admin/waitlist/$id/invite", emptyMap(), id.toString()) {
                jdbcTemplate.queryForObject("SELECT status FROM waitlist_entries WHERE id = ?", String::class.java, id) + "|invites=${count("invites")}"
            }
        },
        Entry("POST", "/api/admin/admins", AdminAuditAction.ADMIN_CREATED, "ADMIN", 201) {
            Prepared(
                "/api/admin/admins",
                mapOf("email" to "created-${++sequence}@example.com", "temporaryPassword" to "Created-Temp-Pass-1"),
                null
            ) { "admins=${count("admins")}" }
        },
        Entry("POST", "/api/admin/admins/{id}/disable", AdminAuditAction.ADMIN_DISABLED, "ADMIN", 200) {
            val id = newTarget("disable")
            Prepared("/api/admin/admins/$id/disable", emptyMap(), id.toString(), adminState(id))
        },
        Entry("POST", "/api/admin/admins/{id}/enable", AdminAuditAction.ADMIN_ENABLED, "ADMIN", 200) {
            val id = newTarget("enable", enabled = false)
            Prepared("/api/admin/admins/$id/enable", emptyMap(), id.toString(), adminState(id))
        },
        Entry("POST", "/api/admin/admins/{id}/reset-totp", AdminAuditAction.ADMIN_TOTP_RESET, "ADMIN", 200) {
            val id = newTarget("reset-totp")
            Prepared("/api/admin/admins/$id/reset-totp", emptyMap(), id.toString(), adminState(id))
        },
        Entry("POST", "/api/admin/admins/{id}/reset-password", AdminAuditAction.ADMIN_PASSWORD_RESET, "ADMIN", 200) {
            val id = newTarget("reset-password")
            Prepared("/api/admin/admins/$id/reset-password", mapOf("temporaryPassword" to "Reset-Temp-Pass-123"), id.toString(), adminState(id))
        },
        Entry("POST", "/api/admin/admins/{id}/unlock", AdminAuditAction.ADMIN_UNLOCKED, "ADMIN", 200) {
            val id = newTarget("unlock")
            Prepared("/api/admin/admins/$id/unlock", emptyMap(), id.toString(), adminState(id))
        },
        Entry("POST", "/api/admin/users/{id}/warn", AdminAuditAction.USER_WARNED, "USER", 200) {
            val id = seedUser("warn-target-${++sequence}@example.com")
            Prepared("/api/admin/users/$id/warn", mapOf("reasonCode" to "SPAM"), id.toString()) {
                "user_warnings=${count("user_warnings")}"
            }
        },
        Entry("POST", "/api/admin/users/{id}/suspend", AdminAuditAction.USER_SUSPENDED, "USER", 200) {
            val id = seedUser("suspend-target-${++sequence}@example.com")
            Prepared("/api/admin/users/$id/suspend", mapOf("reasonCode" to "SPAM", "durationDays" to 3), id.toString()) {
                "suspensions=${count("user_sanctions WHERE type = 'SUSPENSION'")}"
            }
        },
        Entry("POST", "/api/admin/users/{id}/ban", AdminAuditAction.USER_BANNED, "USER", 200) {
            val id = seedUser("ban-target-${++sequence}@example.com")
            Prepared("/api/admin/users/$id/ban", mapOf("reasonCode" to "SPAM"), id.toString()) {
                "bans=${count("user_sanctions WHERE type = 'BAN'")}"
            }
        },
        Entry("POST", "/api/admin/users/{id}/lift", AdminAuditAction.SANCTIONS_LIFTED, "USER", 200) {
            // A lift with nothing open is a silent no-op by design (D-04), so seed one open suspension for it to lift.
            val id = seedUser("lift-target-${++sequence}@example.com")
            val now = support.clock.instant()
            jdbcTemplate.update(
                "INSERT INTO user_sanctions (id, user_id, type, reason_code, starts_at, ends_at, created_by_admin_id) " +
                    "VALUES (?, ?, 'SUSPENSION', 'SPAM', ?, ?, ?)",
                UUID.randomUUID(), id, Timestamp.from(now), Timestamp.from(now.plus(Duration.ofDays(1))), acting.admin.id
            )
            Prepared("/api/admin/users/$id/lift", emptyMap(), id.toString()) {
                "open=${count("user_sanctions WHERE user_id = '$id' AND lifted_at IS NULL")}"
            }
        },
        Entry("POST", "/api/admin/photos/{type}/{photoId}/remove", AdminAuditAction.PHOTO_REMOVED, "USER_PHOTO", 200) {
            val owner = seedUser("photo-owner-${++sequence}@example.com")
            val photoId = UUID.randomUUID()
            val now = Timestamp.from(Instant.now().truncatedTo(ChronoUnit.SECONDS))
            // Every NOT NULL column is supplied: the create-drop test schema has no DB defaults.
            jdbcTemplate.update(
                "INSERT INTO user_photos (id, user_id, s3_key, display_order, content_type, file_size_bytes, status, created_at) " +
                    "VALUES (?, ?, ?, 0, 'image/jpeg', 1024, 'ACTIVE', ?)",
                photoId, owner, "photos/$owner/$photoId.jpg", now
            )
            Prepared("/api/admin/photos/user/$photoId/remove", mapOf("reasonCode" to "INAPPROPRIATE_CONTENT"), photoId.toString()) {
                "removed=${count("user_photos WHERE id = '$photoId' AND status = 'REMOVED'")}"
            }
        },
        Entry("POST", "/api/admin/reports/{id}/claim", AdminAuditAction.REPORT_CLAIMED, "REPORT", 200) {
            // A FRESH open report on every call: the test prepares once per rejected reason variant plus the accepted run.
            val reported = seedUser("claim-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedOpen(reported)
            Prepared("/api/admin/reports/$reportId/claim", emptyMap(), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/{id}/release", AdminAuditAction.REPORT_RELEASED, "REPORT", 200) {
            // A FRESH report on every call, claimed by the acting admin so the release is allowed.
            val reported = seedUser("release-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedInReview(reported, acting.admin.id!!, support.clock.instant())
            Prepared("/api/admin/reports/$reportId/release", emptyMap(), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/{id}/takeover", AdminAuditAction.REPORT_TAKEN_OVER, "REPORT", 200) {
            // A FRESH report claimed by ANOTHER admin 241 minutes ago, stale under the default 240 minute TTL.
            val reported = seedUser("takeover-reported-${++sequence}@example.com")
            val holder = newTarget("takeover-holder")
            val claimedAt = support.clock.instant().minus(Duration.ofMinutes(241))
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedInReview(reported, holder, claimedAt)
            Prepared("/api/admin/reports/$reportId/takeover", emptyMap(), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/{id}/resolve", AdminAuditAction.REPORT_RESOLVED, "REPORT", 200) {
            // A FRESH report claimed by the acting admin on every call, so the resolve is allowed.
            val reported = seedUser("resolve-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedInReview(reported, acting.admin.id!!, support.clock.instant())
            Prepared("/api/admin/reports/$reportId/resolve", mapOf("outcome" to "NO_ACTION"), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/{id}/dismiss", AdminAuditAction.REPORT_DISMISSED, "REPORT", 200) {
            val reported = seedUser("dismiss-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedInReview(reported, acting.admin.id!!, support.clock.instant())
            Prepared("/api/admin/reports/$reportId/dismiss", emptyMap(), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/bulk-resolve", AdminAuditAction.REPORT_RESOLVED, "REPORT", 200) {
            // One FRESH claimed report per call; the bulk body carries a one-element id list so the target is that report.
            val reported = seedUser("bulk-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedInReview(reported, acting.admin.id!!, support.clock.instant())
            Prepared(
                "/api/admin/reports/bulk-resolve",
                mapOf("reportIds" to listOf(reportId), "outcome" to "NO_ACTION"),
                reportId.toString()
            ) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        },
        Entry("POST", "/api/admin/reports/{id}/reveal-reporter", AdminAuditAction.REPORTER_REVEALED, "REPORT", 200) {
            // A FRESH report (any state, reporter seeded by the support class) on every call.
            val reported = seedUser("reveal-reported-${++sequence}@example.com")
            val reportId = ReportTriageTestSupport(jdbcTemplate).seedOpen(reported)
            Prepared("/api/admin/reports/$reportId/reveal-reporter", emptyMap(), reportId.toString()) {
                jdbcTemplate.queryForList("SELECT t::text FROM reports t WHERE id = ?", String::class.java, reportId).joinToString()
            }
        }
    )

    /** The sentinel for "send no reason field at all". */
    private object Missing

    private fun call(prepared: Prepared, reason: Any?): ResultActions {
        val body = LinkedHashMap(prepared.body)
        if (reason !== Missing) body["reason"] = reason
        return postJson(prepared.path, body, acting.token)
    }

    // ---- route discovery ----

    /** Own-session routes: a login step or a logout is audited by its own contract and carries no reason (D-08). */
    private val ownSessionRoutes = setOf(
        "POST /api/admin/auth/login",
        "POST /api/admin/auth/totp",
        "POST /api/admin/auth/refresh",
        "POST /api/admin/auth/logout",
        "POST /api/admin/auth/change-password"
    )

    /**
     * Mutating routes whose reason is optional. D-08 of Phase 23 locks the photo approve reason as optional (a reviewer should be
     * able to approve in one click), which the mandatory-reason table cannot express. The route is still audited: the dedicated
     * test `an optional-reason route writes exactly one SUCCESS audit row with and without a reason` proves it. Keep this set
     * minimal; a route listed here must not also be in the mandatory-reason table.
     */
    private val optionalReasonRoutes = setOf(
        "POST /api/admin/photos/{type}/{photoId}/approve"
    )

    private fun mutatingAdminRoutes(): Set<String> =
        AdminRouteDiscovery.discover(handlerMapping)
            .filter { it.isAdmin && it.isMutating }
            .map { it.toString() }
            .filterNot { it in ownSessionRoutes }
            .toSet()

    /** Inserts one ACTIVE user photo waiting for review (every NOT NULL column supplied: the test schema has no DB defaults). */
    private fun seedQueuedPhoto(): UUID {
        val owner = seedUser("review-owner-${++sequence}@example.com")
        val photoId = UUID.randomUUID()
        val now = Timestamp.from(Instant.now().truncatedTo(ChronoUnit.SECONDS))
        jdbcTemplate.update(
            "INSERT INTO user_photos (id, user_id, s3_key, display_order, content_type, file_size_bytes, status, created_at, " +
                "review_status) VALUES (?, ?, ?, 0, 'image/jpeg', 1024, 'ACTIVE', ?, 'PENDING_REVIEW')",
            photoId, owner, "photos/$owner/$photoId.jpg", now
        )
        return photoId
    }

    // ---- Test 9 ----

    @Test
    fun `every table route writes exactly one SUCCESS audit row with its action actor reason and target`() {
        table().forEach { entry ->
            val prepared = entry.prepare()
            val reason = "coverage check for ${entry.route}"
            val before = auditCount()

            val response = call(prepared, reason)
            assertEquals(entry.successStatus, response.andReturn().response.status, "${entry.route} must succeed")
            val created = json(response)

            assertEquals(before + 1, auditCount(), "${entry.route} must write exactly one audit row")
            val row = latestAudit()
            assertEquals(entry.action.name, row["action"], "${entry.route} action")
            assertEquals("SUCCESS", row["outcome"], "${entry.route} outcome")
            assertEquals(acting.admin.id.toString(), row["actor_admin_id"].toString(), "${entry.route} actor")
            assertEquals(reason, row["reason"], "${entry.route} reason")
            assertEquals(entry.targetType, row["target_type"], "${entry.route} target type")
            assertNotNull(row["target_id"], "${entry.route} must name a target")
            val expected = prepared.expectedTargetId ?: if (entry.action == AdminAuditAction.ADMIN_CREATED) created["id"].asText() else null
            if (expected != null) assertEquals(expected, row["target_id"], "${entry.route} target id")
        }
    }

    // ---- Test 10 ----

    @Test
    fun `a missing blank or oversized reason is a 400 with no audit row and no state change on every table route`() {
        val rejected: List<Pair<String, Any?>> = listOf(
            "missing" to Missing,
            "null" to null,
            "empty" to "",
            "blank" to "   \t ",
            "1001 characters" to "r".repeat(1001)
        )
        table().forEach { entry ->
            rejected.forEach { (label, reason) ->
                val prepared = entry.prepare()
                val stateBefore = prepared.state()
                val auditBefore = auditCount()

                call(prepared, reason).andExpect(status().isBadRequest)

                assertEquals(auditBefore, auditCount(), "${entry.route} with a $label reason must write no audit row")
                assertEquals(stateBefore, prepared.state(), "${entry.route} with a $label reason must not change state")
            }

            val accepted = entry.prepare()
            val maxReason = "m".repeat(1000)
            assertEquals(entry.successStatus, call(accepted, maxReason).andReturn().response.status, "${entry.route} accepts a 1000-character reason")
            assertEquals(maxReason, latestAudit()["reason"], "${entry.route} stores the 1000-character reason whole")
        }
    }

    // ---- Test 11 ----

    @Test
    fun `every discovered mutating admin route is in the coverage table`() {
        val discovered = mutatingAdminRoutes() - optionalReasonRoutes
        val covered = table().map { it.route }.toSet()

        val unaudited = discovered - covered
        assertTrue(
            unaudited.isEmpty(),
            "mutating admin route(s) $unaudited have no audit coverage entry: add one to the table so the call is " +
                "proven to write an audit row with a mandatory reason (ADM-12, D-08, D-09), or, only when the product " +
                "decision makes the reason optional, add it to optionalReasonRoutes with its own audit test"
        )
        assertEquals(discovered, covered, "the coverage table lists routes that no longer exist: ${covered - discovered}")
        assertTrue(discovered.size >= 8, "expected at least the eight audited mutating routes, discovered ${discovered.size}")
    }

    @Test
    fun `every optional-reason exemption is a real mutating route and is not also in the mandatory-reason table`() {
        val discovered = mutatingAdminRoutes()
        val mandatory = table().map { it.route }.toSet()

        val stale = optionalReasonRoutes - discovered
        assertTrue(stale.isEmpty(), "optionalReasonRoutes lists route(s) that no longer exist: $stale")
        val both = optionalReasonRoutes.intersect(mandatory)
        assertTrue(both.isEmpty(), "route(s) $both are exempt from the mandatory reason and also in the mandatory-reason table")
    }

    @Test
    fun `an optional-reason route writes exactly one SUCCESS audit row with and without a reason`() {
        val approvePath = { photoId: UUID -> "/api/admin/photos/user/$photoId/approve" }

        // Without a body at all.
        val first = seedQueuedPhoto()
        var before = auditCount()
        mockMvc.perform(post(approvePath(first)).header("Authorization", support.bearer(acting.token))).andExpect(status().isOk)
        assertEquals(before + 1, auditCount(), "an approval without a reason writes exactly one audit row")
        var row = latestAudit()
        assertEquals("PHOTO_APPROVED", row["action"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(acting.admin.id.toString(), row["actor_admin_id"].toString())
        assertEquals("USER_PHOTO", row["target_type"])
        assertEquals(first.toString(), row["target_id"])
        assertEquals(null, row["reason"])

        // With a reason.
        val second = seedQueuedPhoto()
        before = auditCount()
        postJson(approvePath(second), mapOf("reason" to "checked by hand"), acting.token).andExpect(status().isOk)
        assertEquals(before + 1, auditCount(), "an approval with a reason writes exactly one audit row")
        row = latestAudit()
        assertEquals("PHOTO_APPROVED", row["action"])
        assertEquals("SUCCESS", row["outcome"])
        assertEquals(acting.admin.id.toString(), row["actor_admin_id"].toString())
        assertEquals("USER_PHOTO", row["target_type"])
        assertEquals(second.toString(), row["target_id"])
        assertEquals("checked by hand", row["reason"])

        // A repeat on the already approved photo is a 200 no-op without a new row.
        before = auditCount()
        postJson(approvePath(second), mapOf("reason" to "again"), acting.token).andExpect(status().isOk)
        assertEquals(before, auditCount(), "a repeat approval writes no audit row")
    }

    // ---- Test 12: canary ----

    @Test
    fun `no secret pushed through the real flows reaches any column of the audit table`() {
        val canaries = linkedMapOf<String, String>()

        // The creator-set temporary password, then a forced change to a new password.
        val bEmail = "operator-b@example.com"
        postJson(
            "/api/admin/admins",
            mapOf("email" to bEmail, "temporaryPassword" to CANARY_TEMP, "reason" to "canary onboarding"),
            acting.token
        ).andExpect(status().isCreated)
        canaries["created temporary password"] = CANARY_TEMP

        // A reset of another admin's password carries its own temporary password.
        val resetTarget = newTarget("reset-canary")
        postJson(
            "/api/admin/admins/$resetTarget/reset-password",
            mapOf("temporaryPassword" to CANARY_RESET_TEMP, "reason" to "canary reset"),
            acting.token
        ).andExpect(status().isOk)
        canaries["reset temporary password"] = CANARY_RESET_TEMP

        // A wrong password and the wrong-code path leave failure rows but must not echo what was typed.
        postJson("/api/admin/auth/login", mapOf("email" to bEmail, "password" to CANARY_WRONG)).andExpect(status().isUnauthorized)
        canaries["wrong password"] = CANARY_WRONG

        val first = json(postJson("/api/admin/auth/login", mapOf("email" to bEmail, "password" to CANARY_TEMP)).andExpect(status().isOk))
        canaries["password-change challenge token"] = first["challengeToken"].asText()

        val enrol = json(
            postJson(
                "/api/admin/auth/change-password",
                mapOf("challengeToken" to first["challengeToken"].asText(), "currentPassword" to CANARY_TEMP, "newPassword" to CANARY_NEW)
            ).andExpect(status().isOk)
        )
        canaries["new password"] = CANARY_NEW
        canaries["enrollment challenge token"] = enrol["challengeToken"].asText()
        canaries["TOTP secret text"] = enrol["totpSecret"].asText()
        canaries["otpauth URI"] = enrol["otpauthUri"].asText()
        val secret = Base32().decode(enrol["totpSecret"].asText())

        val session = json(
            postJson("/api/admin/auth/totp", mapOf("challengeToken" to enrol["challengeToken"].asText(), "code" to codeFor(secret)))
                .andExpect(status().isOk)
        )
        canaries["first access token"] = session["accessToken"].asText()
        canaries["first refresh token"] = session["refreshToken"].asText()

        val invite = json(
            postJson("/api/admin/invites", mapOf("reason" to "canary invite"), session["accessToken"].asText()).andExpect(status().isCreated)
        )
        canaries["invite code"] = invite["code"].asText()

        val refreshed = json(postJson("/api/admin/auth/refresh", mapOf("refreshToken" to session["refreshToken"].asText())).andExpect(status().isOk))
        canaries["rotated access token"] = refreshed["accessToken"].asText()
        canaries["rotated refresh token"] = refreshed["refreshToken"].asText()

        // Replaying the rotated-out refresh token is audited as reuse; the token text must not be.
        postJson("/api/admin/auth/refresh", mapOf("refreshToken" to session["refreshToken"].asText())).andExpect(status().isUnauthorized)

        // A second login: a TOTP challenge, a wrong code, then a good one in the next step, then logout.
        support.clock.advance(Duration.ofSeconds(30))
        val second = json(postJson("/api/admin/auth/login", mapOf("email" to bEmail, "password" to CANARY_NEW)).andExpect(status().isOk))
        canaries["TOTP challenge token"] = second["challengeToken"].asText()
        val wrong = wrongCodeFor(secret)
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to second["challengeToken"].asText(), "code" to wrong)).andExpect(status().isUnauthorized)
        val third = json(
            postJson("/api/admin/auth/totp", mapOf("challengeToken" to second["challengeToken"].asText(), "code" to codeFor(secret)))
                .andExpect(status().isOk)
        )
        canaries["second access token"] = third["accessToken"].asText()
        canaries["second refresh token"] = third["refreshToken"].asText()
        mockMvc.perform(post("/api/admin/auth/logout").header("Authorization", support.bearer(third["accessToken"].asText())))
            .andExpect(status().isNoContent)

        // A converted waitlist entry returns its raw invite code once.
        val entry = seedEntry("canary-waiting@example.com", "CONFIRMED")
        val converted = json(
            postJson("/api/admin/waitlist/$entry/invite", mapOf("reason" to "canary conversion"), acting.token).andExpect(status().isCreated)
        )
        canaries["converted invite code"] = converted["code"].asText()

        canaries.forEach { (name, value) -> assertTrue(value.length >= 12, "canary '$name' must be a distinctive value, got '${value.take(4)}...'") }
        assertEquals(canaries.size, canaries.values.toSet().size, "every canary must be distinct")

        // Every column of every row, cast to text: nothing may match any canary.
        val everything = jdbcTemplate.queryForList("SELECT t::text FROM admin_audit_log t", String::class.java)
        assertTrue(everything.size >= 12, "the scan must cover the rows the flows wrote, found ${everything.size}")
        val text = everything.joinToString("\n")
        assertTrue(text.contains("canary onboarding") && text.contains("ADMIN_REFRESH_REUSE_DETECTED") && text.contains("ADMIN_TOTP_FAILED"), "the scan must read the real evidence")
        canaries.forEach { (name, value) -> assertFalse(text.contains(value), "the audit table must not contain the $name") }

        // The same must hold for what the API serves back.
        val served = auditList(acting.token).toString()
        canaries.forEach { (name, value) -> assertFalse(served.contains(value), "the audit list must not serve the $name") }
    }

    @Test
    fun `a reason with quotes newlines and angle brackets is stored and served verbatim as JSON data`() {
        val reason = "He said \"stop\" & <script>alert(1)</script>\nsecond 'line' \\ end"

        postJson("/api/admin/invites", mapOf("reason" to reason), acting.token).andExpect(status().isCreated)

        assertEquals(reason, latestAudit()["reason"])
        val listed = mockMvc.perform(get("/api/admin/audit?limit=5").header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        val items = json(listed)["items"].toList()
        assertEquals(reason, items.first { it["action"].asText() == "INVITE_ISSUED" }["reason"].asText())
    }

    // ---- Test 13 ----

    @Test
    fun `a scripted run of failures leaves exactly the expected evidence rows and nothing else`() {
        val secret = totpService.generateSecret()
        val admin = support.createAdmin(email = "scripted@example.com", totpSecret = secret)

        // A real login first, to own a refresh token; its success row is the baseline, not part of the script.
        val challenge = json(
            postJson("/api/admin/auth/login", mapOf("email" to admin.email, "password" to AdminTestSupport.DEFAULT_PASSWORD)).andExpect(status().isOk)
        )
        val session = json(
            postJson("/api/admin/auth/totp", mapOf("challengeToken" to challenge["challengeToken"].asText(), "code" to codeFor(secret)))
                .andExpect(status().isOk)
        )
        val baseline = jdbcTemplate.queryForObject("SELECT MAX(id) FROM admin_audit_log", Long::class.java)!!

        repeat(3) {
            postJson("/api/admin/auth/login", mapOf("email" to admin.email, "password" to "Wrong-Password-$it-abc")).andExpect(status().isUnauthorized)
        }
        val next = json(
            postJson("/api/admin/auth/login", mapOf("email" to admin.email, "password" to AdminTestSupport.DEFAULT_PASSWORD)).andExpect(status().isOk)
        )
        postJson("/api/admin/auth/totp", mapOf("challengeToken" to next["challengeToken"].asText(), "code" to wrongCodeFor(secret)))
            .andExpect(status().isUnauthorized)
        val rotated = json(postJson("/api/admin/auth/refresh", mapOf("refreshToken" to session["refreshToken"].asText())).andExpect(status().isOk))
        assertTrue(rotated["refreshToken"].asText().isNotBlank())
        postJson("/api/admin/auth/refresh", mapOf("refreshToken" to session["refreshToken"].asText())).andExpect(status().isUnauthorized)

        val rows = jdbcTemplate.queryForList("SELECT action, outcome FROM admin_audit_log WHERE id > ? ORDER BY id", baseline)
        assertEquals(
            listOf("ADMIN_LOGIN_FAILED", "ADMIN_LOGIN_FAILED", "ADMIN_LOGIN_FAILED", "ADMIN_TOTP_FAILED", "ADMIN_REFRESH_REUSE_DETECTED"),
            rows.map { it["action"] },
            "unexpected evidence rows: $rows"
        )
        assertTrue(rows.all { it["outcome"] == "FAILURE" }, "every failure row must carry the FAILURE outcome: $rows")
    }

    private companion object {
        const val CANARY_TEMP = "Canary-Temp-Pass-KX7Q2M91"
        const val CANARY_RESET_TEMP = "Canary-Reset-Pass-ZP4R8T63"
        const val CANARY_NEW = "Canary-New-Pass-WH5N0V28"
        const val CANARY_WRONG = "Canary-Wrong-Pass-BF3J6D47"
    }
}
