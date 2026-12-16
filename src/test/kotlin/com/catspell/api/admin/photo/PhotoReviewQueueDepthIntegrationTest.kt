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
import org.hamcrest.Matchers.hasItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.io.File
import java.time.Instant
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

    private val base: Instant = Instant.parse("2030-03-01T00:00:00Z")

    private val metricPath = "/actuator/metrics/${PhotoReviewQueueDepthJob.METRIC_NAME}"

    /** One seeded queue candidate. */
    private data class Queued(val type: String, val id: UUID)

    /** The four expected series values. */
    private data class Depth(val userReported: Long, val userUnreported: Long, val catReported: Long, val catUnreported: Long)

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

    private fun gauges(): Depth = Depth(
        depth("user", true).toLong(), depth("user", false).toLong(), depth("cat", true).toLong(), depth("cat", false).toLong()
    )

    /** Marks every existing photo row APPROVED, so the queue holds exactly the rows a test seeds afterwards. */
    private fun approveAll() {
        jdbcTemplate.update("UPDATE user_photos SET review_status = 'APPROVED'")
        jdbcTemplate.update("UPDATE cat_photos SET review_status = 'APPROVED'")
    }

    private fun at(seconds: Long): Instant = base.plusSeconds(seconds)

    private fun queuedUserPhoto(
        createdAt: Instant = at(0),
        status: String = "ACTIVE",
        reviewStatus: String = "PENDING_REVIEW"
    ): UUID = fixtures.seedUserPhoto(triage.seedUser("owner"), status = status, reviewStatus = reviewStatus, createdAt = createdAt).id

    private fun queuedCatPhoto(
        catId: UUID,
        createdAt: Instant = at(0),
        status: String = "ACTIVE",
        reviewStatus: String = "PENDING_REVIEW"
    ): UUID = fixtures.seedCatPhoto(catId, status = status, reviewStatus = reviewStatus, createdAt = createdAt).id

    /** Seeds a photo report in any state; IN_REVIEW and RESOLVED carry the columns the table CHECK requires. */
    private fun reportOn(type: String, photoId: UUID, status: String = "OPEN") {
        val owner = triage.seedUser("reported")
        val reporter = triage.seedUser("reporter")
        val adminId = acting.admin.id
        when (status) {
            "OPEN" -> triage.seedReport(owner, reporterId = reporter, photoType = type, photoId = photoId)
            "IN_REVIEW" -> triage.seedReport(
                owner, reporterId = reporter, status = status, claimedByAdminId = adminId, claimedAt = at(0),
                photoType = type, photoId = photoId
            )
            else -> triage.seedReport(
                owner, reporterId = reporter, status = status, claimedByAdminId = adminId, claimedAt = at(0),
                resolvedByAdminId = adminId, resolvedAt = at(10), outcome = "NO_ACTION", resolutionReason = "seeded",
                photoType = type, photoId = photoId
            )
        }
    }

    /** A cat owned by a real user (its own upload photos are approved away by [approveAll]). */
    private fun catId(email: String, name: String): UUID {
        val user = users.setupUser(email, "Owner$name", "FEMALE", name)
        return UUID.fromString(requireNotNull(user.catId))
    }

    /**
     * Seeds the matrix: 3 unreported user photos (one of them with only a RESOLVED report), 1 reported user photo, 2 reported
     * cat photos (one with an OPEN and an IN_REVIEW report), no unreported cat photo, plus three photos that are not queued.
     * Returns the queued photos.
     */
    private fun seedMatrix(): List<Queued> {
        val catId = catId("depth-matrix@example.com", "MatrixCat")
        approveAll()
        val queued = mutableListOf<Queued>()

        repeat(2) { queued += Queued("user", queuedUserPhoto(at(it.toLong()))) }
        val resolvedOnly = queuedUserPhoto(at(2)).also { queued += Queued("user", it) }
        reportOn("USER", resolvedOnly, "RESOLVED")

        val reportedUser = queuedUserPhoto(at(3)).also { queued += Queued("user", it) }
        reportOn("USER", reportedUser)

        val doubleReported = queuedCatPhoto(catId, at(4)).also { queued += Queued("cat", it) }
        reportOn("CAT", doubleReported, "OPEN")
        reportOn("CAT", doubleReported, "IN_REVIEW")
        val singleReported = queuedCatPhoto(catId, at(5)).also { queued += Queued("cat", it) }
        reportOn("CAT", singleReported)

        // Not queued: wrong status or already reviewed, even when reported.
        reportOn("USER", queuedUserPhoto(at(6), status = "REMOVED"))
        queuedUserPhoto(at(7), status = "PENDING")
        queuedCatPhoto(catId, at(8), reviewStatus = "APPROVED")
        return queued
    }

    private val matrixExpected = Depth(userReported = 1, userUnreported = 3, catReported = 2, catUnreported = 0)

    private fun queueSize(): Int {
        val result = mockMvc.perform(
            get("/api/admin/photos/review-queue").param("limit", "200").header("Authorization", support.bearer(acting.token))
        ).andExpect(status().isOk)
        return objectMapper.readTree(result.andReturn().response.contentAsString)["items"].size()
    }

    private fun approve(item: Queued) {
        mockMvc.perform(
            post("/api/admin/photos/${item.type}/${item.id}/approve").header("Authorization", support.bearer(acting.token))
        ).andExpect(status().isOk)
    }

    // ---- tracer ----

    @Test
    fun `tracer - an admin reads the cached depth of a reported cat photo after one refresh`() {
        // Start from a known zero: the job and its gauges live in the shared context, the tables are truncated per test.
        job.refreshOnce()

        val user = users.setupUser("depth-a@example.com", "DepthA", "FEMALE", "DepthCat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val catPhoto = fixtures.latestCatPhoto(catId)
        triage.seedReport(reportedId = user.id, photoType = "CAT", photoId = catPhoto.id)

        // Cached, not live (D-12): the new rows are invisible until the next refresh.
        assertEquals(Depth(0, 0, 0, 0), gauges(), "before refresh")

        job.refreshOnce()

        assertEquals(Depth(userReported = 0, userUnreported = 1, catReported = 1, catUnreported = 0), gauges())

        mockMvc.perform(get("$metricPath?tag=type:cat&tag=reported:true").header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.measurements[0].value").value(1.0))

        mockMvc.perform(get("$metricPath?tag=type:cat&tag=reported:true")).andExpect(status().isUnauthorized)
    }

    // ---- matrix and zero fill ----

    @Test
    fun `every type and reported combination matches the queue, an empty combination reads 0 and counts sum to the queue size`() {
        job.refreshOnce()
        seedMatrix()
        job.refreshOnce()

        assertEquals(matrixExpected, gauges())
        assertEquals(0.0, depth("cat", reported = false), "the empty combination is exactly zero, not absent or NaN")
        assertEquals(queueSize().toLong(), gauges().let { it.userReported + it.userUnreported + it.catReported + it.catUnreported })
        assertEquals(6, queueSize())
    }

    // ---- drained queue ----

    @Test
    fun `a drained queue reads 0 on all four series and the meters stay registered`() {
        job.refreshOnce()
        val queued = seedMatrix()
        job.refreshOnce()
        assertEquals(matrixExpected, gauges())

        queued.forEach { approve(it) }
        job.refreshOnce()

        assertEquals(Depth(0, 0, 0, 0), gauges())
        for (type in listOf("user", "cat")) for (reported in listOf(true, false)) {
            val value = depth(type, reported)
            assertEquals(0.0, value, "$type/$reported")
            assertFalse(value.isNaN())
        }
        assertEquals(0, queueSize())
    }

    // ---- staleness (D-12) ----

    @Test
    fun `a photo that enters the queue after a refresh is not visible until the next refresh`() {
        job.refreshOnce()
        val queued = seedMatrix()
        job.refreshOnce()
        assertEquals(matrixExpected, gauges())

        // One new unreported user photo, and an extra open report that turns an unreported user photo into a reported one.
        queuedUserPhoto(at(20))
        reportOn("USER", queued.first { it.type == "user" }.id)

        assertEquals(matrixExpected, gauges(), "the gauge is cached")
        mockMvc.perform(get("$metricPath?tag=type:user&tag=reported:false").header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.measurements[0].value").value(3.0))

        job.refreshOnce()

        // user unreported: 3 + 1 new - 1 now reported = 3; user reported: 1 + 1 = 2.
        assertEquals(Depth(userReported = 2, userUnreported = 3, catReported = 2, catUnreported = 0), gauges())
        mockMvc.perform(get("$metricPath?tag=type:user&tag=reported:true").header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.measurements[0].value").value(2.0))
    }

    // ---- tag set (T-23-22) ----

    @Test
    fun `exactly four meters exist with only the type and reported tags and no other photo review meter`() {
        val meters = meterRegistry.find(PhotoReviewQueueDepthJob.METRIC_NAME).meters()

        assertEquals(4, meters.size)
        meters.forEach { meter ->
            assertEquals(setOf("type", "reported"), meter.id.tags.map { it.key }.toSet())
        }
        assertEquals(setOf("user", "cat"), meters.map { it.id.getTag("type") }.toSet())
        assertEquals(setOf("true", "false"), meters.map { it.id.getTag("reported") }.toSet())
        assertEquals(
            setOf(PhotoReviewQueueDepthJob.METRIC_NAME),
            meterRegistry.meters.map { it.id.name }.filter { it.startsWith("photo.review") }.toSet()
        )
    }

    // ---- admin-only read (D-13, T-23-20) ----

    @Test
    fun `the metric is readable by an admin only`() {
        job.refreshOnce()

        mockMvc.perform(get(metricPath).header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value(PhotoReviewQueueDepthJob.METRIC_NAME))

        mockMvc.perform(get(metricPath)).andExpect(status().isUnauthorized)

        val appUser = users.registerVerifiedUser("depth-user@example.com")
        mockMvc.perform(get(metricPath).header("Authorization", "Bearer ${appUser.token}")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/actuator/metrics").header("Authorization", "Bearer ${appUser.token}")).andExpect(status().isUnauthorized)

        mockMvc.perform(get("/actuator/metrics").header("Authorization", support.bearer(acting.token)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.names").value(hasItem(PhotoReviewQueueDepthJob.METRIC_NAME)))
    }

    // ---- build guard (D-13, T-23-24) ----

    @Test
    fun `the build file declares no metrics exporter besides the actuator starter`() {
        val lines = File("build.gradle.kts").readLines().filterNot { it.trim().startsWith("//") }.map { it.lowercase() }
        val forbidden = listOf("prometheus", "micrometer-registry", "statsd", "datadog", "influx", "newrelic", "otlp", "opentelemetry")

        assertTrue(lines.any { it.contains("spring-boot-starter-actuator") }, "the actuator starter is still declared")
        forbidden.forEach { word ->
            assertFalse(lines.any { it.contains(word) }, "build.gradle.kts must not mention '$word'")
        }
    }
}
