package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.event.ReportCreatedEvent
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * D-10 / D-11 / D-12 / T-22-10 / T-22-12: the guards of `POST /api/reports/photos`. A hidden pair (a block either way, or a
 * restricted owner, orchestrator resolution 4) looks like a missing photo; failing guards cost no rate-limit token; user
 * and photo reports share one allowance; events are published only for accepted reports. Every test uses fresh users
 * because the per-reporter bucket lives in the shared Spring context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@RecordApplicationEvents
class PhotoReportGuardIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var events: ApplicationEvents

    private lateinit var users: SanctionTestSupport
    private lateinit var photos: ModerationTestSupport
    private lateinit var sanctions: SanctionActions

    @BeforeEach
    fun setUp() {
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        photos = ModerationTestSupport(jdbcTemplate, s3Client)
        sanctions = SanctionActions(sanctionService, accessGate, jdbcTemplate, clock)
    }

    private fun photoReport(token: String, photoType: String, photoId: UUID): ResultActions =
        mockMvc.perform(
            post("/api/reports/photos").header("Authorization", "Bearer $token").contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf(
                            "photoType" to photoType, "photoId" to photoId.toString(), "category" to "SPAM",
                            "details" to "bad photo", "alsoBlock" to false
                        )
                    )
                )
        )

    private fun userReport(token: String, reportedId: UUID): ResultActions =
        mockMvc.perform(
            post("/api/reports").header("Authorization", "Bearer $token").contentType(MediaType.APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        mapOf("reportedUserId" to reportedId.toString(), "category" to "SPAM", "details" to "bad user", "alsoBlock" to false)
                    )
                )
        )

    private fun block(token: String, targetId: UUID) {
        mockMvc.perform(post("/api/blocks/$targetId").header("Authorization", "Bearer $token")).andExpect(status().isNoContent)
    }

    private fun reportCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports", Int::class.java)!!

    private fun reportCreatedEvents(): List<ReportCreatedEvent> =
        events.stream(ReportCreatedEvent::class.java).toList()

    private fun notFoundBody(result: ResultActions): Pair<String, String> {
        val node = objectMapper.readTree(result.andExpect(status().isNotFound).andReturn().response.contentAsString)
        return node["title"].asText() to node["detail"].asText()
    }

    // ---- hidden pairs ----

    @Test
    fun `a photo whose owner blocked the reporter is a 404 and writes no row`() {
        val reporter = users.registerVerifiedUser("pg-ownerblock-reporter@example.com")
        val owner = users.registerVerifiedUser("pg-ownerblock-owner@example.com")
        val photo = photos.seedUserPhoto(owner.id)
        block(owner.token, reporter.id)

        photoReport(reporter.token, "user", photo.id).andExpect(status().isNotFound)
        assertEquals(0, reportCount())
    }

    @Test
    fun `a photo whose owner the reporter blocked is a 404 and writes no row`() {
        val reporter = users.registerVerifiedUser("pg-repblock-reporter@example.com")
        val owner = users.setupUser("pg-repblock-owner@example.com", "Owner", "FEMALE", "Felix")
        val photo = photos.seedCatPhoto(UUID.fromString(owner.catId))
        block(reporter.token, owner.id)

        photoReport(reporter.token, "cat", photo.id).andExpect(status().isNotFound)
        assertEquals(0, reportCount())
    }

    @Test
    fun `a photo of a suspended owner is a 404 because the interaction policy hides restricted users`() {
        val reporter = users.registerVerifiedUser("pg-susp-reporter@example.com")
        val owner = users.registerVerifiedUser("pg-susp-owner@example.com")
        val photo = photos.seedUserPhoto(owner.id)
        photoReport(reporter.token, "user", photo.id).andExpect(status().isCreated)

        sanctions.suspend(owner.id)

        photoReport(reporter.token, "user", photo.id).andExpect(status().isNotFound)
        assertEquals(1, reportCount())
    }

    // ---- enumeration parity (T-22-10) ----

    @Test
    fun `unknown, removed and hidden photos answer an identical 404`() {
        val reporter = users.registerVerifiedUser("pg-parity-reporter@example.com")
        val owner = users.registerVerifiedUser("pg-parity-owner@example.com")
        val blocker = users.registerVerifiedUser("pg-parity-blocker@example.com")
        val removed = photos.seedUserPhoto(owner.id, status = "REMOVED", removedAt = Instant.now())
        val hidden = photos.seedUserPhoto(blocker.id)
        block(blocker.token, reporter.id)

        val unknown = notFoundBody(photoReport(reporter.token, "user", UUID.randomUUID()))
        val removedBody = notFoundBody(photoReport(reporter.token, "user", removed.id))
        val hiddenBody = notFoundBody(photoReport(reporter.token, "user", hidden.id))

        assertEquals(unknown, removedBody)
        assertEquals(unknown, hiddenBody)
    }

    // ---- rate limit ----

    @Test
    fun `failing guards cost no token and user and photo reports share one allowance`() {
        val reporter = users.registerVerifiedUser("pg-rate-reporter@example.com")
        val target = users.registerVerifiedUser("pg-rate-target@example.com")
        val blocker = users.registerVerifiedUser("pg-rate-blocker@example.com")
        val ownPhoto = photos.seedUserPhoto(reporter.id)
        val hiddenPhoto = photos.seedUserPhoto(blocker.id)
        val photo = photos.seedUserPhoto(target.id)
        block(blocker.token, reporter.id)

        // Eight failing requests would exhaust a capacity of 5 if any of them consumed a token.
        repeat(3) {
            photoReport(reporter.token, "user", UUID.randomUUID()).andExpect(status().isNotFound)
            photoReport(reporter.token, "user", ownPhoto.id).andExpect(status().isBadRequest)
            photoReport(reporter.token, "user", hiddenPhoto.id).andExpect(status().isNotFound)
        }
        assertEquals(0, reportCount())

        userReport(reporter.token, target.id).andExpect(status().isCreated)
        userReport(reporter.token, target.id).andExpect(status().isCreated)
        repeat(3) { photoReport(reporter.token, "user", photo.id).andExpect(status().isCreated) }
        assertEquals(5, reportCount())

        photoReport(reporter.token, "user", photo.id).andExpect(status().isTooManyRequests)
        userReport(reporter.token, target.id).andExpect(status().isTooManyRequests)
        assertEquals(5, reportCount())
    }

    // ---- events ----

    @Test
    fun `accepted reports publish one event each and rejected requests publish none`() {
        val reporter = users.registerVerifiedUser("pg-event-reporter@example.com")
        val owner = users.setupUser("pg-event-owner@example.com", "Owner", "FEMALE", "Pepper")
        val userPhoto = photos.seedUserPhoto(owner.id)
        val catPhoto = photos.seedCatPhoto(UUID.fromString(owner.catId))

        photoReport(reporter.token, "user", UUID.randomUUID()).andExpect(status().isNotFound)
        photoReport(owner.token, "user", userPhoto.id).andExpect(status().isBadRequest)
        assertEquals(0, reportCreatedEvents().size)

        photoReport(reporter.token, "user", userPhoto.id).andExpect(status().isCreated)
        photoReport(reporter.token, "cat", catPhoto.id).andExpect(status().isCreated)
        userReport(reporter.token, owner.id).andExpect(status().isCreated)

        val published = reportCreatedEvents()
        assertEquals(3, published.size)
        val userPhotoEvent = published.single { it.photoType == "USER" }
        assertEquals(userPhoto.id, userPhotoEvent.photoId)
        assertEquals(owner.id, userPhotoEvent.reportedId)
        val catPhotoEvent = published.single { it.photoType == "CAT" }
        assertEquals(catPhoto.id, catPhotoEvent.photoId)
        val userEvent = published.single { it.photoType == null }
        assertNull(userEvent.photoId)
    }
}
