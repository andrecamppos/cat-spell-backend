package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.common.security.JwtService
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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

    // ---- Task 2: filters, date range, validation ----------------------------------------------------------

    private fun idsOf(token: String, vararg params: Pair<String, String>): List<Long> =
        ids(list(token, *params).andExpect(status().isOk).body())

    @Test
    fun `single and combined filters return exactly the matching rows newest first`() {
        val token = support.authenticated().token
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val r1 = insertRow(actor = a, action = AdminAuditAction.ADMIN_DISABLED, targetType = "ADMIN", targetId = "t1")
        val r2 = insertRow(
            actor = b, action = AdminAuditAction.ADMIN_DISABLED, outcome = AdminAuditOutcome.FAILURE,
            targetType = "ADMIN", targetId = "t2"
        )
        val r3 = insertRow(actor = a, action = AdminAuditAction.INVITE_ISSUED, targetType = "INVITE", targetId = "i1")
        val r4 = insertRow(actor = b, action = AdminAuditAction.WAITLIST_CONVERTED, targetType = "WAITLIST", targetId = "w1")
        val r5 = insertRow(
            actor = null, action = AdminAuditAction.ADMIN_LOGIN_FAILED, outcome = AdminAuditOutcome.FAILURE,
            attemptedEmail = "ghost@example.com"
        )
        val r6 = insertRow(
            actor = a, action = AdminAuditAction.ADMIN_ENABLED, outcome = AdminAuditOutcome.FAILURE,
            targetType = "ADMIN", targetId = "t1"
        )

        assertEquals(listOf(r6, r5, r4, r3, r2, r1), idsOf(token))
        assertEquals(listOf(r6, r3, r1), idsOf(token, "actor" to a.toString()))
        assertEquals(listOf(r4, r2), idsOf(token, "actor" to b.toString()))
        assertEquals(listOf(r2, r1), idsOf(token, "action" to "ADMIN_DISABLED"))
        assertEquals(listOf(r6, r2, r1), idsOf(token, "targetType" to "ADMIN"))
        assertEquals(listOf(r6, r1), idsOf(token, "targetId" to "t1"))
        assertEquals(listOf(r6, r5, r2), idsOf(token, "outcome" to "FAILURE"))
        assertEquals(listOf(r4, r3, r1), idsOf(token, "outcome" to "SUCCESS"))

        assertEquals(listOf(r6), idsOf(token, "actor" to a.toString(), "outcome" to "FAILURE"))
        assertEquals(
            listOf(r6, r1),
            idsOf(token, "actor" to a.toString(), "targetType" to "ADMIN", "targetId" to "t1")
        )
        assertEquals(emptyList<Long>(), idsOf(token, "actor" to b.toString(), "action" to "INVITE_ISSUED"))

        // The null-actor failed-login row is found by outcome and never by an actor filter.
        assertTrue(r5 in idsOf(token, "outcome" to "FAILURE"))
        assertTrue(r5 !in idsOf(token, "actor" to a.toString()))
        assertTrue(r5 !in idsOf(token, "actor" to b.toString()))
    }

    @Test
    fun `date range is half open to the microsecond`() {
        val token = support.authenticated().token
        val t = at(100)
        val before = insertRow(occurredAt = t.minusNanos(1000))
        val exact = insertRow(occurredAt = t)
        val after = insertRow(occurredAt = t.plusNanos(1000))

        assertEquals(listOf(after, exact), idsOf(token, "from" to t.toString()))
        assertEquals(listOf(after, exact, before), idsOf(token, "from" to t.minusNanos(1000).toString()))
        assertEquals(listOf(before), idsOf(token, "to" to t.toString()))
        assertEquals(listOf(exact, before), idsOf(token, "to" to t.plusNanos(1000).toString()))
        assertEquals(listOf(exact), idsOf(token, "from" to t.toString(), "to" to t.plusNanos(1000).toString()))

        val empty = list(token, "from" to t.toString(), "to" to t.toString()).andExpect(status().isOk).body()
        assertEquals(emptyList<Long>(), ids(empty))
        assertEquals(null, nextCursor(empty))

        list(token, "from" to t.plusNanos(1000).toString(), "to" to t.toString()).andExpect(status().isBadRequest)
    }

    @Test
    fun `iso instants with and without fractions are accepted and bad dates are 400`() {
        val token = support.authenticated().token
        val row = insertRow(occurredAt = at(0, 500_000))

        assertEquals(listOf(row), idsOf(token, "from" to "2031-03-04T05:06:07Z"))
        assertEquals(listOf(row), idsOf(token, "from" to "2031-03-04T05:06:07.500000Z"))
        assertEquals(listOf(row), idsOf(token, "to" to "2031-03-04T05:06:08Z"))
        assertEquals(listOf(row), idsOf(token, "to" to "2031-03-04T05:06:07.5000001Z"))

        for (bad in listOf("yesterday", "2030-13-45T00:00:00Z", "", "2031-03-04", "1700000000")) {
            list(token, "from" to bad).andExpect(status().isBadRequest)
            list(token, "to" to bad).andExpect(status().isBadRequest)
        }

        val none = list(token, "from" to "2040-01-01T00:00:00Z", "to" to "2040-01-02T00:00:00Z")
            .andExpect(status().isOk).body()
        assertEquals(emptyList<Long>(), ids(none))
        assertEquals(null, nextCursor(none))
    }

    @Test
    fun `invalid enum and uuid filters are 400 problem bodies and injection text is data`() {
        val token = support.authenticated().token
        insertRow(targetType = "ADMIN", targetId = "1")

        for ((name, value) in listOf(
            "action" to "NOT_AN_ACTION",
            "action" to "admin_disabled",
            "action" to "",
            "outcome" to "MAYBE",
            "outcome" to "success",
            "actor" to "not-a-uuid"
        )) {
            list(token, name to value)
                .andExpect(status().isBadRequest)
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        }

        for (hostile in listOf("x' OR '1'='1", "%", "'; DROP TABLE admin_audit_log; --", "1 OR 1=1")) {
            assertEquals(emptyList<Long>(), idsOf(token, "targetId" to hostile))
            assertEquals(emptyList<Long>(), idsOf(token, "targetType" to hostile))
        }
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Long::class.java))
    }

    @Test
    fun `a failed login row with attempted email and no actor is retrievable`() {
        val token = support.authenticated().token
        val id = insertRow(
            actor = null, action = AdminAuditAction.ADMIN_LOGIN_FAILED, outcome = AdminAuditOutcome.FAILURE,
            attemptedEmail = "ghost@example.com", details = "unknown_account", ip = "198.51.100.7"
        )

        val body = list(token, "action" to "ADMIN_LOGIN_FAILED", "outcome" to "FAILURE")
            .andExpect(status().isOk).body()

        assertEquals(listOf(id), ids(body))
        assertEquals("ghost@example.com", JsonPath.read<String>(body, "$.items[0].attemptedEmail"))
        assertEquals(null, JsonPath.read<String?>(body, "$.items[0].actorAdminId"))
        assertEquals("unknown_account", JsonPath.read<String>(body, "$.items[0].details"))
    }
}
