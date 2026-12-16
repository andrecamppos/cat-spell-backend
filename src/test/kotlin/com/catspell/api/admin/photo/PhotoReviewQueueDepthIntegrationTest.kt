package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.common.scheduling.PhotoReviewQueueDepthJob
import com.catspell.api.moderation.admin.ModerationNoticeTestConfig
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.triage.ReportTriageTestSupport
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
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
import java.util.UUID

/**
 * ADM-02 / D-11 to D-13: the cached `photo.review.queue.depth` gauge. Photos come from the real upload and confirm flow or
 * are seeded directly; the job's [PhotoReviewQueueDepthJob.refreshOnce] is driven explicitly because the test profile
 * stops the background refresh. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class PhotoReviewQueueDepthIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var job: PhotoReviewQueueDepthJob
    @Autowired lateinit var meterRegistry: MeterRegistry

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var triage: ReportTriageTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        triage = ReportTriageTestSupport(jdbcTemplate)
        acting = support.authenticated("depth-ops@example.com")
    }

    // ---- helpers ----

    private fun depth(type: String, reported: Boolean): Double =
        meterRegistry.get(PhotoReviewQueueDepthJob.METRIC_NAME).tag("type", type).tag("reported", reported.toString()).gauge().value()

    @Test
    fun `tracer - an admin reads the cached depth of a reported cat photo after one refresh`() {
        // Start from a known zero: the job and its gauges live in the shared context, the tables are truncated per test.
        job.refreshOnce()

        val user = users.setupUser("depth-a@example.com", "DepthA", "FEMALE", "DepthCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val catPhoto = fixtures.latestCatPhoto(catId)
        triage.seedReport(reportedId = user.id, photoType = "CAT", photoId = catPhoto.id)

        // Cached, not live (D-12): the new rows are invisible until the next refresh.
        for (type in listOf("user", "cat")) for (reported in listOf(true, false)) {
            assertEquals(0.0, depth(type, reported), "$type/$reported before refresh")
        }

        job.refreshOnce()

        assertEquals(1.0, depth("user", reported = false))
        assertEquals(1.0, depth("cat", reported = true))
        assertEquals(0.0, depth("user", reported = true))
        assertEquals(0.0, depth("cat", reported = false))

        mockMvc.perform(
            get("/actuator/metrics/${PhotoReviewQueueDepthJob.METRIC_NAME}?tag=type:cat&tag=reported:true")
                .header("Authorization", support.bearer(acting.token))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.measurements[0].value").value(1.0))

        mockMvc.perform(get("/actuator/metrics/${PhotoReviewQueueDepthJob.METRIC_NAME}?tag=type:cat&tag=reported:true"))
            .andExpect(status().isUnauthorized)
    }
}
