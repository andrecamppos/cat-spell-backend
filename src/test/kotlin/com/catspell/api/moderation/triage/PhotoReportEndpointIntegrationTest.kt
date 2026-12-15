package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * ADM-07 / D-09 to D-11: `POST /api/reports/photos`. A user reports one ACTIVE user or cat photo; the stored report names
 * the photo's owner (derived on the server), carries the photo reference and starts OPEN.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PhotoReportEndpointIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client

    private lateinit var users: SanctionTestSupport
    private lateinit var photos: ModerationTestSupport

    @BeforeEach
    fun setUp() {
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        photos = ModerationTestSupport(jdbcTemplate, s3Client)
    }

    private fun photoReport(
        token: String?,
        photoType: String?,
        photoId: UUID?,
        category: String? = "INAPPROPRIATE_CONTENT",
        details: String? = "unsuitable photo",
        alsoBlock: Boolean = false,
        extra: Map<String, Any> = emptyMap()
    ): ResultActions {
        val body = linkedMapOf<String, Any?>()
        photoType?.let { body["photoType"] = it }
        photoId?.let { body["photoId"] = it.toString() }
        category?.let { body["category"] = it }
        details?.let { body["details"] = it }
        body["alsoBlock"] = alsoBlock
        body.putAll(extra)
        val request = post("/api/reports/photos").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", "Bearer $token")
        return mockMvc.perform(request)
    }

    private fun reportRows(): List<Map<String, Any?>> = jdbcTemplate.queryForList("SELECT * FROM reports ORDER BY created_at")

    private fun reportsOf(reporterId: UUID): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports WHERE reporter_id = ?", Int::class.java, reporterId)!!

    // ---- tracer ----

    @Test
    fun `reporting a user photo stores a report against the owner and ignores a spoofed reported user`() {
        val reporter = users.registerVerifiedUser("pr-user-reporter@example.com")
        val owner = users.registerVerifiedUser("pr-user-owner@example.com")
        val bystander = users.registerVerifiedUser("pr-user-bystander@example.com")
        val photo = photos.seedUserPhoto(owner.id)

        photoReport(
            reporter.token, "user", photoIdOf(photo), extra = mapOf("reportedUserId" to bystander.id.toString())
        ).andExpect(status().isCreated).andExpect(jsonPath("$.reportId").exists())

        val row = reportRows().single()
        assertEquals(owner.id, row["reported_id"])
        assertEquals(reporter.id, row["reporter_id"])
        assertEquals("USER", row["photo_type"])
        assertEquals(photoIdOf(photo), row["photo_id"])
        assertEquals("OPEN", row["status"])

        photoReport(reporter.token, "user", photoIdOf(photo)).andExpect(status().isCreated)
        assertEquals(2, reportsOf(reporter.id))
    }

    // ---- expansion: cat photos, reportability, validation, auth, alsoBlock ----

    @Test
    fun `reporting a cat photo stores a report against the cat owner`() {
        val reporter = users.registerVerifiedUser("pr-cat-reporter@example.com")
        val owner = users.setupUser("pr-cat-owner@example.com", "Owner", "FEMALE", "Whiskers")
        val photo = photos.seedCatPhoto(UUID.fromString(owner.catId))

        photoReport(reporter.token, "cat", photo.id).andExpect(status().isCreated).andExpect(jsonPath("$.reportId").exists())

        val row = reportRows().single()
        assertEquals(owner.id, row["reported_id"])
        assertEquals(reporter.id, row["reporter_id"])
        assertEquals("CAT", row["photo_type"])
        assertEquals(photo.id, row["photo_id"])
        assertEquals("OPEN", row["status"])
    }

    @Test
    fun `only active photos are reportable and every other case is a 404 with no report row`() {
        val reporter = users.registerVerifiedUser("pr-na-reporter@example.com")
        val owner = users.setupUser("pr-na-owner@example.com", "Owner", "FEMALE", "Misty")
        val catId = UUID.fromString(owner.catId)
        val removedAt = Instant.now()
        val catPhoto = photos.seedCatPhoto(catId)

        val notReportable = listOf(
            "user" to photos.seedUserPhoto(owner.id, status = "PENDING").id,
            "user" to photos.seedUserPhoto(owner.id, status = "REMOVED", removedAt = removedAt).id,
            "cat" to photos.seedCatPhoto(catId, status = "PENDING").id,
            "cat" to photos.seedCatPhoto(catId, status = "REMOVED", removedAt = removedAt).id,
            "user" to UUID.randomUUID(),
            "cat" to UUID.randomUUID(),
            "user" to catPhoto.id
        )
        notReportable.forEach { (type, id) ->
            photoReport(reporter.token, type, id).andExpect(status().isNotFound)
        }
        assertEquals(0, reportsOf(reporter.id))
    }

    @Test
    fun `reporting your own photo is a 400 for a user photo and a cat photo`() {
        val owner = users.setupUser("pr-own-owner@example.com", "Owner", "FEMALE", "Tabby")
        val userPhoto = photos.seedUserPhoto(owner.id)
        val catPhoto = photos.seedCatPhoto(UUID.fromString(owner.catId))

        photoReport(owner.token, "user", userPhoto.id).andExpect(status().isBadRequest).andExpect(jsonPath("$.title").value("Bad Request"))
        photoReport(owner.token, "cat", catPhoto.id).andExpect(status().isBadRequest).andExpect(jsonPath("$.title").value("Bad Request"))
        assertEquals(0, reportsOf(owner.id))
    }

    @Test
    fun `invalid bodies are 400 and exactly 1000 characters of details is accepted`() {
        val reporter = users.registerVerifiedUser("pr-val-reporter@example.com")
        val owner = users.registerVerifiedUser("pr-val-owner@example.com")
        val photo = photos.seedUserPhoto(owner.id)

        listOf("USER", "Cat", "video", "").forEach {
            photoReport(reporter.token, it, photo.id).andExpect(status().isBadRequest)
        }
        photoReport(reporter.token, "user", null).andExpect(status().isBadRequest)
        photoReport(reporter.token, "user", photo.id, category = "spam").andExpect(status().isBadRequest)
        photoReport(reporter.token, "user", photo.id, details = "   ").andExpect(status().isBadRequest)
        photoReport(reporter.token, "user", photo.id, details = "x".repeat(1001)).andExpect(status().isBadRequest)
        assertEquals(0, reportsOf(reporter.id))

        photoReport(reporter.token, "user", photo.id, details = "x".repeat(1000)).andExpect(status().isCreated)
        assertEquals(1, reportsOf(reporter.id))
    }

    @Test
    fun `a request without a token is 401`() {
        photoReport(null, "user", UUID.randomUUID()).andExpect(status().isUnauthorized)
    }

    @Test
    fun `alsoBlock true blocks the photo owner in the same request`() {
        val reporter = users.registerVerifiedUser("pr-block-reporter@example.com")
        val owner = users.registerVerifiedUser("pr-block-owner@example.com")
        val photo = photos.seedUserPhoto(owner.id)

        photoReport(reporter.token, "user", photo.id, alsoBlock = true).andExpect(status().isCreated)

        val blocks = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM blocks WHERE blocker_id = ? AND blocked_id = ?", Int::class.java, reporter.id, owner.id
        )
        assertEquals(1, blocks)
        assertTrue(reportRows().size == 1)
    }

    private fun photoIdOf(photo: ModerationTestSupport.SeededPhoto): UUID = photo.id
}
