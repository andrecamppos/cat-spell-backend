package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.common.security.JwtAuthenticationFilter
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Access-token half of SANC-02/SANC-03: a still-valid access token stops working on every user route the moment the
 * account is sanctioned, and works again after a lift or expiry because access tokens are never revoked. Not
 * @Transactional on purpose: gate eviction runs AFTER_COMMIT.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionAccessTokenIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUp() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    private fun body(result: MvcResult): JsonNode = objectMapper.readTree(result.response.contentAsString)

    private fun call(method: HttpMethod, path: String, token: String?): MvcResult {
        val builder = request(method, path).contentType(MediaType.APPLICATION_JSON).content("{}")
        if (token != null) builder.header("Authorization", "Bearer $token")
        return mockMvc.perform(builder).andReturn()
    }

    private fun me(token: String): MvcResult = call(HttpMethod.GET, "/api/auth/me", token)

    @Test
    fun `a token issued before the sanction is refused immediately after while a control token stays valid`() {
        val user = support.registerVerifiedUser("tok-susp@example.com")
        val control = support.registerVerifiedUser("tok-control@example.com")
        assertEquals(200, me(user.token).response.status)

        actions.suspend(user.id)

        val refused = me(user.token)
        assertEquals(403, refused.response.status)
        assertTrue(refused.response.contentType!!.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE))
        assertEquals("ACCOUNT_SUSPENDED", body(refused)["code"].asText())
        assertEquals(200, me(control.token).response.status)
    }

    @Test
    fun `the 403 holds across controllers including the device unregister call`() {
        val user = support.registerVerifiedUser("tok-sample@example.com")
        actions.suspend(user.id)

        val routes = listOf(
            HttpMethod.GET to "/api/auth/me",
            HttpMethod.GET to "/api/profile",
            HttpMethod.GET to "/api/discovery/feed",
            HttpMethod.GET to "/api/matches",
            HttpMethod.GET to "/api/conversations",
            HttpMethod.POST to "/api/blocks/${UUID.randomUUID()}",
            HttpMethod.POST to "/api/reports",
            HttpMethod.POST to "/api/devices",
            HttpMethod.DELETE to "/api/devices/some-device-id",
            HttpMethod.POST to "/api/auth/change-password"
        )
        for ((method, path) in routes) {
            val result = call(method, path, user.token)
            assertEquals(403, result.response.status, "$method $path")
            assertEquals("ACCOUNT_SUSPENDED", body(result)["code"].asText(), "$method $path")
        }
    }

    @Test
    fun `a ban answers ACCOUNT_BANNED with no suspendedUntil key`() {
        val user = support.registerVerifiedUser("tok-ban@example.com")
        actions.ban(user.id, SanctionReasonCode.FAKE_PROFILE)

        val json = body(me(user.token))
        assertEquals("ACCOUNT_BANNED", json["code"].asText())
        assertEquals("FAKE_PROFILE", json["reasonCode"].asText())
        assertFalse(json.has("suspendedUntil"))
    }

    @Test
    fun `the filter body and the login body carry the same values for the same sanctioned user`() {
        val user = support.registerVerifiedUser("tok-parity@example.com")
        actions.suspend(user.id, Duration.ofHours(3), SanctionReasonCode.SPAM)

        val fromFilter = body(me(user.token))
        val fromLogin = body(support.login(user.email))
        val keys = listOf("title", "status", "detail", "code", "reasonCode", "suspendedUntil")

        assertEquals(keys.filter { fromLogin.has(it) }, keys.filter { fromFilter.has(it) })
        assertEquals(keys, keys.filter { fromFilter.has(it) })
        for (key in keys) {
            assertEquals(fromLogin[key].asText(), fromFilter[key].asText(), key)
        }
        // Nothing beyond the documented keys, so no free-text reason or reporter data can ride along.
        assertEquals(keys.toSet(), fromFilter.propertyNames().toSet())
        // Spring's ProblemDetail adds only its own standard members (type, instance) on the controller path.
        assertEquals(keys.toSet(), fromLogin.propertyNames().toSet() - setOf("type", "instance"))
    }

    @Test
    fun `the same access token works again after a lift and after expiry`() {
        val banned = support.registerVerifiedUser("tok-lift@example.com")
        actions.ban(banned.id)
        assertEquals(403, me(banned.token).response.status)
        actions.lift(banned.id)
        assertEquals(200, me(banned.token).response.status)

        val suspended = support.registerVerifiedUser("tok-expire@example.com")
        actions.suspend(suspended.id)
        assertEquals(403, me(suspended.token).response.status)
        actions.expire(suspended.id)
        assertEquals(200, me(suspended.token).response.status)
    }

    @Test
    fun `garbage and missing credentials still answer the existing 401 bodies`() {
        val garbage = call(HttpMethod.GET, "/api/auth/me", "not-a-jwt")
        assertEquals(401, garbage.response.status)
        assertEquals("Invalid or expired token", body(garbage)["detail"].asText())

        val missing = mockMvc.perform(get("/api/auth/me")).andReturn()
        assertEquals(401, missing.response.status)
        assertEquals("Authentication required", body(missing)["detail"].asText())
    }

    @Test
    fun `the sanction exempt path list is empty so adding an exemption is a conscious change`() {
        assertTrue(JwtAuthenticationFilter.SANCTION_EXEMPT_PATH_PREFIXES.isEmpty())
    }
}
