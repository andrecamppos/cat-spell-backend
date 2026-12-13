package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID

/**
 * SANC-07 / D-01 / D-03 / D-05 / D-06 / D-07: `POST /api/admin/users/{id}/warn`. A valid admin warns a registered user, the
 * call appends one `user_warnings` row and one `USER_WARNED` audit row, and the user's access is untouched.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminWarnIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed
    private lateinit var sanctions: SanctionActions

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("ops@example.com")
        sanctions = SanctionActions(sanctionService, accessGate, jdbcTemplate, clock)
    }

    // ---- helpers ----

    private fun warn(userId: Any, body: Map<String, Any?>, token: String? = acting.token): ResultActions {
        val request = post("/api/admin/users/$userId/warn")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun warningRows(userId: UUID): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM user_warnings WHERE user_id = ? ORDER BY created_at, id", userId)

    private fun auditRows(action: String = "USER_WARNED"): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM admin_audit_log WHERE action = ? ORDER BY id", action)

    // ---- tracer ----

    @Test
    fun `a valid warn appends one warning and one audit row and leaves the user access untouched`() {
        val user = users.registerVerifiedUser("warned@example.com")
        val reason = "Repeated unsolicited promotional messages"

        val response = warn(user.id, mapOf("reasonCode" to "SPAM", "reason" to reason)).andExpect(status().isOk).andReturn()
        val warningId = objectMapper.readTree(response.response.contentAsString)["warningId"].asText()
        assertNotNull(warningId)

        val rows = warningRows(user.id)
        assertEquals(1, rows.size, "exactly one warning row")
        val row = rows.single()
        assertEquals(warningId, row["id"].toString())
        assertEquals(acting.admin.id.toString(), row["admin_id"].toString())
        assertEquals("SPAM", row["reason_code"])
        assertEquals(reason, row["reason_text"])
        assertEquals(null, row["report_id"], "report_id is null in this phase")
        val createdAt = jdbcTemplate.queryForObject(
            "SELECT created_at FROM user_warnings WHERE id = ?", Timestamp::class.java, UUID.fromString(warningId)
        )!!.toInstant()
        assertEquals(ADMIN_TEST_ANCHOR, createdAt, "created_at comes from the injected clock")

        val audit = auditRows()
        assertEquals(1, audit.size, "exactly one USER_WARNED audit row")
        val entry = audit.single()
        assertEquals("SUCCESS", entry["outcome"])
        assertEquals("USER", entry["target_type"])
        assertEquals(user.id.toString(), entry["target_id"])
        assertEquals(reason, entry["reason"])
        assertEquals(acting.admin.id.toString(), entry["actor_admin_id"].toString())

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer ${user.token}")).andExpect(status().isOk)
        assertEquals(0, count("user_sanctions"), "a warning writes no sanction row")
    }

    // ---- rejections: nothing is written ----

    private fun assertNothingWritten(userId: UUID, label: String = "") {
        assertEquals(0, warningRows(userId).size, "$label: no warning row")
        assertEquals(0, auditRows().size, "$label: no audit row")
    }

    @Test
    fun `a missing null blank or oversized reason is a 400 with no warning and no audit row`() {
        val user = users.registerVerifiedUser("reasons@example.com")
        val bodies = listOf(
            "missing" to mapOf<String, Any?>("reasonCode" to "SPAM"),
            "null" to mapOf("reasonCode" to "SPAM", "reason" to null),
            "empty" to mapOf("reasonCode" to "SPAM", "reason" to ""),
            "blank" to mapOf("reasonCode" to "SPAM", "reason" to "   	 "),
            "1001 characters" to mapOf("reasonCode" to "SPAM", "reason" to "r".repeat(1001))
        )
        bodies.forEach { (label, body) ->
            warn(user.id, body).andExpect(status().isBadRequest)
            assertNothingWritten(user.id, label)
        }
    }

    @Test
    fun `a 1000 character reason is accepted and stored whole`() {
        val user = users.registerVerifiedUser("maxreason@example.com")
        val reason = "m".repeat(1000)

        warn(user.id, mapOf("reasonCode" to "OTHER", "reason" to reason)).andExpect(status().isOk)

        assertEquals(reason, warningRows(user.id).single()["reason_text"])
        assertEquals(reason, auditRows().single()["reason"])
    }

    @Test
    fun `a missing or unknown reasonCode is a 400 with nothing written`() {
        val user = users.registerVerifiedUser("codes@example.com")

        warn(user.id, mapOf("reason" to "why")).andExpect(status().isBadRequest)
        warn(user.id, mapOf("reasonCode" to null, "reason" to "why")).andExpect(status().isBadRequest)
        warn(user.id, mapOf("reasonCode" to "NOPE", "reason" to "why")).andExpect(status().isBadRequest)

        assertNothingWritten(user.id)
    }

    @Test
    fun `an unknown user id is a 404 with no rows`() {
        val unknown = UUID.randomUUID()

        warn(unknown, mapOf("reasonCode" to "SPAM", "reason" to "why")).andExpect(status().isNotFound)

        assertEquals(0, count("user_warnings"))
        assertEquals(0, auditRows().size)
    }

    @Test
    fun `no admin token is a 401 and an app-user token on the admin route is a 401`() {
        val user = users.registerVerifiedUser("noadmin@example.com")
        val body = mapOf("reasonCode" to "SPAM", "reason" to "why")

        warn(user.id, body, token = null).andExpect(status().isUnauthorized)
        warn(user.id, body, token = user.token).andExpect(status().isUnauthorized)

        assertNothingWritten(user.id)
    }

    // ---- D-07: repeat and sanctioned users ----

    @Test
    fun `warning a suspended and then a banned user returns 200 and appends a row each time`() {
        val suspended = users.registerVerifiedUser("suspended@example.com")
        val banned = users.registerVerifiedUser("banned@example.com")
        sanctions.suspend(suspended.id)
        sanctions.ban(banned.id)

        warn(suspended.id, mapOf("reasonCode" to "HARASSMENT", "reason" to "while suspended")).andExpect(status().isOk)
        warn(banned.id, mapOf("reasonCode" to "HARASSMENT", "reason" to "while banned")).andExpect(status().isOk)

        assertEquals(1, warningRows(suspended.id).size)
        assertEquals(1, warningRows(banned.id).size)
        assertEquals(2, auditRows().size)
        assertEquals(1, count("user_sanctions WHERE user_id = '${suspended.id}'"), "the warning added no sanction row")
    }

    @Test
    fun `warning the same user twice with identical text appends two rows and two audit rows`() {
        val user = users.registerVerifiedUser("twice@example.com")
        val body = mapOf("reasonCode" to "SPAM", "reason" to "identical text")

        warn(user.id, body).andExpect(status().isOk)
        warn(user.id, body).andExpect(status().isOk)

        val rows = warningRows(user.id)
        assertEquals(2, rows.size, "never deduplicated")
        assertEquals(2, rows.map { it["id"].toString() }.toSet().size)
        assertEquals(2, auditRows().size)
        assertEquals(0, count("user_sanctions"), "repeated warnings never escalate into a sanction")
    }

    // ---- T-21-03: the acting admin comes from the principal ----

    @Test
    fun `an adminId in the body is ignored and the principal is stored`() {
        val user = users.registerVerifiedUser("spoof@example.com")
        val spoofed = UUID.randomUUID()

        warn(user.id, mapOf("reasonCode" to "SPAM", "reason" to "why", "adminId" to spoofed.toString())).andExpect(status().isOk)

        assertEquals(acting.admin.id.toString(), warningRows(user.id).single()["admin_id"].toString())
        assertEquals(acting.admin.id.toString(), auditRows().single()["actor_admin_id"].toString())
        assertEquals(SanctionReasonCode.SPAM.name, warningRows(user.id).single()["reason_code"])
    }
}
