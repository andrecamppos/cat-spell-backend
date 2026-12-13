package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Duration

/**
 * ADM-04 / D-14 / D-15: after a photo removal commits, its objects move byte for byte into the private quarantine bucket
 * and leave the public bucket; the quarantine bucket is never anonymously readable. Runs against real MinIO. Not
 * @Transactional: AFTER_COMMIT never fires inside a test transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class AdminPhotoQuarantineIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    @Value("\${storage.s3.endpoint}") lateinit var endpoint: String
    @Value("\${storage.s3.bucket}") lateinit var publicBucket: String
    @Value("\${storage.s3.quarantine-bucket}") lateinit var quarantineBucket: String

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var storage: QuarantineTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        storage = QuarantineTestSupport(s3Client, endpoint, publicBucket, quarantineBucket)
        acting = support.authenticated("quarantine-ops@example.com")
        clearMocks(emailSender, pushSendService)
        storage.createBucket(quarantineBucket)
    }

    private fun remove(type: String, photoId: Any) =
        mockMvc.perform(
            post("/api/admin/photos/$type/$photoId/remove")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "Explicit content")))
        )

    private fun quarantineState(table: String, id: Any): String? =
        jdbcTemplate.queryForObject("SELECT quarantine_state FROM $table WHERE id = ?", String::class.java, id)

    @Test
    fun `tracer - a removed photo moves byte for byte into the private quarantine bucket`() {
        val user = users.registerVerifiedUser("quarantine-tracer@example.com")
        users.addUserPhoto(user.token)
        val photo = fixtures.latestUserPhoto(user.id)
        val keys = listOfNotNull(photo.s3Key, photo.thumbnailKey, photo.mediumKey)
        assertEquals(3, keys.size, "the upload flow produced original, thumbnail and medium")
        val bytesBefore = keys.associateWith { storage.getBytes(publicBucket, it) }

        val control = users.registerVerifiedUser("quarantine-control@example.com")
        users.addUserPhoto(control.token)
        val controlPhoto = fixtures.latestUserPhoto(control.id)

        // positive control first, so the "not 200" checks below can fail
        assertEquals(200, storage.anonymousGetStatus(publicBucket, controlPhoto.s3Key))
        assertEquals(200, storage.anonymousGetStatus(publicBucket, photo.s3Key))

        val before = fixtures.photoRow("user_photos", photo.id)
        remove("user", photo.id).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(10)).untilAsserted {
            assertEquals("DONE", quarantineState("user_photos", photo.id))
        }
        keys.forEach { key ->
            assertTrue(storage.objectExists(quarantineBucket, key), "copied to quarantine")
            assertArrayEquals(bytesBefore.getValue(key), storage.getBytes(quarantineBucket, key), "identical bytes")
            assertFalse(storage.objectExists(publicBucket, key), "gone from the public bucket")
            assertNotEquals(200, storage.anonymousGetStatus(quarantineBucket, key), "quarantine is not anonymously readable")
            assertNotEquals(200, storage.anonymousGetStatus(publicBucket, key), "old public URL no longer serves")
        }
        assertNotEquals(200, storage.anonymousListStatus(quarantineBucket), "quarantine listing is not anonymous")

        val row = fixtures.photoRow("user_photos", photo.id)
        for (column in listOf("s3_key", "thumbnail_s3_key", "medium_s3_key")) {
            assertEquals(before[column], row[column], "$column stays on the row")
        }

        // the control photo is untouched
        assertEquals(200, storage.anonymousGetStatus(publicBucket, controlPhoto.s3Key))
        assertTrue(storage.objectExists(publicBucket, controlPhoto.s3Key))
        assertFalse(storage.objectExists(quarantineBucket, controlPhoto.s3Key))
    }
}
