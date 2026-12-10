package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/**
 * ADM-08 / D-12 / D-14: the REGISTERED RateLimitFilter (not a hand-built one) throttles the operator surface as two
 * independent per-IP families: ADMIN_AUTH for everything under /api/admin/auth/ (rate-limit.admin-capacity) and
 * ADMIN_API for every other /api/admin path (rate-limit.admin-api-capacity). Admitted requests are asserted as "not
 * 429" only, because the downstream status changes as later plans land.
 *
 * Every test pins peer addresses from TEST-NET-3 (203.0.113.140 and up) that no other class uses, so cached contexts
 * sharing the JVM never share a bucket.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = [
        "rate-limit.admin-capacity=2",
        "rate-limit.admin-api-capacity=3",
        "rate-limit.trusted-proxies=127.0.0.1,::1,198.51.100.0/24"
    ]
)
class AdminRateLimitIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc

    companion object {
        private const val LOGIN_URL = "/api/admin/auth/login"
        private const val API_URL = "/api/admin/waitlist"

        private const val BOUNDARY_PEER = "203.0.113.140"
        private const val FAMILIES_PEER = "203.0.113.141"
        private const val EXHAUSTED_PEER = "203.0.113.142"
        private const val BYSTANDER_PEER = "203.0.113.143"
    }

    private fun loginFrom(remoteAddr: String): MvcResult = mockMvc.perform(
        post(LOGIN_URL)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"email":"nobody@example.com","password":"password123"}""")
            .with { request -> request.remoteAddr = remoteAddr; request }
    ).andReturn()

    private fun apiFrom(remoteAddr: String): MvcResult = mockMvc.perform(
        get(API_URL).with { request -> request.remoteAddr = remoteAddr; request }
    ).andReturn()

    @Test
    fun `admin login admits exactly the capacity and the next request is 429 problem json with a whole-second Retry-After`() {
        val first = loginFrom(BOUNDARY_PEER).response.status
        val second = loginFrom(BOUNDARY_PEER).response.status
        assertTrue(first != 429, "login 1 must consume from a fresh admin auth bucket, got $first")
        assertTrue(second != 429, "login 2 must still be admitted at capacity 2, got $second")

        val third = loginFrom(BOUNDARY_PEER).response
        assertEquals(429, third.status, "login 3 must be throttled at admin-capacity 2")
        assertTrue(
            third.contentType?.startsWith("application/problem+json") == true,
            "429 must be problem+json, got ${third.contentType}"
        )
        val retryAfter = third.getHeader("Retry-After")
        assertNotNull(retryAfter, "a 429 must carry Retry-After")
        val seconds = retryAfter!!.toLong()
        assertTrue(seconds >= 1, "Retry-After must be a whole number of seconds >= 1, got $seconds")
    }

    @Test
    fun `exhausting the admin auth family does not spend the admin API budget and the API budget has its own capacity`() {
        repeat(3) { loginFrom(FAMILIES_PEER) }
        assertEquals(429, loginFrom(FAMILIES_PEER).response.status, "the auth family must be exhausted at capacity 2")

        val admitted = (1..3).map { apiFrom(FAMILIES_PEER).response.status }
        assertTrue(admitted.none { it == 429 }, "API requests must draw from their own bucket, got $admitted")
        assertEquals(429, apiFrom(FAMILIES_PEER).response.status, "the fourth API request exhausts admin-api-capacity 3")
        assertEquals(429, loginFrom(FAMILIES_PEER).response.status, "login stays throttled; the buckets stay independent")
    }

    @Test
    fun `a second peer has a full budget in both admin families`() {
        repeat(3) { loginFrom(EXHAUSTED_PEER) }
        repeat(4) { apiFrom(EXHAUSTED_PEER) }
        assertEquals(429, loginFrom(EXHAUSTED_PEER).response.status, "the first peer is exhausted in the auth family")
        assertEquals(429, apiFrom(EXHAUSTED_PEER).response.status, "the first peer is exhausted in the API family")

        val logins = (1..2).map { loginFrom(BYSTANDER_PEER).response.status }
        val apis = (1..3).map { apiFrom(BYSTANDER_PEER).response.status }
        assertTrue(logins.none { it == 429 }, "bystander logins must not be throttled, got $logins")
        assertTrue(apis.none { it == 429 }, "bystander API requests must not be throttled, got $apis")
    }
}
