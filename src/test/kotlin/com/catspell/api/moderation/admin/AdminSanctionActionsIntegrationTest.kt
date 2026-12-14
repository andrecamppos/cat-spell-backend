package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.Called
import io.mockk.every
import io.mockk.verify
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * SANC-01 / ADM-06 / D-01 to D-05, D-08, D-09: `POST /api/admin/users/{id}/suspend`, `/ban` and `/lift`. Each action is
 * audited in the same transaction, suspend and ban notify the user after commit, and lift, no-ops and rejections write
 * nothing and notify nobody. Not @Transactional: AFTER_COMMIT never fires inside a test transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class AdminSanctionActionsIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    @Value("\${app.moderation.appeal-email}")
    lateinit var appealEmail: String

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed
    private lateinit var sanctions: SanctionActions
    private val sent = CopyOnWriteArrayList<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("sanction-ops@example.com")
        sanctions = SanctionActions(sanctionService, accessGate, jdbcTemplate, clock)
        sent.clear()
        clearMocks(emailSender, pushSendService)
        every { emailSender.send(any()) } answers {
            sent.add(firstArg())
            EmailResult(EmailSendStatus.SUCCESS)
        }
    }

    // ---- helpers ----

    private fun suspend(userId: Any, body: Map<String, Any?>, token: String? = acting.token): ResultActions =
        act(userId, "suspend", body, token)

    private fun act(userId: Any, route: String, body: Map<String, Any?>, token: String? = acting.token): ResultActions {
        val request = post("/api/admin/users/$userId/$route")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun suspendBody(days: Any? = 7, reason: String? = "Repeated harassment of other members") =
        mapOf("reasonCode" to "HARASSMENT", "reason" to reason, "durationDays" to days)

    private fun sanctionRows(userId: UUID, type: String? = null): List<Map<String, Any?>> =
        jdbcTemplate.queryForList(
            "SELECT * FROM user_sanctions WHERE user_id = ? " + (if (type != null) "AND type = '$type' " else "") +
                "ORDER BY starts_at, id",
            userId
        )

    private fun auditRows(action: String): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id", action)

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun emailsTo(user: SanctionTestSupport.TestUser) = sent.filter { it.to == user.email }

    private fun instantOf(value: Any?): Instant = (value as Timestamp).toInstant()

    // ---- tracer ----

    @Test
    fun `tracer - a suspend writes the sanction, locks the user out, audits and emails the notice`() {
        val user = users.registerVerifiedUser("suspend-tracer@example.com")
        sent.clear()
        val reason = "Repeated harassment of other members"

        val response = suspend(user.id, suspendBody(7, reason)).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(response.response.contentAsString)
        val expectedEnd = ADMIN_TEST_ANCHOR.plus(Duration.ofDays(7))
        assertEquals(expectedEnd, Instant.parse(json["endsAt"].asText()), "endsAt is the injected clock plus 7 days")

        val row = sanctionRows(user.id).single()
        assertEquals(json["sanctionId"].asText(), row["id"].toString())
        assertEquals("SUSPENSION", row["type"])
        assertEquals(expectedEnd, instantOf(row["ends_at"]))
        assertEquals(acting.admin.id.toString(), row["created_by_admin_id"].toString())
        assertEquals("HARASSMENT", row["reason_code"])
        assertEquals(reason, row["reason_text"])
        assertEquals(null, row["report_id"])
        assertEquals(null, row["lifted_at"])

        val audit = auditRows("USER_SUSPENDED").single()
        assertEquals("SUCCESS", audit["outcome"])
        assertEquals("USER", audit["target_type"])
        assertEquals(user.id.toString(), audit["target_id"])
        assertEquals(reason, audit["reason"])
        assertEquals(acting.admin.id.toString(), audit["actor_admin_id"].toString())

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer ${user.token}"))
            .andExpect(status().isForbidden)
            .andExpect(content().string(org.hamcrest.Matchers.containsString("ACCOUNT_SUSPENDED")))
        mockMvc.perform(
            post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("refreshToken" to user.refreshToken)))
        ).andExpect(status().is4xxClientError)

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(user).size) }
        val message = emailsTo(user).single()
        assertEquals("Your Cat Spell account has been suspended", message.subject)
        for (body in listOf(message.htmlBody, message.textBody)) {
            assertTrue(body.contains("Harassment"), "reason label")
            assertTrue(body.contains(reason), "admin text")
            assertTrue(body.contains(expectedEnd.toString()), "end instant")
            assertTrue(body.contains(appealEmail), "appeal address")
            assertTrue(body.contains(row["id"].toString()), "reference is the sanction id")
        }
    }

    // ---- more helpers ----

    private fun ban(userId: Any, body: Map<String, Any?> = banBody(), token: String? = acting.token) =
        act(userId, "ban", body, token)

    private fun lift(userId: Any, body: Map<String, Any?> = liftBody(), token: String? = acting.token) =
        act(userId, "lift", body, token)

    private fun banBody(reason: String? = "Confirmed harassment after earlier warnings") =
        mapOf("reasonCode" to "HARASSMENT", "reason" to reason)

    private fun liftBody(reason: String? = "Appeal accepted by the trust team") = mapOf("reason" to reason)

    private fun meStatus(token: String): Int =
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer $token")).andReturn().response.status

    private fun refreshStatus(refreshToken: String): Int =
        mockMvc.perform(
            post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("refreshToken" to refreshToken)))
        ).andReturn().response.status

    /** Waits long enough for an (unwanted) async after-commit notice to have shown up, then asserts none did. */
    private fun assertNoNotice(user: SanctionTestSupport.TestUser? = null) {
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(4)).untilAsserted {
            assertEquals(0, if (user == null) sent.size else emailsTo(user).size, "no notice email")
        }
    }

    private fun assertNothingWritten(userId: UUID, label: String = "") {
        assertEquals(0, sanctionRows(userId).size, "$label: no sanction row")
        assertEquals(0, count("admin_audit_log WHERE action IN ('USER_SUSPENDED', 'USER_BANNED', 'SANCTIONS_LIFTED')"), "$label: no audit row")
    }

    // ---- suspend: duration bounds (D-02, T-21-16) ----

    @Test
    fun `the duration bounds 1 and 365 are accepted with exact clock arithmetic`() {
        val short = users.registerVerifiedUser("days-1@example.com")
        val long = users.registerVerifiedUser("days-365@example.com")

        val r1 = suspend(short.id, suspendBody(1)).andExpect(status().isOk).andReturn()
        val r365 = suspend(long.id, suspendBody(365)).andExpect(status().isOk).andReturn()

        assertEquals(
            ADMIN_TEST_ANCHOR.plus(Duration.ofDays(1)),
            Instant.parse(objectMapper.readTree(r1.response.contentAsString)["endsAt"].asText())
        )
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofDays(365)), instantOf(sanctionRows(long.id).single()["ends_at"]))
        assertEquals(ADMIN_TEST_ANCHOR.plus(Duration.ofDays(1)), instantOf(sanctionRows(short.id).single()["ends_at"]))
    }

    @Test
    fun `an out of range, missing or non numeric duration is a 400 with nothing written and no notice`() {
        val user = users.registerVerifiedUser("days-bad@example.com")
        sent.clear()
        val bad = listOf<Pair<String, Map<String, Any?>>>(
            "0" to suspendBody(0),
            "-1" to suspendBody(-1),
            "366" to suspendBody(366),
            "int max" to suspendBody(2147483647),
            "missing" to mapOf("reasonCode" to "HARASSMENT", "reason" to "why"),
            "null" to suspendBody(null),
            "string" to suspendBody("abc"),
            "long overflow" to suspendBody(99999999999L)
        )
        bad.forEach { (label, body) ->
            suspend(user.id, body).andExpect(status().isBadRequest)
            assertNothingWritten(user.id, label)
        }
        assertNoNotice(user)
    }

    @Test
    fun `a missing, blank or oversized reason and a missing or unknown reasonCode are a 400 with nothing written`() {
        val user = users.registerVerifiedUser("suspend-reasons@example.com")
        sent.clear()
        val bodies = listOf<Pair<String, Map<String, Any?>>>(
            "missing reason" to mapOf("reasonCode" to "SPAM", "durationDays" to 3),
            "blank reason" to suspendBody(3, "   "),
            "1001 characters" to suspendBody(3, "r".repeat(1001)),
            "missing code" to mapOf("reason" to "why", "durationDays" to 3),
            "unknown code" to mapOf("reasonCode" to "NOPE", "reason" to "why", "durationDays" to 3)
        )
        bodies.forEach { (label, body) ->
            suspend(user.id, body).andExpect(status().isBadRequest)
            assertNothingWritten(user.id, label)
        }
        assertNoNotice(user)
    }

    @Test
    fun `a 1000 character reason is stored whole`() {
        val user = users.registerVerifiedUser("suspend-maxreason@example.com")
        val reason = "m".repeat(1000)

        suspend(user.id, suspendBody(2, reason)).andExpect(status().isOk)

        assertEquals(reason, sanctionRows(user.id).single()["reason_text"])
        assertEquals(reason, auditRows("USER_SUSPENDED").single()["reason"])
    }

    @Test
    fun `an unknown user is a 404 and no token or an app user token is a 401 on suspend`() {
        val user = users.registerVerifiedUser("suspend-auth@example.com")
        sent.clear()

        suspend(UUID.randomUUID(), suspendBody()).andExpect(status().isNotFound)
        suspend(user.id, suspendBody(), token = null).andExpect(status().isUnauthorized)
        suspend(user.id, suspendBody(), token = user.token).andExpect(status().isUnauthorized)

        assertNothingWritten(user.id)
        assertEquals(0, count("user_sanctions"))
        assertNoNotice()
    }

    // ---- D-04: stacking; A3: banned conflict ----

    @Test
    fun `suspending twice stacks two open suspensions, two audit rows and two notices`() {
        val user = users.registerVerifiedUser("stack@example.com")
        sent.clear()

        suspend(user.id, suspendBody(3)).andExpect(status().isOk)
        suspend(user.id, suspendBody(10)).andExpect(status().isOk)

        assertEquals(2, sanctionRows(user.id, "SUSPENSION").count { it["lifted_at"] == null })
        assertEquals(2, auditRows("USER_SUSPENDED").size)
        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(2, emailsTo(user).size) }
    }

    @Test
    fun `suspending a banned user is a 409 USER_ALREADY_BANNED with no new row, audit row or notice`() {
        val user = users.registerVerifiedUser("banned-then-suspend@example.com")
        sanctions.ban(user.id)
        sent.clear()

        suspend(user.id, suspendBody())
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("USER_ALREADY_BANNED"))

        assertEquals(1, sanctionRows(user.id).size, "only the pre-existing ban")
        assertEquals(0, auditRows("USER_SUSPENDED").size)
        assertNoNotice(user)
    }

    // ---- ban ----

    @Test
    fun `a ban writes one BAN row, ends matches, revokes the session, audits and emails the notice`() {
        val a = users.setupUser("ban-a@example.com", "Ann", "FEMALE", "Whiskers")
        val b = users.setupUser("ban-b@example.com", "Bob", "MALE", "Tom")
        users.matchPair(a, b)
        assertTrue(users.matchOtherUserIds(b.token).contains(a.id), "precondition: they are matched")
        sent.clear()
        val reason = "Confirmed harassment after earlier warnings"

        val response = ban(a.id, banBody(reason)).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(response.response.contentAsString)

        assertTrue(json["applied"].asBoolean())
        val row = sanctionRows(a.id).single()
        assertEquals(json["sanctionId"].asText(), row["id"].toString())
        assertEquals("BAN", row["type"])
        assertEquals(null, row["ends_at"])
        assertEquals(acting.admin.id.toString(), row["created_by_admin_id"].toString())
        assertEquals(reason, row["reason_text"])
        val audit = auditRows("USER_BANNED").single()
        assertEquals("USER", audit["target_type"])
        assertEquals(a.id.toString(), audit["target_id"])
        assertEquals(reason, audit["reason"])
        assertEquals(1, count("banned_emails WHERE source_sanction_id = '${row["id"]}'"), "the email is denylisted")
        assertFalse(users.matchOtherUserIds(b.token).contains(a.id), "the counterpart no longer sees the banned user")
        assertEquals(403, meStatus(a.token))
        assertTrue(refreshStatus(a.refreshToken) in 400..499, "refresh token revoked")

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(a).size) }
        val message = emailsTo(a).single()
        assertEquals("Your Cat Spell account has been banned", message.subject)
        assertTrue(message.textBody.contains("Harassment"))
        assertTrue(message.textBody.contains(reason))
        assertTrue(message.textBody.contains(row["id"].toString()))
        assertTrue(message.textBody.contains(appealEmail))
        assertFalse(message.textBody.contains("suspension ends"), "a ban has no end date")
    }

    @Test
    fun `banning an already banned user is a 200 no-op with the existing sanction id`() {
        val user = users.registerVerifiedUser("ban-twice@example.com")
        sent.clear()
        val first = ban(user.id).andExpect(status().isOk).andReturn()
        val firstId = objectMapper.readTree(first.response.contentAsString)["sanctionId"].asText()
        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(user).size) }

        val second = ban(user.id).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(second.response.contentAsString)

        assertEquals(firstId, json["sanctionId"].asText())
        assertFalse(json["applied"].asBoolean())
        assertEquals(1, sanctionRows(user.id, "BAN").size)
        assertEquals(1, auditRows("USER_BANNED").size)
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(4)).untilAsserted {
            assertEquals(1, emailsTo(user).size, "still exactly one notice")
        }
    }

    @Test
    fun `banning a suspended user succeeds and both rows stay open`() {
        val user = users.registerVerifiedUser("suspended-then-ban@example.com")
        sanctions.suspend(user.id)

        ban(user.id).andExpect(status().isOk).andExpect(jsonPath("$.applied").value(true))

        assertEquals(2, sanctionRows(user.id).count { it["lifted_at"] == null })
        assertEquals(1, sanctionRows(user.id, "SUSPENSION").size)
        assertEquals(1, sanctionRows(user.id, "BAN").size)
    }

    @Test
    fun `two concurrent bans for one user produce one BAN row, one audit row and one notice`() {
        val user = users.registerVerifiedUser("ban-race@example.com")
        sent.clear()
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val futures = (1..2).map {
                pool.submit<String> {
                    start.await()
                    ban(user.id).andExpect(status().isOk).andReturn().response.contentAsString
                }
            }
            start.countDown()
            val bodies = futures.map { objectMapper.readTree(it.get(60, TimeUnit.SECONDS)) }

            assertEquals(1, bodies.count { it["applied"].asBoolean() }, "exactly one request applied the ban")
            assertEquals(1, bodies.map { it["sanctionId"].asText() }.toSet().size, "both answer the same sanction id")
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, sanctionRows(user.id, "BAN").size)
        assertEquals(1, auditRows("USER_BANNED").size)
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(1, emailsTo(user).size, "exactly one notice")
        }
    }

    // ---- lift ----

    @Test
    fun `a lift lifts every open sanction, restores access, audits once and notifies nobody`() {
        val a = users.setupUser("lift-a@example.com", "Ann", "FEMALE", "Whiskers")
        val b = users.setupUser("lift-b@example.com", "Bob", "MALE", "Tom")
        users.matchPair(a, b)
        sanctions.suspend(a.id, Duration.ofDays(2))
        sanctions.suspend(a.id, Duration.ofDays(9))
        sanctions.ban(a.id)
        assertEquals(403, meStatus(a.token), "precondition: locked out")
        sent.clear()
        clearMocks(pushSendService)
        val reason = "Appeal accepted by the trust team"

        lift(a.id, liftBody(reason)).andExpect(status().isOk).andExpect(jsonPath("$.liftedCount").value(3))

        val rows = sanctionRows(a.id)
        assertEquals(3, rows.size)
        rows.forEach {
            assertEquals(ADMIN_TEST_ANCHOR, instantOf(it["lifted_at"]))
            assertEquals(acting.admin.id.toString(), it["lifted_by_admin_id"].toString())
        }
        val audit = auditRows("SANCTIONS_LIFTED").single()
        assertEquals(reason, audit["reason"])
        assertEquals("USER", audit["target_type"])
        assertEquals(a.id.toString(), audit["target_id"])
        assertEquals(200, meStatus(a.token), "the old access token works again")
        assertFalse(users.matchOtherUserIds(b.token).contains(a.id), "a ban ended the match for good; lifting restores access only")
        assertNoNotice()
        verify { pushSendService wasNot Called }
    }

    @Test
    fun `a second lift and a lift of a never sanctioned user are 200 no-ops with no audit row`() {
        val user = users.registerVerifiedUser("lift-twice@example.com")
        val clean = users.registerVerifiedUser("lift-clean@example.com")
        sanctions.suspend(user.id)

        lift(user.id).andExpect(status().isOk).andExpect(jsonPath("$.liftedCount").value(1))
        lift(user.id).andExpect(status().isOk).andExpect(jsonPath("$.liftedCount").value(0))
        lift(clean.id).andExpect(status().isOk).andExpect(jsonPath("$.liftedCount").value(0))

        assertEquals(1, auditRows("SANCTIONS_LIFTED").size, "only the lift that changed something is audited")
        assertEquals(0, sanctionRows(clean.id).size)
    }

    // ---- ban and lift rejections ----

    @Test
    fun `ban and lift reject a bad reason, an unknown user and missing credentials with nothing written`() {
        val user = users.registerVerifiedUser("reject@example.com")
        sanctions.suspend(user.id)
        val rowsBefore = sanctionRows(user.id).size
        sent.clear()

        listOf("missing" to null, "blank" to "  ", "1001 characters" to "r".repeat(1001)).forEach { (_, reason) ->
            val banBody = if (reason == null) mapOf("reasonCode" to "SPAM") else mapOf("reasonCode" to "SPAM", "reason" to reason)
            val liftBody = if (reason == null) emptyMap() else mapOf("reason" to reason)
            ban(user.id, banBody).andExpect(status().isBadRequest)
            lift(user.id, liftBody).andExpect(status().isBadRequest)
        }
        ban(user.id, mapOf("reason" to "why")).andExpect(status().isBadRequest)
        ban(user.id, mapOf("reasonCode" to "NOPE", "reason" to "why")).andExpect(status().isBadRequest)
        ban(UUID.randomUUID(), banBody()).andExpect(status().isNotFound)
        lift(UUID.randomUUID(), liftBody()).andExpect(status().isNotFound)
        ban(user.id, banBody(), token = null).andExpect(status().isUnauthorized)
        lift(user.id, liftBody(), token = null).andExpect(status().isUnauthorized)
        ban(user.id, banBody(), token = user.token).andExpect(status().isUnauthorized)
        lift(user.id, liftBody(), token = user.token).andExpect(status().isUnauthorized)

        assertEquals(rowsBefore, sanctionRows(user.id).count { it["lifted_at"] == null }, "the suspension is still open")
        assertEquals(0, sanctionRows(user.id, "BAN").size)
        assertEquals(0, auditRows("USER_BANNED").size)
        assertEquals(0, auditRows("SANCTIONS_LIFTED").size)
        assertNoNotice()
    }

    // ---- T-21-17: the acting admin comes from the principal ----

    @Test
    fun `adminId and liftedBy in the body are ignored and the principal is stored`() {
        val user = users.registerVerifiedUser("spoof-sanction@example.com")
        val spoofed = UUID.randomUUID().toString()

        suspend(user.id, suspendBody(4) + mapOf("adminId" to spoofed, "createdByAdminId" to spoofed)).andExpect(status().isOk)
        lift(user.id, liftBody() + mapOf("liftedBy" to spoofed, "adminId" to spoofed)).andExpect(status().isOk)
        ban(user.id, banBody() + mapOf("adminId" to spoofed)).andExpect(status().isOk)

        sanctionRows(user.id).forEach { assertEquals(acting.admin.id.toString(), it["created_by_admin_id"].toString()) }
        assertEquals(acting.admin.id.toString(), sanctionRows(user.id, "SUSPENSION").single()["lifted_by_admin_id"].toString())
        listOf("USER_SUSPENDED", "SANCTIONS_LIFTED", "USER_BANNED").forEach {
            assertEquals(acting.admin.id.toString(), auditRows(it).single()["actor_admin_id"].toString())
        }
    }
}
