package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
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

    private lateinit var users: SanctionTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        acting = support.authenticated("ops@example.com")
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
}
