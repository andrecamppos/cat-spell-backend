package com.catspell.api.admin.photo

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionTestSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * D-02 / D-14 (ADM-02 success criterion 1): a real upload and confirm leaves a user or cat photo ACTIVE and PENDING_REVIEW
 * and still visible to its owner and to other users; a presigned-only upload never enters the review state. Every assertion
 * reads database state or a real endpoint response. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PhotoReviewEntryIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport

    @BeforeEach
    fun setUp() {
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
    }

    /** Requests a presigned upload URL and returns the new photo id; the object is never uploaded or confirmed. */
    private fun presignOnly(path: String, token: String): UUID {
        val body = mapOf("contentType" to "image/jpeg", "fileName" to "photo.jpg")
        val result = mockMvc.perform(
            post(path).header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk).andReturn()
        return UUID.fromString(objectMapper.readTree(result.response.contentAsString)["photoId"].asText())
    }

    @Test
    fun `tracer - a confirmed user photo is ACTIVE and PENDING_REVIEW and still listed for its owner`() {
        val user = users.setupHumanUser("entry-user@example.com", "EntryUser", "FEMALE")
        val photo = fixtures.latestUserPhoto(user.id)

        val row = fixtures.photoRow("user_photos", photo.id)
        assertEquals("ACTIVE", row["status"])
        assertEquals("PENDING_REVIEW", row["review_status"])
        assertNull(row["reviewed_at"])
        assertNull(row["reviewed_by_admin_id"])

        val list = mockMvc.perform(get("/api/profile/photos").header("Authorization", "Bearer ${user.token}"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        val entries = objectMapper.readTree(list)
        val listed = (0 until entries.size()).map { entries[it] }.single { it["id"].asText() == photo.id.toString() }
        assertEquals("ACTIVE", listed["status"].asText())
    }

    @Test
    fun `a confirmed cat photo is ACTIVE and PENDING_REVIEW`() {
        val user = users.setupUser("entry-cat@example.com", "EntryCat", "FEMALE", "EntryKitty")
        val photo = fixtures.latestCatPhoto(UUID.fromString(requireNotNull(user.catId)))

        val row = fixtures.photoRow("cat_photos", photo.id)
        assertEquals("ACTIVE", row["status"])
        assertEquals("PENDING_REVIEW", row["review_status"])
        assertNull(row["reviewed_at"])
        assertNull(row["reviewed_by_admin_id"])
    }

    @Test
    fun `presigned-only uploads stay PENDING with the APPROVED default and are never queue eligible`() {
        val user = users.setupUser("entry-presign@example.com", "EntryPresign", "FEMALE", "PresignKitty")

        val userPhotoId = presignOnly("/api/profile/photos/upload-url", user.token)
        val catPhotoId = presignOnly("/api/cats/${user.catId}/photos/upload-url", user.token)

        val userRow = fixtures.photoRow("user_photos", userPhotoId)
        assertEquals("PENDING", userRow["status"])
        assertEquals("APPROVED", userRow["review_status"])
        val catRow = fixtures.photoRow("cat_photos", catPhotoId)
        assertEquals("PENDING", catRow["status"])
        assertEquals("APPROVED", catRow["review_status"])
    }

    @Test
    fun `review state does not change what other users and the owner see`() {
        val a = users.setupUser("entry-vis-a@example.com", "EntryVisA", "FEMALE", "VisKitty")
        val b = users.setupUser("entry-vis-b@example.com", "EntryVisB", "MALE", "VisBKitty")
        val catId = UUID.fromString(requireNotNull(a.catId))

        // A's photos are PENDING_REVIEW in storage...
        assertEquals("PENDING_REVIEW", fixtures.photoRow("user_photos", fixtures.latestUserPhoto(a.id).id)["review_status"])
        val catPhoto = fixtures.latestCatPhoto(catId)
        assertEquals("PENDING_REVIEW", fixtures.photoRow("cat_photos", catPhoto.id)["review_status"])

        // ...and B's discovery feed still contains A.
        assertTrue(a.id in users.feedUserIds(b.token), "another user must still see an owner whose photos are PENDING_REVIEW")

        // A's own cat photo list still shows the photo.
        val list = mockMvc.perform(get("/api/cats/$catId/photos").header("Authorization", "Bearer ${a.token}"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertTrue(catPhoto.id.toString() in list, "the owner's cat photo list must include the PENDING_REVIEW photo")
    }
}
