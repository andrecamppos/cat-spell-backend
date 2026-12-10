package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.account.Admin
import com.catspell.api.admin.account.AdminAccountService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminAuthException
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.common.exception.ResourceNotFoundException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * D-04 / D-07 / D-08 / ADM-09 / ADM-12: the minimal admin management API under `/api/admin/admins`. Authentication
 * material (live sessions and bearer tokens) is seeded through [AdminTestSupport]; state and audit evidence are read
 * straight from the database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminAccountLifecycleIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var passwordService: AdminPasswordService
    @Autowired lateinit var accountService: AdminAccountService

    @BeforeEach
    fun setUp() {
        support.resetClock()
    }

    private fun json(result: ResultActions): JsonNode =
        objectMapper.readTree(result.andReturn().response.contentAsString)

    private fun body(vararg pairs: Pair<String, Any?>): String =
        objectMapper.writeValueAsString(linkedMapOf(*pairs))

    private fun createAdmin(token: String?, requestBody: String): ResultActions {
        val request = post("/api/admin/admins").contentType(MediaType.APPLICATION_JSON).content(requestBody)
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun login(email: String, password: String): ResultActions =
        mockMvc.perform(
            post("/api/admin/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("email" to email, "password" to password))
        )

    private fun count(table: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun auditCount(action: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM admin_audit_log WHERE action = ?", Int::class.java, action)!!

    private fun allAuditText(): String =
        jdbcTemplate.queryForList(
            """
            SELECT COALESCE(attempted_email, '') || '|' || action || '|' || COALESCE(target_type, '') || '|' ||
                   COALESCE(target_id, '') || '|' || COALESCE(reason, '') || '|' || outcome || '|' ||
                   COALESCE(ip, '') || '|' || COALESCE(user_agent, '') || '|' || COALESCE(details, '')
            FROM admin_audit_log
            """.trimIndent(),
            String::class.java
        ).joinToString("\n")

    // ---- Task 1: create, audit, forced-change login, list ----

    @Test
    fun `creating an admin returns a summary with the forced-change state and no credential field`() {
        val acting = support.authenticated("acting@example.com")

        val response = createAdmin(
            acting.token,
            body(
                "email" to "  New.Admin@Example.com ",
                "temporaryPassword" to TEMP_PASSWORD,
                "reason" to "onboarding a second operator"
            )
        ).andExpect(status().isCreated)
        val text = response.andReturn().response.contentAsString
        val summary = objectMapper.readTree(text)

        assertEquals("new.admin@example.com", summary["email"].asText())
        assertTrue(summary["enabled"].asBoolean())
        assertTrue(summary["mustChangePassword"].asBoolean())
        assertFalse(summary["totpEnrolled"].asBoolean())
        assertFalse(summary["locked"].asBoolean())
        assertTrue(summary["lockedUntil"].isNull)
        assertEquals(
            setOf("id", "email", "enabled", "mustChangePassword", "totpEnrolled", "locked", "lockedUntil", "createdAt"),
            summary.propertyNames().toSet()
        )
        assertFalse(text.contains(TEMP_PASSWORD))
        assertFalse(text.contains("\$2"))
    }

    @Test
    fun `the created row stores only a BCrypt hash and one audit row records the creation with its reason`() {
        val acting = support.authenticated("acting@example.com")
        val summary = json(
            createAdmin(
                acting.token,
                body(
                    "email" to "New.Admin@Example.com",
                    "temporaryPassword" to TEMP_PASSWORD,
                    "reason" to "onboarding a second operator"
                )
            ).andExpect(status().isCreated)
        )
        val newId = summary["id"].asText()

        val row = jdbcTemplate.queryForMap("SELECT * FROM admins WHERE email = 'new.admin@example.com'")
        assertEquals(newId, row["id"].toString())
        val hash = row["password_hash"] as String
        assertTrue(hash.startsWith("\$2"))
        assertTrue(passwordService.matches(TEMP_PASSWORD, hash))
        assertEquals(true, row["must_change_password"])
        assertNull(row["totp_secret_enc"])
        assertNull(row["totp_confirmed_at"])
        assertEquals(acting.admin.id.toString(), row["created_by_admin_id"].toString())

        assertEquals(1, auditCount("ADMIN_CREATED"))
        val audit = jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = 'ADMIN_CREATED'")
        assertEquals("SUCCESS", audit["outcome"])
        assertEquals(acting.admin.id.toString(), audit["actor_admin_id"].toString())
        assertEquals("ADMIN", audit["target_type"])
        assertEquals(newId, audit["target_id"])
        assertEquals("onboarding a second operator", audit["reason"])
        assertFalse(allAuditText().contains(TEMP_PASSWORD))
    }

    @Test
    fun `the new admin logs in with the temporary password and only reaches the forced password change`() {
        val acting = support.authenticated("acting@example.com")
        createAdmin(
            acting.token,
            body("email" to "new.admin@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "onboarding")
        ).andExpect(status().isCreated)

        val response = json(login("new.admin@example.com", TEMP_PASSWORD).andExpect(status().isOk))

        assertEquals("PASSWORD_CHANGE_REQUIRED", response["status"].asText())
        assertNull(response["accessToken"])
        val sessions = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_sessions s JOIN admins a ON a.id = s.admin_id WHERE a.email = ?",
            Int::class.java,
            "new.admin@example.com"
        )
        assertEquals(0, sessions)
    }

    @Test
    fun `the list is ordered by creation time, exposes summary fields only and needs a bearer token`() {
        val acting = support.authenticated("acting@example.com")
        support.clock.advance(Duration.ofMinutes(1))
        createAdmin(
            acting.token,
            body("email" to "second@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "onboarding")
        ).andExpect(status().isCreated)

        val result = mockMvc.perform(
            get("/api/admin/admins").header("Authorization", support.bearer(acting.token))
        ).andExpect(status().isOk)
        val text = result.andReturn().response.contentAsString
        val list = objectMapper.readTree(text)

        assertEquals(2, list.size())
        assertEquals("acting@example.com", list[0]["email"].asText())
        assertEquals("second@example.com", list[1]["email"].asText())
        assertTrue(list[0]["totpEnrolled"].asBoolean())
        assertTrue(list[1]["mustChangePassword"].asBoolean())
        for (entry in list) {
            assertEquals(
                setOf("id", "email", "enabled", "mustChangePassword", "totpEnrolled", "locked", "lockedUntil", "createdAt"),
                entry.propertyNames().toSet()
            )
        }
        assertFalse(text.contains("\$2"))
        assertFalse(text.contains("password_hash", ignoreCase = true))
        assertNotNull(list[0]["createdAt"])

        mockMvc.perform(get("/api/admin/admins")).andExpect(status().isUnauthorized)
        mockMvc.perform(
            post("/api/admin/admins").contentType(MediaType.APPLICATION_JSON)
                .content(body("email" to "x@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "r"))
        ).andExpect(status().isUnauthorized)
    }

    // ---- Task 2: disable, enable, reset TOTP, reset password, unlock ----

    private fun act(token: String?, id: Any, action: String, requestBody: String): ResultActions {
        val request = post("/api/admin/admins/$id/$action").contentType(MediaType.APPLICATION_JSON).content(requestBody)
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun reasonBody(reason: String = "operator decision") = body("reason" to reason)

    private fun listStatus(token: String): Int =
        mockMvc.perform(get("/api/admin/admins").header("Authorization", support.bearer(token)))
            .andReturn().response.status

    private fun adminRow(email: String): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admins WHERE email = ?", email)

    private fun adminsSnapshot(): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("SELECT * FROM admins ORDER BY email")

    private fun revokedReasons(adminId: UUID): List<String?> =
        jdbcTemplate.queryForList(
            "SELECT revoked_reason FROM admin_sessions WHERE admin_id = ? AND revoked_at IS NOT NULL",
            String::class.java,
            adminId
        )

    private fun auditTotal(): Int = count("admin_audit_log")

    private fun auditRow(action: String): Map<String, Any?> =
        jdbcTemplate.queryForMap("SELECT * FROM admin_audit_log WHERE action = ?", action)

    @Test
    fun `disabling an admin cuts the unexpired token on the very next request and revokes every session`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        val secondSession = support.createSession(target.admin)
        assertEquals(200, listStatus(target.token))

        val summary = json(
            act(actor.token, target.admin.id!!, "disable", reasonBody("left the team")).andExpect(status().isOk)
        )

        assertFalse(summary["enabled"].asBoolean())
        assertEquals(401, listStatus(target.token))
        assertEquals(401, listStatus(support.accessToken(target.admin, secondSession)))
        assertEquals(listOf("ADMIN_DISABLED", "ADMIN_DISABLED"), revokedReasons(target.admin.id!!))
        assertEquals(0, count("admin_sessions WHERE revoked_at IS NULL AND admin_id = '${target.admin.id}'"))
        assertEquals(401, login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andReturn().response.status)
        assertEquals(1, auditCount("ADMIN_DISABLED"))
        val audit = auditRow("ADMIN_DISABLED")
        assertEquals("left the team", audit["reason"])
        assertEquals(actor.admin.id.toString(), audit["actor_admin_id"].toString())
        assertEquals(target.admin.id.toString(), audit["target_id"])
        assertEquals("ADMIN", audit["target_type"])
        assertEquals("SUCCESS", audit["outcome"])
        // the actor is untouched and still works
        assertEquals(200, listStatus(actor.token))
    }

    @Test
    fun `enabling restores login, and repeating enable or disable is a 409 with no audit row`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        act(actor.token, target.admin.id!!, "disable", reasonBody()).andExpect(status().isOk)
        assertEquals(1, auditTotal())

        act(actor.token, target.admin.id!!, "disable", reasonBody())
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ADMIN_STATE_UNCHANGED"))
        assertEquals(1, auditTotal())

        val summary = json(act(actor.token, target.admin.id!!, "enable", reasonBody("back")).andExpect(status().isOk))
        assertTrue(summary["enabled"].asBoolean())
        assertEquals(1, auditCount("ADMIN_ENABLED"))
        assertEquals("back", auditRow("ADMIN_ENABLED")["reason"])
        val login = json(login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))
        assertEquals("TOTP_REQUIRED", login["status"].asText())

        act(actor.token, target.admin.id!!, "enable", reasonBody())
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ADMIN_STATE_UNCHANGED"))
        assertEquals(2, auditTotal())
    }

    @Test
    fun `resetting the totp clears the factor and sessions and sends the next login to enrollment`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        jdbcTemplate.update("UPDATE admins SET totp_last_used_step = 123 WHERE id = ?", target.admin.id)

        val summary = json(act(actor.token, target.admin.id!!, "reset-totp", reasonBody("lost phone")).andExpect(status().isOk))

        assertFalse(summary["totpEnrolled"].asBoolean())
        val row = adminRow("b@example.com")
        assertNull(row["totp_secret_enc"])
        assertNull(row["totp_confirmed_at"])
        assertNull(row["totp_last_used_step"])
        assertEquals(listOf("TOTP_RESET"), revokedReasons(target.admin.id!!))
        assertEquals(401, listStatus(target.token))
        assertEquals(1, auditCount("ADMIN_TOTP_RESET"))
        assertEquals("lost phone", auditRow("ADMIN_TOTP_RESET")["reason"])
        val login = json(login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))
        assertEquals("TOTP_ENROLLMENT_REQUIRED", login["status"].asText())
    }

    @Test
    fun `resetting the password forces a change, revokes sessions and never stores the temporary password`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        val oldHash = adminRow("b@example.com")["password_hash"] as String

        val shortAttempt = act(
            actor.token, target.admin.id!!, "reset-password",
            body("temporaryPassword" to "elevenchars", "reason" to "x")
        ).andExpect(status().isBadRequest)
        assertFalse(shortAttempt.andReturn().response.contentAsString.contains("elevenchars"))
        assertEquals(oldHash, adminRow("b@example.com")["password_hash"])
        assertEquals(0, auditTotal())
        assertEquals(200, listStatus(target.token))

        val summary = json(
            act(
                actor.token, target.admin.id!!, "reset-password",
                body("temporaryPassword" to RESET_PASSWORD, "reason" to "forgot password")
            ).andExpect(status().isOk)
        )

        assertTrue(summary["mustChangePassword"].asBoolean())
        val row = adminRow("b@example.com")
        val newHash = row["password_hash"] as String
        assertTrue(newHash != oldHash)
        assertTrue(passwordService.matches(RESET_PASSWORD, newHash))
        assertEquals(true, row["must_change_password"])
        assertEquals(listOf("PASSWORD_RESET"), revokedReasons(target.admin.id!!))
        assertEquals(401, listStatus(target.token))
        assertEquals(1, auditCount("ADMIN_PASSWORD_RESET"))
        assertEquals("forgot password", auditRow("ADMIN_PASSWORD_RESET")["reason"])
        assertFalse(allAuditText().contains(RESET_PASSWORD))
        assertEquals(401, login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andReturn().response.status)
        val login = json(login("b@example.com", RESET_PASSWORD).andExpect(status().isOk))
        assertEquals("PASSWORD_CHANGE_REQUIRED", login["status"].asText())
    }

    @Test
    fun `unlocking clears the lock at once so the correct password works, and unlocking an unlocked admin is idempotent`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        val bystander = support.createAdmin(email = "c@example.com")
        repeat(5) { assertEquals(401, login("b@example.com", "Wrong-Password-123").andReturn().response.status) }
        assertEquals(5, adminRow("b@example.com")["failed_attempts"])
        assertNotNull(adminRow("b@example.com")["locked_until"])
        assertEquals(401, login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andReturn().response.status)
        val locked = json(
            mockMvc.perform(get("/api/admin/admins").header("Authorization", support.bearer(actor.token)))
                .andExpect(status().isOk)
        ).first { it["email"].asText() == "b@example.com" }
        assertTrue(locked["locked"].asBoolean())
        assertFalse(locked["lockedUntil"].isNull)

        val summary = json(act(actor.token, target.admin.id!!, "unlock", reasonBody("verified by phone")).andExpect(status().isOk))

        assertFalse(summary["locked"].asBoolean())
        val row = adminRow("b@example.com")
        assertEquals(0, row["failed_attempts"])
        assertNull(row["locked_until"])
        assertNull(row["failure_window_started_at"])
        assertEquals(1, auditCount("ADMIN_UNLOCKED"))
        assertEquals("verified by phone", auditRow("ADMIN_UNLOCKED")["reason"])
        val login = json(login("b@example.com", AdminTestSupport.DEFAULT_PASSWORD).andExpect(status().isOk))
        assertEquals("TOTP_REQUIRED", login["status"].asText())

        act(actor.token, bystander.id!!, "unlock", reasonBody("precaution")).andExpect(status().isOk)
        assertEquals(2, auditCount("ADMIN_UNLOCKED"))
    }

    @Test
    fun `acting on your own account is refused with no change and no audit row`() {
        val actor = support.authenticated("a@example.com")
        support.authenticated("b@example.com")
        jdbcTemplate.update("UPDATE admins SET failed_attempts = 3 WHERE id = ?", actor.admin.id)
        val before = adminsSnapshot()
        val sessionsBefore = count("admin_sessions WHERE revoked_at IS NULL")

        val bodies = mapOf(
            "disable" to reasonBody(),
            "enable" to reasonBody(),
            "reset-totp" to reasonBody(),
            "reset-password" to body("temporaryPassword" to RESET_PASSWORD, "reason" to "self"),
            "unlock" to reasonBody()
        )
        for ((action, requestBody) in bodies) {
            act(actor.token, actor.admin.id!!, action, requestBody)
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("SELF_ACTION_NOT_ALLOWED"))
        }

        assertEquals(before, adminsSnapshot())
        assertEquals(sessionsBefore, count("admin_sessions WHERE revoked_at IS NULL"))
        assertEquals(0, auditTotal())
        assertEquals(200, listStatus(actor.token))
    }

    @Test
    fun `a missing, blank or over-long reason is a 400 on every mutation with no change and no audit row`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        val before = adminsSnapshot()
        val tooLong = "r".repeat(1001)

        fun variants(action: String): List<String> {
            val extra = if (action == "reset-password") arrayOf("temporaryPassword" to RESET_PASSWORD) else emptyArray()
            return listOf(
                body(*extra),
                body(*extra, "reason" to ""),
                body(*extra, "reason" to "   "),
                body(*extra, "reason" to tooLong)
            )
        }
        for (action in listOf("disable", "enable", "reset-totp", "reset-password", "unlock")) {
            for (requestBody in variants(action)) {
                act(actor.token, target.admin.id!!, action, requestBody).andExpect(status().isBadRequest)
            }
        }
        // creation obeys the same reason rules
        for (reason in listOf(null, "", "  ", tooLong)) {
            createAdmin(
                actor.token,
                body("email" to "x@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to reason)
            ).andExpect(status().isBadRequest)
        }

        assertEquals(before, adminsSnapshot())
        assertEquals(0, count("admin_sessions WHERE revoked_at IS NOT NULL"))
        assertEquals(0, auditTotal())

        act(actor.token, target.admin.id!!, "unlock", reasonBody("r".repeat(1000))).andExpect(status().isOk)
        assertEquals(1000, (auditRow("ADMIN_UNLOCKED")["reason"] as String).length)
    }

    @Test
    fun `an unknown target is 404, a malformed id is 400 and every mutation needs a bearer`() {
        val actor = support.authenticated("a@example.com")
        val target = support.authenticated("b@example.com")
        val unknown = UUID.randomUUID()
        val before = adminsSnapshot()
        val actions = listOf("disable", "enable", "reset-totp", "reset-password", "unlock")
        fun bodyFor(action: String) =
            if (action == "reset-password") body("temporaryPassword" to RESET_PASSWORD, "reason" to "r") else reasonBody()

        for (action in actions) {
            act(actor.token, unknown, action, bodyFor(action)).andExpect(status().isNotFound)
            act(actor.token, "not-a-uuid", action, bodyFor(action)).andExpect(status().isBadRequest)
            act(null, target.admin.id!!, action, bodyFor(action)).andExpect(status().isUnauthorized)
        }

        assertEquals(before, adminsSnapshot())
        assertEquals(0, count("admin_sessions WHERE revoked_at IS NOT NULL"))
        assertEquals(0, auditTotal())
    }

    // ---- Task 3: last-active guard, mutual-disable race, concurrent creation, atomicity ----

    /** Runs every task on its own thread behind a start latch and returns their results in order. */
    private fun <T> race(vararg tasks: () -> T): List<T> {
        val pool = Executors.newFixedThreadPool(tasks.size)
        try {
            val ready = CountDownLatch(tasks.size)
            val start = CountDownLatch(1)
            val futures = tasks.map { task ->
                pool.submit(Callable {
                    ready.countDown()
                    start.await()
                    task()
                })
            }
            assertTrue(ready.await(30, TimeUnit.SECONDS))
            start.countDown()
            return futures.map { it.get(120, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun principalOf(admin: Admin) =
        AdminPrincipal(admin.id!!, admin.email, UUID.randomUUID())

    private fun enabledCount(): Int = count("admins WHERE enabled = true")

    @Test
    fun `the last active admin cannot be disabled even by an actor that is already disabled`() {
        val actor = support.createAdmin(email = "a@example.com", enabled = false)
        val onlyActive = support.createAdmin(email = "b@example.com")
        val before = adminsSnapshot()

        val ex = assertThrows(AdminConflictException::class.java) {
            accountService.disable(principalOf(actor), onlyActive.id!!, "cleanup", AdminRequestMeta.SYSTEM)
        }

        assertEquals("LAST_ACTIVE_ADMIN", ex.code)
        assertEquals(before, adminsSnapshot())
        assertEquals(0, auditTotal())
    }

    @Test
    fun `an actor disabled in flight cannot keep disabling other admins`() {
        val actor = support.createAdmin(email = "a@example.com", enabled = false)
        support.createAdmin(email = "b@example.com")
        val victim = support.createAdmin(email = "c@example.com")
        val session = support.createSession(victim)
        val before = adminsSnapshot()

        assertThrows(AdminAuthException::class.java) {
            accountService.disable(principalOf(actor), victim.id!!, "cleanup", AdminRequestMeta.SYSTEM)
        }

        assertEquals(before, adminsSnapshot())
        assertEquals(0, auditTotal())
        assertEquals(0, count("admin_sessions WHERE revoked_at IS NOT NULL AND id = '${session.id}'"))
    }

    @Test
    fun `two admins disabling each other at once end with exactly one active admin and one success`() {
        repeat(20) { round ->
            cleanDatabase()
            support.resetClock()
            val a = support.authenticated("a@example.com")
            val b = support.authenticated("b@example.com")

            val results = race(
                { act(a.token, b.admin.id!!, "disable", reasonBody("round $round")).andReturn().response },
                { act(b.token, a.admin.id!!, "disable", reasonBody("round $round")).andReturn().response }
            )

            val statuses = results.map { it.status }
            assertEquals(1, statuses.count { it == 200 }, "round $round statuses=$statuses")
            // The loser is refused as the last active admin (409) or, when the winner committed before the loser's
            // filter check ran, as a disabled admin with a revoked session (401, D-05). Never a second success.
            val loser = results.first { it.status != 200 }
            assertTrue(loser.status == 409 || loser.status == 401, "round $round statuses=$statuses")
            if (loser.status == 409) {
                assertEquals("LAST_ACTIVE_ADMIN", objectMapper.readTree(loser.contentAsString)["code"].asText())
            }
            assertEquals(1, enabledCount(), "round $round")
            assertEquals(1, auditCount("ADMIN_DISABLED"), "round $round")
            val survivorToken = if (results[0].status == 200) a.token else b.token
            assertEquals(200, listStatus(survivorToken), "round $round")
        }
    }

    @Test
    fun `concurrent creation of the same email in different letter case yields one admin and one audit row`() {
        repeat(5) { round ->
            cleanDatabase()
            support.resetClock()
            val acting = support.authenticated("acting@example.com")

            val results = race(
                {
                    createAdmin(
                        acting.token,
                        body("email" to "dup@example.com", "temporaryPassword" to TEMP_PASSWORD, "reason" to "one")
                    ).andReturn().response
                },
                {
                    createAdmin(
                        acting.token,
                        body("email" to "DUP@Example.COM", "temporaryPassword" to TEMP_PASSWORD, "reason" to "two")
                    ).andReturn().response
                }
            )

            assertEquals(listOf(201, 409), results.map { it.status }.sorted(), "round $round")
            val conflict = results.first { it.status == 409 }
            assertEquals("ADMIN_EMAIL_EXISTS", objectMapper.readTree(conflict.contentAsString)["code"].asText())
            assertEquals(1, count("admins WHERE email = 'dup@example.com'"), "round $round")
            assertEquals(2, count("admins"), "round $round")
            assertEquals(1, auditCount("ADMIN_CREATED"), "round $round")
        }
    }

    @Test
    fun `with three admins a crossed disable never strands the deployment and audit rows match the successes`() {
        repeat(10) { round ->
            cleanDatabase()
            support.resetClock()
            val a = support.authenticated("a@example.com")
            val b = support.authenticated("b@example.com")
            val c = support.authenticated("c@example.com")

            val results = race(
                { act(a.token, b.admin.id!!, "disable", reasonBody("round $round")).andReturn().response },
                { act(c.token, a.admin.id!!, "disable", reasonBody("round $round")).andReturn().response }
            )

            val statuses = results.map { it.status }
            assertTrue(statuses.all { it == 200 || it == 401 || it == 409 }, "round $round statuses=$statuses")
            assertTrue(enabledCount() >= 1, "round $round")
            assertEquals(statuses.count { it == 200 }, auditCount("ADMIN_DISABLED"), "round $round")
            assertEquals(3 - statuses.count { it == 200 }, enabledCount(), "round $round")
        }
    }

    @Test
    fun `a disable of an unknown target changes nothing and the flag change rolls back when the audit insert fails`() {
        val actor = support.createAdmin(email = "a@example.com")
        val target = support.createAdmin(email = "b@example.com", enabled = false)
        val session = support.createSession(support.createAdmin(email = "c@example.com"))
        val before = adminsSnapshot()

        assertThrows(ResourceNotFoundException::class.java) {
            accountService.disable(principalOf(actor), UUID.randomUUID(), "nobody", AdminRequestMeta.SYSTEM)
        }
        assertEquals(before, adminsSnapshot())
        assertEquals(0, auditTotal())
        assertEquals(0, count("admin_sessions WHERE revoked_at IS NOT NULL AND id = '${session.id}'"))

        // The default test schema is built by Hibernate and lacks the V26 foreign key from audit rows to admins, so add
        // it for this test: a principal with no admins row then makes the audit insert fail after the flag change.
        jdbcTemplate.execute(
            "ALTER TABLE admin_audit_log ADD CONSTRAINT fk_test_audit_actor FOREIGN KEY (actor_admin_id) REFERENCES admins(id)"
        )
        try {
            val ghost = AdminPrincipal(UUID.randomUUID(), "ghost@example.com", UUID.randomUUID())
            assertThrows(DataIntegrityViolationException::class.java) {
                accountService.enable(ghost, target.id!!, "should roll back", AdminRequestMeta.SYSTEM)
            }
            assertEquals(false, adminRow("b@example.com")["enabled"])
            assertEquals(before, adminsSnapshot())
            assertEquals(0, auditTotal())
        } finally {
            jdbcTemplate.execute("ALTER TABLE admin_audit_log DROP CONSTRAINT IF EXISTS fk_test_audit_actor")
        }
    }

    private companion object {
        const val TEMP_PASSWORD = "Temp-Pass-Phrase-12"
        const val RESET_PASSWORD = "Another-Temp-Pass-9"
    }
}
