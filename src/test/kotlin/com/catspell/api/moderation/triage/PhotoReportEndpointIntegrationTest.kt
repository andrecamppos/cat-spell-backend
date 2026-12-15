package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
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

    private fun photoIdOf(photo: ModerationTestSupport.SeededPhoto): UUID = photo.id
}
