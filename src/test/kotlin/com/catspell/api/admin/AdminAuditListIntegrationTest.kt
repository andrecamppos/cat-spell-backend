package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditLogRepository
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.springframework.beans.factory.annotation.Qualifier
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
    @Autowired @Qualifier("requestMappingHandlerMapping") lateinit var handlerMapping: RequestMappingHandlerMapping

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

    // ---- Task 3: keyset pagination --------------------------------------------------------------------------

    /** Follows nextCursor to the end; returns each page's ids. Fails if the walk does not terminate. */
    private fun walk(token: String, vararg params: Pair<String, String>): List<List<Long>> {
        val pages = mutableListOf<List<Long>>()
        var cursor: String? = null
        repeat(100) {
            val query = if (cursor == null) params.toList() else params.toList() + ("cursor" to cursor!!)
            val body = list(token, *query.toTypedArray()).andExpect(status().isOk).body()
            pages += ids(body)
            cursor = nextCursor(body)
            if (cursor == null) return pages
        }
        throw AssertionError("cursor walk did not terminate")
    }

    private fun b64(raw: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())

    @Test
    fun `ties on occurred_at paginate with no overlap and no gap`() {
        val token = support.authenticated().token
        val inserted = (1..7).map { insertRow(occurredAt = at(50)) }

        val pages = walk(token, "limit" to "3")

        val expected = inserted.sortedDescending()
        assertEquals(listOf(expected.subList(0, 3), expected.subList(3, 6), expected.subList(6, 7)), pages)
    }

    @Test
    fun `a page ending exactly on the last row has a null cursor`() {
        val token = support.authenticated().token
        val six = (1..6).map { insertRow() }.sortedDescending()

        val first = list(token, "limit" to "3").andExpect(status().isOk).body()
        assertEquals(six.subList(0, 3), ids(first))
        val cursor = requireNotNull(nextCursor(first))
        val second = list(token, "limit" to "3", "cursor" to cursor).andExpect(status().isOk).body()
        assertEquals(six.subList(3, 6), ids(second))
        assertEquals(null, nextCursor(second))

        val all = list(token, "limit" to "6").andExpect(status().isOk).body()
        assertEquals(six, ids(all))
        assertEquals(null, nextCursor(all))

        // one more row: seven rows, pages of 3, 3 and 1
        insertRow()
        assertEquals(listOf(3, 3, 1), walk(token, "limit" to "3").map { it.size })
    }

    @Test
    fun `four rows with limit three give a second page of one`() {
        val token = support.authenticated().token
        val rows = (1..4).map { insertRow() }.sortedDescending()

        assertEquals(listOf(rows.subList(0, 3), rows.subList(3, 4)), walk(token, "limit" to "3"))
    }

    @Test
    fun `empty table non matching filter and old cursor all return an empty page`() {
        val token = support.authenticated().token

        for (params in listOf(
            emptyList(),
            listOf("action" to "ADMIN_DISABLED"),
            listOf("cursor" to AuditCursorForTest.encode(1))
        )) {
            list(token, *params.toTypedArray()).andExpect(status().isOk)
                .andExpect(jsonPath("$.items").isArray)
                .andExpect(jsonPath("$.items").isEmpty)
                .andExpect(jsonPath("$.nextCursor").value(null as Any?))
        }

        val only = insertRow(details = "only")
        assertEquals(listOf(only), ids(list(token).andExpect(status().isOk).body()))
        val withCursor = list(token, "cursor" to AuditCursorForTest.encode(only)).andExpect(status().isOk).body()
        assertEquals(emptyList<Long>(), ids(withCursor))
        assertEquals(null, nextCursor(withCursor))
        val missed = list(token, "action" to "ADMIN_DISABLED").andExpect(status().isOk).body()
        assertEquals(emptyList<Long>(), ids(missed))
    }

    @Test
    fun `limit is clamped to 1 to 200, defaults to 50 and a non numeric limit is 400`() {
        val token = support.authenticated().token
        insertBulk(205)

        fun page(vararg params: Pair<String, String>) =
            list(token, *params).andExpect(status().isOk).body()

        assertEquals(1, ids(page("limit" to "0")).size)
        assertEquals(1, ids(page("limit" to "-5")).size)
        assertEquals(1, ids(page("limit" to "1")).size)
        assertEquals(200, ids(page("limit" to "1000")).size)
        assertTrue(nextCursor(page("limit" to "1000")) != null)
        assertEquals(200, ids(page("limit" to "200")).size)
        assertEquals(50, ids(page()).size)
        assertTrue(nextCursor(page()) != null)
        list(token, "limit" to "abc").andExpect(status().isBadRequest)
        list(token, "limit" to "99999999999999999999").andExpect(status().isBadRequest)

        // The whole table walks to the end with each row exactly once.
        val all = walk(token, "limit" to "1000").flatten()
        assertEquals(205, all.size)
        assertEquals(205, all.toSet().size)
    }

    @Test
    fun `forged and non canonical cursors are 400 and never echoed`() {
        val token = support.authenticated().token
        insertRow()

        val tampered = listOf(
            "!!!",
            "djE6YWJj",
            b64("v2:5"),
            b64("v1:0"),
            b64("v1:-3"),
            b64("v1:99999999999999999999"),
            b64("v1:5:6"),
            "djE6NQ==",
            b64("v1:05"),
            b64("v1:+5"),
            b64(" v1:5"),
            b64("v1:5 "),
            b64("v1:"),
            b64("V1:5"),
            "djE6NQ ",
            "not base64 at all"
        )
        for (raw in tampered) {
            val body = list(token, "cursor" to raw).andExpect(status().isBadRequest).body()
            assertTrue(!body.contains(raw)) { "cursor echoed in response: $raw" }
        }
        list(token, "cursor" to "").andExpect(status().isBadRequest)

        val newest = list(token, "cursor" to AuditCursorForTest.encode(Long.MAX_VALUE))
            .andExpect(status().isOk).body()
        assertEquals(1, ids(newest).size)
    }

    @Test
    fun `rows inserted between page requests never shift the walk in progress`() {
        val token = support.authenticated().token
        val older = (1..10).map { insertRow() }.sortedDescending()

        val first = list(token, "limit" to "3").andExpect(status().isOk).body()
        assertEquals(older.subList(0, 3), ids(first))
        var cursor = requireNotNull(nextCursor(first))

        val meta = AdminRequestMeta.of("203.0.113.9", "JUnit/1.0")
        val newer = tx.execute {
            (1..5).map {
                auditService.record(AdminAuditAction.ADMIN_UNLOCKED, AdminAuditOutcome.SUCCESS, null, meta).id!!
            }
        }!!
        assertTrue(newer.all { it > older.first() })

        val walked = mutableListOf<Long>()
        walked += ids(first)
        while (true) {
            val body = list(token, "limit" to "3", "cursor" to cursor).andExpect(status().isOk).body()
            walked += ids(body)
            cursor = nextCursor(body) ?: break
        }

        assertEquals(older, walked)
        assertTrue(walked.none { it in newer })
    }

    @Test
    fun `cursor paging with a repeated filter returns only matching rows`() {
        val token = support.authenticated().token
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val mine = mutableListOf<Long>()
        repeat(9) { i ->
            val id = insertRow(actor = if (i % 3 == 0) b else a)
            if (i % 3 != 0) mine += id
        }

        val pages = walk(token, "actor" to a.toString(), "limit" to "4")

        assertEquals(listOf(mine.sortedDescending().take(4), mine.sortedDescending().drop(4)), pages)
    }

    @Test
    fun `audit route is read only and exposes no write path`() {
        val token = support.authenticated().token
        insertRow()

        for (request in listOf(
            post(path), put(path), patch(path), delete(path)
        )) {
            mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, support.bearer(token)))
                .andExpect(status().isMethodNotAllowed)
        }
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log", Long::class.java))

        val mappings = handlerMapping.handlerMethods.filter { (info, _) ->
            info.pathPatternsCondition?.patternValues?.any { it == path || it.startsWith("$path/") } == true
        }
        assertEquals(1, mappings.size)
        assertEquals(setOf(RequestMethod.GET), mappings.keys.single().methodsCondition.methods)

        val declared = AdminAuditLogRepository::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(setOf("save", "findById", "count"), declared)
    }

    private object AuditCursorForTest {
        fun encode(id: Long): String = com.catspell.api.admin.audit.AuditCursor.encode(id)
    }
}
