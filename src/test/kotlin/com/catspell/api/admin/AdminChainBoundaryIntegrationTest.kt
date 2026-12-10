package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.security.AdminChallengePurpose
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.common.security.JwtService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

/**
 * ADM-01 / ADM-09 / D-05: the order-1 admin chain, its inline JWT filter and the fail-closed user chain, exercised
 * through the real filter chain with MockMvc.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class AdminChainBoundaryIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var adminJwtService: AdminJwtService
    @Autowired lateinit var userJwtService: JwtService

    @BeforeEach
    fun resetTestClock() = support.resetClock()

    private val unknownRoute = "/api/admin/does-not-exist"

    @Test
    fun `live admin token on an unknown admin route is authenticated and gets 404`() {
        val seed = support.authenticated()
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(seed.token)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `missing garbage app-user and challenge credentials all get 401 on an admin route`() {
        val seed = support.authenticated()
        val userToken = userJwtService.generateAccessToken(UUID.randomUUID(), "user@example.com")
        val challenge = adminJwtService.issueChallenge(requireNotNull(seed.admin.id), AdminChallengePurpose.TOTP)

        mockMvc.perform(get(unknownRoute)).andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token"))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(userToken)))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(get(unknownRoute).header(HttpHeaders.AUTHORIZATION, support.bearer(challenge)))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `admin token on an authenticated user route gets 401`() {
        val seed = support.authenticated()
        mockMvc.perform(get("/api/profile").header(HttpHeaders.AUTHORIZATION, support.bearer(seed.token)))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `legacy shared-secret header alone gets 401 on an admin route`() {
        mockMvc.perform(get(unknownRoute).header("X-Admin-Token", "legacy-secret-value"))
            .andExpect(status().isUnauthorized)
    }
}
