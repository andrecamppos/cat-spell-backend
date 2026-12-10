package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.common.security.JwtService
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * ADM-13 / D-11: the audit list through the real admin filter chain. Rows are seeded straight into the table with
 * explicit microsecond timestamps (the test schema carries no immutability triggers), except where a real
 * [AdminAuditService.record] write is the point of the test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminAuditListIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var auditService: AdminAuditService
    @Autowired lateinit var transactionManager: PlatformTransactionManager
    @Autowired lateinit var userJwtService: JwtService

    private val tx by lazy { TransactionTemplate(transactionManager) }

    private val path = "/api/admin/audit"

    @BeforeEach
    fun resetTestClock() = support.resetClock()

    // ---- helpers -------------------------------------------------------------------------------------------

    private fun at(seconds: Long, micros: Long = 0): Instant =
        Instant.parse("2031-03-04T05:06:07Z").plusSeconds(seconds).plusNanos(micros * 1000)

    private fun insertRow(
        occurredAt: Instant = at(0),
        actor: UUID? = null,
        action: AdminAuditAction = AdminAuditAction.ADMIN_LOGIN_SUCCESS,
        outcome: AdminAuditOutcome = AdminAuditOutcome.SUCCESS,
        targetType: String? = null,
        targetId: String? = null,
        attemptedEmail: String? = null,
        reason: String? = null,
        ip: String? = null,
        userAgent: String? = null,
        details: String? = null
    ): Long = jdbcTemplate.queryForObject(
        """
        INSERT INTO admin_audit_log
            (occurred_at, actor_admin_id, attempted_email, action, target_type, target_id, reason, outcome, ip,
             user_agent, details)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        Timestamp.from(occurredAt), actor, attemptedEmail, action.name, targetType, targetId, reason, outcome.name,
        ip, userAgent, details
    )!!

    private fun insertBulk(count: Int, occurredAt: Instant = at(0)) {
        jdbcTemplate.batchUpdate(
            "INSERT INTO admin_audit_log (occurred_at, action, outcome) VALUES (?, ?, ?)",
            (1..count).map {
                arrayOf<Any>(Timestamp.from(occurredAt), AdminAuditAction.ADMIN_LOGIN_SUCCESS.name, "SUCCESS")
            }
        )
    }

    private fun list(token: String, vararg params: Pair<String, String>): ResultActions =
        mockMvc.perform(
            get(path)
                .also { req -> params.forEach { (k, v) -> req.param(k, v) } }
                .header(HttpHeaders.AUTHORIZATION, support.bearer(token))
        )

    private fun ResultActions.body(): String = andReturn().response.contentAsString

    private fun ids(body: String): List<Long> =
        JsonPath.read<List<Number>>(body, "$.items[*].id").map { it.toLong() }

    private fun nextCursor(body: String): String? = JsonPath.read<String?>(body, "$.nextCursor")

    // ---- Task 1: tracer ------------------------------------------------------------------------------------

    @Test
    fun `lists real audit rows newest first with every field populated`() {
        val seed = support.authenticated()
        val actor = UUID.randomUUID()
        val meta = AdminRequestMeta.of("203.0.113.9", "JUnit/1.0")
        val written = tx.execute {
            listOf(
                auditService.record(
                    AdminAuditAction.ADMIN_DISABLED, AdminAuditOutcome.SUCCESS, actor, meta,
                    attemptedEmail = "target@example.com", targetType = "ADMIN", targetId = "abc-1",
                    reason = "left the company", details = "d1"
                ),
                auditService.record(AdminAuditAction.ADMIN_UNLOCKED, AdminAuditOutcome.SUCCESS, actor, meta),
                auditService.record(
                    AdminAuditAction.ADMIN_LOGIN_FAILED, AdminAuditOutcome.FAILURE, null, meta,
                    attemptedEmail = "nobody@example.com", details = "unknown_account"
                )
            )
        }!!

        val body = list(seed.token).andExpect(status().isOk).body()

        val expectedIds = written.map { it.id!! }.sortedDescending()
        assertEquals(expectedIds, ids(body))
        assertEquals(null, nextCursor(body))

        val first = written[0]
        val idx = expectedIds.indexOf(first.id!!)
        assertEquals(first.id!!.toLong(), JsonPath.read<Number>(body, "$.items[$idx].id").toLong())
        assertEquals(first.occurredAt, Instant.parse(JsonPath.read<String>(body, "$.items[$idx].occurredAt")))
        assertEquals(actor.toString(), JsonPath.read<String>(body, "$.items[$idx].actorAdminId"))
        assertEquals("target@example.com", JsonPath.read<String>(body, "$.items[$idx].attemptedEmail"))
        assertEquals("ADMIN_DISABLED", JsonPath.read<String>(body, "$.items[$idx].action"))
        assertEquals("ADMIN", JsonPath.read<String>(body, "$.items[$idx].targetType"))
        assertEquals("abc-1", JsonPath.read<String>(body, "$.items[$idx].targetId"))
        assertEquals("left the company", JsonPath.read<String>(body, "$.items[$idx].reason"))
        assertEquals("SUCCESS", JsonPath.read<String>(body, "$.items[$idx].outcome"))
        assertEquals("203.0.113.9", JsonPath.read<String>(body, "$.items[$idx].ip"))
        assertEquals("JUnit/1.0", JsonPath.read<String>(body, "$.items[$idx].userAgent"))
        assertEquals("d1", JsonPath.read<String>(body, "$.items[$idx].details"))
    }

    @Test
    fun `no token an app-user token and the legacy header alone are all 401`() {
        insertRow()
        val userToken = userJwtService.generateAccessToken(UUID.randomUUID(), "user@example.com")

        mockMvc.perform(get(path)).andExpect(status().isUnauthorized)
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, support.bearer(userToken)))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get(path).header("X-Admin-Token", "legacy-secret-value"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `response is json and carries exactly the twelve documented fields`() {
        val seed = support.authenticated()
        insertRow(
            actor = UUID.randomUUID(), attemptedEmail = "a@example.com", targetType = "ADMIN", targetId = "1",
            reason = "r", ip = "1.2.3.4", userAgent = "ua", details = "d"
        )

        val result = list(seed.token).andExpect(status().isOk)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        val keys = JsonPath.read<Map<String, Any?>>(result.body(), "$.items[0]").keys
        assertEquals(
            setOf(
                "id", "occurredAt", "actorAdminId", "attemptedEmail", "action", "targetType", "targetId", "reason",
                "outcome", "ip", "userAgent", "details"
            ),
            keys
        )
        result.andExpect(jsonPath("$.nextCursor").value(null as Any?))
    }
}
