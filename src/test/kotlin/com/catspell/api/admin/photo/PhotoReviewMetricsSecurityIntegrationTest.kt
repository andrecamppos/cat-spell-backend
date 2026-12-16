package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.hamcrest.Matchers.hasItem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.atomic.AtomicLong

/**
 * ADM-02 / D-13: the `metrics` actuator endpoint is published over HTTP but reachable only through the operator
 * (admin JWT) chain. Doubles as the Wave 0 spike that settles research assumption A2: a [MeterRegistry] bean exists in
 * a `@SpringBootTest` and `/actuator/metrics` is served through MockMvc once `metrics` is exposed.
 *
 * The probe gauge's observed object lives in the companion object: JUnit builds a new instance per test method and
 * Micrometer holds a gauge's observed object only weakly, so an instance field would be collected.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class PhotoReviewMetricsSecurityIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var registry: MeterRegistry
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client

    @BeforeEach
    fun setUp() {
        support.resetClock()
        // Idempotent: registering the same id again returns the existing gauge.
        Gauge.builder(PROBE_NAME, PROBE) { it.get().toDouble() }.register(registry)
    }

    @Test
    fun `an admin access token reads one registered meter through the metrics endpoint`() {
        val token = support.authenticated("metrics-admin@example.com").token

        mockMvc.perform(get("/actuator/metrics/$PROBE_NAME").header("Authorization", support.bearer(token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value(PROBE_NAME))
            .andExpect(jsonPath("$.measurements[0].statistic").value("VALUE"))
            .andExpect(jsonPath("$.measurements[0].value").value(7.0))
    }

    private val protectedPaths = listOf("/actuator/metrics/$PROBE_NAME", "/actuator/metrics")

    @Test
    fun `an anonymous caller gets 401 on both metrics paths`() {
        protectedPaths.forEach { path ->
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized)
        }
    }

    @Test
    fun `an app-user JWT gets 401 on both metrics paths`() {
        val user = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate).registerVerifiedUser("metrics-user@example.com")

        protectedPaths.forEach { path ->
            mockMvc.perform(get(path).header("Authorization", "Bearer ${user.token}"))
                .andExpect(status().isUnauthorized)
        }
    }

    @Test
    fun `a garbage bearer string gets 401 and not a server error`() {
        protectedPaths.forEach { path ->
            mockMvc.perform(get(path).header("Authorization", "Bearer not-a-token"))
                .andExpect(status().isUnauthorized)
        }
    }

    @Test
    fun `the access token of an admin with a revoked session gets 401`() {
        val seed = support.authenticated("metrics-revoked@example.com")
        jdbcTemplate.update("UPDATE admin_sessions SET revoked_at = NOW() WHERE id = ?", seed.session.id)

        protectedPaths.forEach { path ->
            mockMvc.perform(get(path).header("Authorization", support.bearer(seed.token)))
                .andExpect(status().isUnauthorized)
        }
    }

    @Test
    fun `an admin lists the registered meter names`() {
        val token = support.authenticated("metrics-lister@example.com").token

        mockMvc.perform(get("/actuator/metrics").header("Authorization", support.bearer(token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.names").value(hasItem(PROBE_NAME)))
    }

    @Test
    fun `the env endpoint is not served even with an admin token`() {
        val token = support.authenticated("metrics-env@example.com").token

        mockMvc.perform(get("/actuator/env").header("Authorization", support.bearer(token)))
            .andExpect(status().is4xxClientError)
    }

    @Test
    fun `health stays public and info stays refused for anonymous callers`() {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("UP"))
        mockMvc.perform(get("/actuator/info"))
            .andExpect(status().isUnauthorized)
    }

    private companion object {
        const val PROBE_NAME = "access.probe"
        val PROBE = AtomicLong(7)
    }
}
