package com.catspell.api.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.config.AdminCorsPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

private const val PANEL_ORIGIN = "https://panel.example.test"
private const val FOREIGN_ORIGIN = "https://evil.example.test"

private fun adminPreflight(origin: String) =
    options("/api/admin/anything")
        .header(HttpHeaders.ORIGIN, origin)
        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization")

/** D-15: pure construction rules of the operator CORS allowlist. */
class AdminCorsPolicyTest {

    @Test
    fun `blank origins give no configuration`() {
        assertNull(AdminCorsPolicy("").configuration)
        assertNull(AdminCorsPolicy(" , ,").configuration)
    }

    @Test
    fun `explicit origins give an exact allowlist without credentials`() {
        val configuration = AdminCorsPolicy("https://panel.example.test, https://ops.example.test").configuration
        assertNotNull(configuration)
        configuration!!
        assertEquals(listOf("https://panel.example.test", "https://ops.example.test"), configuration.allowedOrigins)
        assertEquals(listOf("GET", "POST", "PUT", "PATCH", "DELETE"), configuration.allowedMethods)
        assertEquals(listOf("Content-Type", "Authorization"), configuration.allowedHeaders)
        assertFalse(configuration.allowCredentials == true)
        assertEquals(3600L, configuration.maxAge)
    }

    @Test
    fun `wildcard origins fail startup with a fixed message`() {
        listOf("*", "https://*.example.test", "https://ok.example.test,*").forEach { raw ->
            val e = assertThrows(IllegalStateException::class.java) { AdminCorsPolicy(raw) }
            assertEquals("app.admin.allowed-origins must list explicit origins; wildcards are not allowed", e.message)
        }
    }
}

/** Configured allowlist: only the listed origin gets a grant, never credentials. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = ["app.admin.allowed-origins=$PANEL_ORIGIN"])
class AdminCorsAllowlistIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc

    @Test
    fun `preflight from the configured panel origin is granted without credentials`() {
        mockMvc.perform(adminPreflight(PANEL_ORIGIN))
            .andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, PANEL_ORIGIN))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
    }

    @Test
    fun `preflight from another origin is rejected`() {
        mockMvc.perform(adminPreflight(FOREIGN_ORIGIN))
            .andExpect(status().isForbidden)
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
    }
}

/** Default blank allowlist: deny-by-default, every preflight is rejected and no grant header is emitted. */
@SpringBootTest
@AutoConfigureMockMvc
class AdminCorsDenyByDefaultIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc

    @Test
    fun `blank allowlist rejects every preflight and emits no grant`() {
        mockMvc.perform(adminPreflight(PANEL_ORIGIN))
            .andExpect(status().isForbidden)
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
    }
}
