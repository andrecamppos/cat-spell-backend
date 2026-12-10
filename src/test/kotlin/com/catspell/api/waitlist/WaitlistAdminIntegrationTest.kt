package com.catspell.api.waitlist

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val ADMIN_WAITLIST_URL = "/api/admin/waitlist"
private const val LEGACY_TOKEN_HEADER = "X-Admin-Token"
private const val UNMAPPED_ADMIN_URL = "/api/admin/does-not-exist"
private const val GARBAGE_BEARER = "Bearer garbage"

/** A 34-character value in the shape of the retired shared secret. Its value is irrelevant: it must open nothing. */
private val LEGACY_TOKEN_VALUE = "a".repeat(34)

/**
 * Proves the operator waitlist list (WAIT-04, D-09, ADM-11) on the admin JWT chain: confirmed-only default ordered
 * by confirmed_at, case-insensitive status filter, bounded limit, no token material in the response, authentication
 * running before any parameter validation, and enumeration safety of unknown operator routes.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class WaitlistAdminIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var adminTestSupport: AdminTestSupport

    private val confirmedEarly = UUID.randomUUID()
    private val confirmedLate = UUID.randomUUID()
    private val pending = UUID.randomUUID()
    private val invited = UUID.randomUUID()

    private lateinit var bearer: String

    private fun seed(id: UUID, email: String, status: String, confirmedAt: Instant?, invitedAt: Instant?, createdAt: Instant) {
        jdbcTemplate.update(
            """
            INSERT INTO waitlist_entries (id, email, normalized_email, status, confirm_token_hash, confirm_token_expires_at,
                                          confirmed_at, invited_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            id,
            email,
            email.lowercase(),
            status,
            "hash-$id".take(64),
            Timestamp.from(createdAt.plus(7, ChronoUnit.DAYS)),
            confirmedAt?.let { Timestamp.from(it) },
            invitedAt?.let { Timestamp.from(it) },
            Timestamp.from(createdAt),
            Timestamp.from(createdAt)
        )
    }

    @BeforeEach
    fun seedEntries() {
        adminTestSupport.resetClock()
        bearer = adminTestSupport.bearer(adminTestSupport.authenticated().token)

        val base = Instant.now().minus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        // Insert the later confirmation first so ordering is proven by confirmed_at, not by insertion order.
        seed(confirmedLate, "late@example.com", "CONFIRMED", base.plus(2, ChronoUnit.DAYS), null, base)
        seed(confirmedEarly, "early@example.com", "CONFIRMED", base.plus(1, ChronoUnit.DAYS), null, base.plus(1, ChronoUnit.HOURS))
        seed(pending, "pending@example.com", "PENDING", null, null, base)
        seed(invited, "invited@example.com", "INVITED", base.plus(1, ChronoUnit.DAYS), base.plus(3, ChronoUnit.DAYS), base)
    }

    @Test
    fun `admin token with no params lists only confirmed entries ordered by confirmedAt without token material`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].id").value(confirmedEarly.toString()))
            .andExpect(jsonPath("$[0].email").value("early@example.com"))
            .andExpect(jsonPath("$[0].status").value("CONFIRMED"))
            .andExpect(jsonPath("$[0].createdAt").exists())
            .andExpect(jsonPath("$[0].confirmedAt").exists())
            .andExpect(jsonPath("$[1].id").value(confirmedLate.toString()))
            .andExpect(jsonPath("$[0].confirmTokenHash").doesNotExist())
            .andExpect(jsonPath("$[0].confirmTokenExpiresAt").doesNotExist())
            .andExpect(jsonPath("$[0].normalizedEmail").doesNotExist())
    }

    @Test
    fun `status filter is case-insensitive`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("status", "CONFIRMED").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].id").value(confirmedEarly.toString()))
            .andExpect(jsonPath("$[1].id").value(confirmedLate.toString()))
    }

    @Test
    fun `status pending lists only pending entries`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("status", "pending").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(pending.toString()))
            .andExpect(jsonPath("$[0].status").value("PENDING"))
    }

    @Test
    fun `status invited lists only invited entries with invitedAt`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("status", "invited").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(invited.toString()))
            .andExpect(jsonPath("$[0].invitedAt").exists())
    }

    @Test
    fun `unknown status returns 400`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("status", "bogus").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.title").value("Bad Request"))
    }

    @Test
    fun `limit 1 returns only the earliest confirmation`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("limit", "1").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(confirmedEarly.toString()))
    }

    @Test
    fun `limit 0 returns 400`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("limit", "0").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `limit 501 returns 400`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("limit", "501").header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `missing credentials return the generic 401`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$[0]").doesNotExist())
    }

    @Test
    fun `garbage bearer returns the generic 401`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).header(HttpHeaders.AUTHORIZATION, GARBAGE_BEARER))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
    }

    @Test
    fun `garbage bearer with an invalid status is 401 not 400`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("status", "bogus").header(HttpHeaders.AUTHORIZATION, GARBAGE_BEARER))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
    }

    @Test
    fun `the retired shared-secret header alone is 401 on the list route`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).header(LEGACY_TOKEN_HEADER, LEGACY_TOKEN_VALUE))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$[0]").doesNotExist())
    }

    @Test
    fun `an unmapped admin path without a token is 401 not 404`() {
        // D-11 / WR-08: the admin chain authenticates every /api/admin path, including routes that don't exist.
        mockMvc.perform(get(UNMAPPED_ADMIN_URL))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$.detail").value("Authentication required"))
    }

    @Test
    fun `an unmapped admin path with an admin token reaches MVC and is 404`() {
        mockMvc.perform(get(UNMAPPED_ADMIN_URL).header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `an unknown operator route and an existing one are indistinguishable without a token`() {
        // Enumeration safety on the admin chain: authentication answers before routing, so an anonymous caller
        // cannot tell which operator routes exist from the status or the body.
        val unknown = mockMvc.perform(get(UNMAPPED_ADMIN_URL)).andReturn().response
        val existing = mockMvc.perform(get(ADMIN_WAITLIST_URL)).andReturn().response

        assertEquals(401, unknown.status)
        assertEquals(unknown.status, existing.status)
        assertEquals(unknown.contentType, existing.contentType)
        assertEquals(unknown.contentAsString, existing.contentAsString)
    }

    @Test
    fun `a malformed limit without a token is 401 not 400`() {
        // IN-09: authentication answers before MVC argument conversion can answer 400.
        mockMvc.perform(get(ADMIN_WAITLIST_URL).param("limit", "abc"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$.detail").value("Authentication required"))
    }
}

/**
 * Proves the retired shared-secret header opens nothing (T-17-18, T-19-23). There is no configuration switch left:
 * a request carrying only the legacy header, whatever its value, gets the generic 401 on the list route and on any
 * other operator path, so no waitlist email is ever exposed to it.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WaitlistAdminDenyByDefaultIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc

    @Test
    fun `list is 401 with only a plausible legacy header`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL).header(LEGACY_TOKEN_HEADER, LEGACY_TOKEN_VALUE))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
    }

    @Test
    fun `list is 401 when no header is sent`() {
        mockMvc.perform(get(ADMIN_WAITLIST_URL))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
    }

    @Test
    fun `any admin path is 401 whatever legacy header is sent`() {
        mockMvc.perform(get("/api/admin/anything").header(LEGACY_TOKEN_HEADER, LEGACY_TOKEN_VALUE))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$.detail").value("Authentication required"))
    }
}
