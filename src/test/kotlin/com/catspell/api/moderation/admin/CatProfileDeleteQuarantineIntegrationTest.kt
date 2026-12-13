package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID

/**
 * ADM-04 / D-15: deleting a cat profile removes every photo row and public object, so REMOVED photos still waiting for
 * quarantine are quarantined first and the evidence survives the cascade. A quarantine failure aborts the deletion (409)
 * so nothing is destroyed. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class CatProfileDeleteQuarantineIntegrationTest : BaseIntegrationTest() {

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
    private lateinit var owner: SanctionTestSupport.TestUser
    private lateinit var catId: UUID

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        storage = QuarantineTestSupport(s3Client, endpoint, publicBucket, quarantineBucket)
        clearMocks(emailSender, pushSendService)
        storage.createBucket(quarantineBucket)
        owner = users.registerVerifiedUser("cat-delete-owner@example.com")
        catId = UUID.fromString(users.createCat(owner.token, "Doomed"))
    }

    @AfterEach
    fun restoreBucket() {
        storage.createBucket(quarantineBucket)
    }

    private fun deleteCat(): Unit {
        mockMvc.perform(delete("/api/cats/$catId").header("Authorization", "Bearer ${owner.token}"))
            .andExpect(status().isNoContent)
    }

    private fun keys(photo: ModerationTestSupport.SeededPhoto) = listOfNotNull(photo.s3Key, photo.thumbnailKey, photo.mediumKey)

    private fun count(sql: String, id: Any): Int = jdbcTemplate.queryForObject(sql, Int::class.java, id)!!

    private fun seedRemovedWithObjects(): ModerationTestSupport.SeededPhoto {
        val photo = fixtures.seedCatPhoto(catId, "REMOVED", 0, ADMIN_TEST_ANCHOR.minus(Duration.ofMinutes(10)), "PENDING")
        keys(photo).forEach { storage.putObjects(publicBucket, listOf(it), "bytes of $it".toByteArray()) }
        return photo
    }

    @Test
    fun `deleting a cat quarantines its pending removed photos before the cascade`() {
        val photo = seedRemovedWithObjects()

        deleteCat()

        keys(photo).forEach { key ->
            assertTrue(storage.objectExists(quarantineBucket, key), "evidence is in quarantine")
            assertArrayEquals("bytes of $key".toByteArray(), storage.getBytes(quarantineBucket, key))
            assertFalse(storage.objectExists(publicBucket, key), "gone from the public bucket")
        }
        assertEquals(0, count("SELECT COUNT(*) FROM cat_photos WHERE id = ?", photo.id))
        assertEquals(0, count("SELECT COUNT(*) FROM cat_profiles WHERE id = ?", catId))
    }

    @Test
    fun `a quarantine failure aborts deleting the cat and keeps the evidence`() {
        val photo = seedRemovedWithObjects()
        storage.dropBucket(quarantineBucket)
        try {
            mockMvc.perform(delete("/api/cats/$catId").header("Authorization", "Bearer ${owner.token}"))
                .andExpect(status().isConflict)
        } finally {
            storage.createBucket(quarantineBucket)
        }

        assertEquals(1, count("SELECT COUNT(*) FROM cat_photos WHERE id = ?", photo.id))
        assertEquals(1, count("SELECT COUNT(*) FROM cat_profiles WHERE id = ?", catId))
        keys(photo).forEach { assertTrue(storage.objectExists(publicBucket, it), "public object kept") }

        // Once the storage is back the retry quarantines the evidence and deletes the cat.
        deleteCat()
        keys(photo).forEach { assertTrue(storage.objectExists(quarantineBucket, it), "evidence is in quarantine") }
        assertEquals(0, count("SELECT COUNT(*) FROM cat_profiles WHERE id = ?", catId))
    }

    @Test
    fun `a cat with only active photos is deleted as before and nothing reaches quarantine`() {
        users.addCatPhoto(owner.token, catId.toString())
        val photo = fixtures.latestCatPhoto(catId)
        keys(photo).forEach { assertTrue(storage.objectExists(publicBucket, it), "uploaded") }

        deleteCat()

        keys(photo).forEach { key ->
            assertFalse(storage.objectExists(publicBucket, key), "public object deleted")
            assertFalse(storage.objectExists(quarantineBucket, key), "nothing quarantined")
        }
        assertEquals(0, count("SELECT COUNT(*) FROM cat_photos WHERE id = ?", photo.id))
    }
}
