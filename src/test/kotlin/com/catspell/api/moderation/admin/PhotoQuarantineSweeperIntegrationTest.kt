package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.common.scheduling.PhotoQuarantineSweeper
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.model.PhotoKind
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.PhotoQuarantineService
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import org.awaitility.Awaitility.await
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
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * D-15: the sweeper finishes quarantines that the after-commit listener did not complete. Copy, then delete, then mark DONE;
 * every step is idempotent, so crashes at any point, storage outages and races end with all keys in quarantine, none in
 * the public bucket and the row DONE. Runs against real MinIO and Postgres. Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class PhotoQuarantineSweeperIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService
    @Autowired lateinit var sweeper: PhotoQuarantineSweeper
    @Autowired lateinit var quarantineService: PhotoQuarantineService

    @Value("\${storage.s3.endpoint}") lateinit var endpoint: String
    @Value("\${storage.s3.bucket}") lateinit var publicBucket: String
    @Value("\${storage.s3.quarantine-bucket}") lateinit var quarantineBucket: String

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var storage: QuarantineTestSupport
    private lateinit var acting: AdminSeed
    private lateinit var owner: SanctionTestSupport.TestUser

    /** Removed long enough ago to be past the 120 second grace at the anchor instant. */
    private val longAgo = ADMIN_TEST_ANCHOR.minus(Duration.ofMinutes(10))

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        storage = QuarantineTestSupport(s3Client, endpoint, publicBucket, quarantineBucket)
        acting = support.authenticated("sweeper-ops@example.com")
        clearMocks(emailSender, pushSendService)
        storage.createBucket(quarantineBucket)
        owner = users.registerVerifiedUser("sweeper-owner@example.com")
    }

    @AfterEach
    fun restoreBucket() {
        storage.createBucket(quarantineBucket)
    }

    // ---- helpers ----

    private fun keys(photo: ModerationTestSupport.SeededPhoto) = listOfNotNull(photo.s3Key, photo.thumbnailKey, photo.mediumKey)

    private fun bytesOf(key: String) = "bytes of $key".toByteArray()

    private fun putPublic(photo: ModerationTestSupport.SeededPhoto, only: Collection<String> = keys(photo)) =
        only.forEach { storage.putObjects(publicBucket, listOf(it), bytesOf(it)) }

    private fun putQuarantine(photo: ModerationTestSupport.SeededPhoto, only: Collection<String> = keys(photo)) =
        only.forEach { storage.putObjects(quarantineBucket, listOf(it), bytesOf(it)) }

    private fun pendingUser(removedAt: java.time.Instant = longAgo, withMedium: Boolean = true, order: Int = 0) =
        fixtures.seedUserPhoto(owner.id, "REMOVED", order, removedAt, "PENDING", withMedium)

    /** A PENDING row whose objects are present in the public bucket, so the sweeper can quarantine it. */
    private fun pendingUserWithObjects(order: Int = 0, removedAt: java.time.Instant = longAgo) =
        pendingUser(removedAt = removedAt, order = order).also { putPublic(it) }

    private fun state(table: String, id: UUID): String? =
        jdbcTemplate.queryForObject("SELECT quarantine_state FROM $table WHERE id = ?", String::class.java, id)

    private fun assertQuarantined(photo: ModerationTestSupport.SeededPhoto) {
        keys(photo).forEach { key ->
            assertTrue(storage.objectExists(quarantineBucket, key), "key is in quarantine")
            assertArrayEquals(bytesOf(key), storage.getBytes(quarantineBucket, key), "bytes preserved")
            assertFalse(storage.objectExists(publicBucket, key), "key is gone from the public bucket")
        }
    }

    private fun removeViaAdmin(type: String, photoId: Any) =
        mockMvc.perform(
            post("/api/admin/photos/$type/$photoId/remove")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("reasonCode" to "SPAM", "reason" to "Spam photo")))
        )

    // ---- failure and retry ----

    @Test
    fun `a failed copy keeps the public objects and the sweeper finishes the removal once storage is back`() {
        users.addUserPhoto(owner.token)
        val photo = fixtures.latestUserPhoto(owner.id)
        val originals = keys(photo).associateWith { storage.getBytes(publicBucket, it) }
        storage.dropBucket(quarantineBucket)
        try {
            removeViaAdmin("user", photo.id).andExpect(status().isOk)

            await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(8)).untilAsserted {
                assertEquals("PENDING", state("user_photos", photo.id))
                keys(photo).forEach { assertTrue(storage.objectExists(publicBucket, it), "public object untouched") }
            }
        } finally {
            storage.createBucket(quarantineBucket)
        }

        support.clock.advance(Duration.ofMinutes(5))
        assertTrue(sweeper.sweepOnce() >= 1)

        assertEquals("DONE", state("user_photos", photo.id))
        keys(photo).forEach { key ->
            assertArrayEquals(originals.getValue(key), storage.getBytes(quarantineBucket, key))
            assertFalse(storage.objectExists(publicBucket, key))
        }
    }

    @Test
    fun `a second sweep changes nothing and a DONE row is a no-op for the service`() {
        val photo = pendingUser()
        putPublic(photo)

        assertEquals(1, sweeper.sweepOnce())
        assertEquals("DONE", state("user_photos", photo.id))
        assertEquals(0, sweeper.sweepOnce())
        assertFalse(quarantineService.quarantine(PhotoKind.USER, photo.id))
        assertQuarantined(photo)
        assertEquals("DONE", state("user_photos", photo.id))
    }

    // ---- partial states ----

    @Test
    fun `partial state - the original was already copied, the renditions are still public`() {
        val photo = pendingUser()
        putPublic(photo)
        putQuarantine(photo, listOf(photo.s3Key))

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", photo.id))
        assertQuarantined(photo)
    }

    @Test
    fun `partial state - all keys copied but not yet deleted from the public bucket`() {
        val photo = pendingUser()
        putPublic(photo)
        putQuarantine(photo)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", photo.id))
        assertQuarantined(photo)
    }

    @Test
    fun `partial state - public keys deleted and everything already in quarantine, only the mark is missing`() {
        val photo = pendingUser()
        putQuarantine(photo)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", photo.id))
        assertQuarantined(photo)
    }

    @Test
    fun `a photo without a medium key quarantines its two keys and finishes DONE`() {
        val photo = pendingUser(withMedium = false)
        assertEquals(2, keys(photo).size)
        putPublic(photo)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", photo.id))
        assertQuarantined(photo)
    }

    // ---- missing objects ----

    @Test
    fun `a photo whose keys exist nowhere stays PENDING so the missing evidence stays visible`() {
        val photo = pendingUser()

        assertEquals(0, sweeper.sweepOnce())
        assertFalse(quarantineService.quarantine(PhotoKind.USER, photo.id))

        assertEquals("PENDING", state("user_photos", photo.id))
        keys(photo).forEach {
            assertFalse(storage.objectExists(quarantineBucket, it))
            assertFalse(storage.objectExists(publicBucket, it))
        }
    }

    @Test
    fun `rows that never finish do not starve newer rows behind them`() {
        // 51 rows with no object anywhere stay PENDING forever and sort first (oldest removal), one more than a batch.
        repeat(51) { pendingUser(removedAt = longAgo.minusSeconds(1000), order = it) }
        val healthy = pendingUserWithObjects(order = 60, removedAt = longAgo)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", healthy.id))
        assertQuarantined(healthy)
        assertEquals(51, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_photos WHERE quarantine_state = 'PENDING'", Int::class.java))
    }

    @Test
    fun `an existing source with a missing quarantine bucket does not finish and keeps the public objects`() {
        val photo = pendingUser()
        putPublic(photo)
        storage.dropBucket(quarantineBucket)
        try {
            assertEquals(0, sweeper.sweepOnce())
            assertEquals("PENDING", state("user_photos", photo.id))
            keys(photo).forEach { assertTrue(storage.objectExists(publicBucket, it), "public object untouched") }
        } finally {
            storage.createBucket(quarantineBucket)
        }
        assertEquals(1, sweeper.sweepOnce())
        assertQuarantined(photo)
    }

    // ---- selection: grace, boundary, empty, order, batch ----

    @Test
    fun `a row removed at the current instant waits out the grace period`() {
        val photo = pendingUser(removedAt = ADMIN_TEST_ANCHOR)
        putPublic(photo)

        assertEquals(0, sweeper.sweepOnce())
        assertEquals("PENDING", state("user_photos", photo.id))

        support.clock.advance(Duration.ofSeconds(121))
        assertEquals(1, sweeper.sweepOnce())
        assertEquals("DONE", state("user_photos", photo.id))
    }

    @Test
    fun `adjacency - a removal exactly at the cutoff is picked and one millisecond newer is not`() {
        val atCutoff = pendingUserWithObjects(removedAt = ADMIN_TEST_ANCHOR.minusSeconds(120))
        val justAfter = pendingUserWithObjects(removedAt = ADMIN_TEST_ANCHOR.minusSeconds(120).plusMillis(1), order = 1)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", atCutoff.id))
        assertEquals("PENDING", state("user_photos", justAfter.id))
    }

    @Test
    fun `with no pending rows the sweep returns zero and touches nothing`() {
        val done = fixtures.seedUserPhoto(owner.id, "REMOVED", 0, longAgo, "DONE")
        val active = fixtures.seedUserPhoto(owner.id, "ACTIVE", 1)
        putPublic(active)

        assertEquals(0, sweeper.sweepOnce())

        assertEquals("DONE", state("user_photos", done.id))
        assertTrue(storage.objectExists(publicBucket, active.s3Key))
        assertFalse(storage.objectExists(quarantineBucket, active.s3Key))
    }

    @Test
    fun `rows sharing one removal instant are taken in id order and 50 per photo type per run`() {
        repeat(55) { pendingUserWithObjects(order = it) }
        val firstFiftyByDbOrder = jdbcTemplate.queryForList("SELECT id FROM user_photos ORDER BY id LIMIT 50", UUID::class.java)

        assertEquals(50, sweeper.sweepOnce())

        val done = jdbcTemplate.queryForList("SELECT id FROM user_photos WHERE quarantine_state = 'DONE'", UUID::class.java)
        assertEquals(firstFiftyByDbOrder.toSet(), done.toSet(), "the 50 smallest ids were finished first")

        assertEquals(5, sweeper.sweepOnce())
        assertEquals(0, sweeper.sweepOnce())
        assertEquals(55, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_photos WHERE quarantine_state = 'DONE'", Int::class.java))
    }

    @Test
    fun `user and cat rows are both processed in one pass, each type with its own batch`() {
        val catId = UUID.fromString(users.createCat(owner.token, "Sweepy"))
        repeat(52) { pendingUserWithObjects(order = it) }
        repeat(3) { putPublic(fixtures.seedCatPhoto(catId, "REMOVED", it, longAgo, "PENDING")) }

        assertEquals(53, sweeper.sweepOnce())
        assertEquals(3, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM cat_photos WHERE quarantine_state = 'DONE'", Int::class.java))
        assertEquals(2, sweeper.sweepOnce())
    }

    // ---- cat photos and concurrency ----

    @Test
    fun `a cat photo is quarantined end to end`() {
        val catId = UUID.fromString(users.createCat(owner.token, "Whiskers"))
        val photo = fixtures.seedCatPhoto(catId, "REMOVED", 0, longAgo, "PENDING")
        putPublic(photo)

        assertEquals(1, sweeper.sweepOnce())

        assertEquals("DONE", state("cat_photos", photo.id))
        assertQuarantined(photo)
    }

    @Test
    fun `two callers quarantining the same row at once both succeed and exactly one finishes it`() {
        val photo = pendingUser()
        putPublic(photo)
        val results = CopyOnWriteArrayList<Boolean>()
        val failures = CopyOnWriteArrayList<Throwable>()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(2) {
                pool.submit {
                    try {
                        start.await()
                        results.add(quarantineService.quarantine(PhotoKind.USER, photo.id))
                    } catch (t: Throwable) {
                        failures.add(t)
                    }
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        }

        assertTrue(failures.isEmpty(), "no exception: $failures")
        assertEquals(1, results.count { it }, "exactly one caller finished the row")
        assertEquals("DONE", state("user_photos", photo.id))
        assertQuarantined(photo)
    }
}
