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
import io.mockk.every
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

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
}
