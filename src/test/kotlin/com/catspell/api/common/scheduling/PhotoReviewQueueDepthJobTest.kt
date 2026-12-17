package com.catspell.api.common.scheduling

import com.catspell.api.admin.photo.PhotoReviewDepth
import com.catspell.api.admin.photo.PhotoReviewQueueQueryService
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** ADM-02 / D-12: caching, failure and gauge shape of [PhotoReviewQueueDepthJob], without a Spring context. */
class PhotoReviewQueueDepthJobTest {

    private lateinit var queryService: PhotoReviewQueueQueryService
    private lateinit var registry: MeterRegistry
    private lateinit var job: PhotoReviewQueueDepthJob

    @BeforeEach
    fun setUp() {
        queryService = mockk()
        registry = SimpleMeterRegistry()
        job = PhotoReviewQueueDepthJob(queryService, registry)
    }

    private fun value(type: String, reported: Boolean): Double =
        registry.get("photo.review.queue.depth").tag("type", type).tag("reported", reported.toString()).gauge().value()

    private fun values(): List<Double> =
        listOf(value("user", true), value("user", false), value("cat", true), value("cat", false))

    @Test
    fun `construction registers four gauges with only the type and reported tags, all reading zero`() {
        val meters = registry.find("photo.review.queue.depth").meters()

        assertEquals(4, meters.size)
        meters.forEach { assertEquals(setOf("type", "reported"), it.id.tags.map { tag -> tag.key }.toSet()) }
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), values())
    }

    @Test
    fun `refreshOnce sets each gauge from the matching field`() {
        every { queryService.depthCounts() } returns PhotoReviewDepth(userReported = 3, userUnreported = 1, catReported = 2, catUnreported = 0)

        job.refreshOnce()

        assertEquals(3.0, value("user", true))
        assertEquals(1.0, value("user", false))
        assertEquals(2.0, value("cat", true))
        assertEquals(0.0, value("cat", false))
    }

    @Test
    fun `a later refresh with all zeros brings every gauge back to zero`() {
        every { queryService.depthCounts() } returns PhotoReviewDepth(3, 1, 2, 4)
        job.refreshOnce()
        every { queryService.depthCounts() } returns PhotoReviewDepth(0, 0, 0, 0)

        job.refreshOnce()

        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), values())
    }

    @Test
    fun `a failing refresh keeps the previous values, refresh never throws and refreshOnce propagates`() {
        every { queryService.depthCounts() } returns PhotoReviewDepth(5, 6, 7, 8)
        job.refreshOnce()
        every { queryService.depthCounts() } throws IllegalStateException("database is down")

        job.refresh()

        assertEquals(listOf(5.0, 6.0, 7.0, 8.0), values())
        assertThrows(IllegalStateException::class.java) { job.refreshOnce() }
        assertEquals(listOf(5.0, 6.0, 7.0, 8.0), values())
    }

    @Test
    fun `the query runs once per refresh and never when a gauge is read`() {
        every { queryService.depthCounts() } returns PhotoReviewDepth(1, 2, 3, 4)

        repeat(10) { values() }
        verify(exactly = 0) { queryService.depthCounts() }

        job.refreshOnce()
        repeat(10) { values() }
        verify(exactly = 1) { queryService.depthCounts() }

        job.refresh()
        verify(exactly = 2) { queryService.depthCounts() }
    }
}
