package com.catspell.api.invite

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

/**
 * Proves INV-02 issuance + referrer validation on the admin JWT chain (ADM-11). The admin bearer token is the sole
 * access barrier; the retired shared-secret header opens nothing.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class InviteAdminEndpointIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var adminTestSupport: AdminTestSupport

    @BeforeEach
    fun resetAdminClock() = adminTestSupport.resetClock()

    private fun inviteCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM invites", Int::class.java)!!

    private fun sha256Hex(s: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))

    private fun bearer(): String = adminTestSupport.bearer(adminTestSupport.authenticated().token)

    @Test
    fun `admin bearer issues 201 with a code stored hashed`() {
        val result = mockMvc.perform(
            post("/api/admin/invites")
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.code").isNotEmpty)
            .andReturn()

        val code = objectMapper.readTree(result.response.contentAsString)["code"].asText()
        assertEquals(1, inviteCount())
        val storedHash = jdbcTemplate.queryForObject("SELECT code_hash FROM invites", String::class.java)
        assertEquals(sha256Hex(code), storedHash, "the issued code must be stored only as its SHA-256 hash")
    }

    @Test
    fun `garbage bearer returns 401 and writes no invite`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test"}""")
        )
            .andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
    }

    @Test
    fun `missing authorization returns 401 and writes no invite`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test"}""")
        )
            .andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
    }

    @Test
    fun `the retired shared-secret header alone returns 401 and writes no invite`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .header("X-Admin-Token", "a".repeat(34))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test"}""")
        )
            .andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
    }

    @Test
    fun `unknown referrerUserId returns 400 and writes no invite`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test","referrerUserId":"${UUID.randomUUID()}"}""")
        )
            .andExpect(status().isBadRequest)

        assertEquals(0, inviteCount())
    }

    @Test
    fun `a real referrerUserId returns 201`() {
        val referrer = userRepository.save(User(email = "admin-referrer@example.com", passwordHash = "hash"))
        mockMvc.perform(
            post("/api/admin/invites")
                .header(HttpHeaders.AUTHORIZATION, bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"reason":"integration test","referrerUserId":"${referrer.id}"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.code").isNotEmpty)

        assertEquals(1, inviteCount())
    }
}

/**
 * Proves no unauthenticated variant can issue an invite. There is no configuration switch left to disable the
 * operator route: the only way in is a live admin session.
 */
@SpringBootTest
@AutoConfigureMockMvc
class InviteAdminEndpointIntegrationTestDenyByDefault : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc

    private fun inviteCount(): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM invites", Int::class.java)!!

    @Test
    fun `any post is 401 with only the retired header`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .header("X-Admin-Token", "anything")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
        )
            .andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
    }

    @Test
    fun `post with no header is 401`() {
        mockMvc.perform(
            post("/api/admin/invites")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
        )
            .andExpect(status().isUnauthorized)

        assertEquals(0, inviteCount())
    }
}
