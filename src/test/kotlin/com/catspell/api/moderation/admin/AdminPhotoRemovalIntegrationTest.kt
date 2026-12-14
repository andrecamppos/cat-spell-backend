package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.every
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ADM-04 / ADM-06 / D-01, D-03, D-05, D-08, D-13, D-16: `POST /api/admin/photos/{type}/{photoId}/remove`. The removal is a
 * soft delete audited in the same transaction, the owner is told after commit, and no-ops and rejections write nothing and
 * notify nobody. Not @Transactional: AFTER_COMMIT never fires inside a test transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class AdminPhotoRemovalIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    @Value("\${app.moderation.appeal-email}")
    lateinit var appealEmail: String

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var acting: AdminSeed
    private val sent = CopyOnWriteArrayList<EmailMessage>()

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        acting = support.authenticated("photo-ops@example.com")
        sent.clear()
        clearMocks(emailSender, pushSendService)
        every { emailSender.send(any()) } answers {
            sent.add(firstArg())
            EmailResult(EmailSendStatus.SUCCESS)
        }
    }

    // ---- helpers ----

    private fun remove(
        type: String,
        photoId: Any,
        body: Map<String, Any?> = removeBody(),
        token: String? = acting.token
    ): ResultActions {
        val request = post("/api/admin/photos/$type/$photoId/remove")
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body))
        if (token != null) request.header("Authorization", support.bearer(token))
        return mockMvc.perform(request)
    }

    private fun removeBody(reason: String? = "Explicit content", reasonCode: String? = "INAPPROPRIATE_CONTENT") =
        mapOf("reasonCode" to reasonCode, "reason" to reason)

    private fun instantOf(value: Any?): Instant = (value as Timestamp).toInstant()

    private fun emailsTo(user: SanctionTestSupport.TestUser) = sent.filter { it.to == user.email }

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun photoAudit(): Int = count("admin_audit_log WHERE action = 'PHOTO_REMOVED'")

    /** Waits long enough for an (unwanted) async after-commit notice to have shown up, then asserts none did. */
    private fun assertNoNotice() {
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(4)).untilAsserted {
            assertEquals(0, sent.size, "no notice email")
        }
    }

    /** Asserts a request left no audit row, no notice and the given photo row byte-identical. */
    private fun assertUntouched(table: String, id: UUID, before: Map<String, Any?>, label: String) {
        assertEquals(before, fixtures.photoRow(table, id), "$label: photo row unchanged")
        assertEquals(0, photoAudit(), "$label: no audit row")
        assertNoNotice()
    }

    // ---- tracer ----

    @Test
    fun `tracer - removing a user photo soft-removes it, audits once and emails the owner`() {
        val user = users.registerVerifiedUser("photo-tracer@example.com")
        users.addUserPhoto(user.token)
        val photo = fixtures.latestUserPhoto(user.id)
        val before = fixtures.photoRow("user_photos", photo.id)
        sent.clear()

        val response = remove("user", photo.id).andExpect(status().isOk).andReturn()
        val json = objectMapper.readTree(response.response.contentAsString)
        assertEquals(photo.id.toString(), json["photoId"].asText())
        assertEquals("REMOVED", json["status"].asText())
        assertTrue(json["applied"].asBoolean())

        val row = fixtures.photoRow("user_photos", photo.id)
        assertEquals("REMOVED", row["status"])
        assertEquals(ADMIN_TEST_ANCHOR, instantOf(row["removed_at"]))
        assertEquals(acting.admin.id.toString(), row["removed_by_admin_id"].toString())
        assertEquals("INAPPROPRIATE_CONTENT", row["removal_reason_code"])
        assertEquals("Explicit content", row["removal_reason"])
        assertTrue(row["quarantine_state"] in listOf("PENDING", "DONE"), "quarantine_state is ${row["quarantine_state"]}")
        for (column in listOf("s3_key", "thumbnail_s3_key", "medium_s3_key", "display_order")) {
            assertEquals(before[column], row[column], "$column is unchanged")
        }

        val audit = fixtures.auditRows("PHOTO_REMOVED").single()
        assertEquals("SUCCESS", audit["outcome"])
        assertEquals("USER_PHOTO", audit["target_type"])
        assertEquals(photo.id.toString(), audit["target_id"])
        assertEquals("Explicit content", audit["reason"])
        assertEquals(acting.admin.id.toString(), audit["actor_admin_id"].toString())

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer ${user.token}")).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(user).size) }
        val message = emailsTo(user).single()
        assertEquals("A photo was removed from your Cat Spell profile", message.subject)
        for (body in listOf(message.htmlBody, message.textBody)) {
            assertTrue(body.contains("Inappropriate content"), "reason label")
            assertTrue(body.contains("Explicit content"), "admin text")
            assertTrue(body.contains(photo.id.toString()), "reference is the photo id")
            assertTrue(body.contains(appealEmail), "appeal address")
        }
    }

    // ---- cat photos (D-01) ----

    @Test
    fun `a cat photo is removed the same way and its owner is notified`() {
        val owner = users.setupUser("cat-owner@example.com", "Cat Owner", "FEMALE", "Whiskers")
        val catId = UUID.fromString(requireNotNull(owner.catId))
        val photo = fixtures.latestCatPhoto(catId)
        val before = fixtures.photoRow("cat_photos", photo.id)
        sent.clear()

        val json = objectMapper.readTree(remove("cat", photo.id).andExpect(status().isOk).andReturn().response.contentAsString)
        assertTrue(json["applied"].asBoolean())

        val row = fixtures.photoRow("cat_photos", photo.id)
        assertEquals("REMOVED", row["status"])
        assertEquals(ADMIN_TEST_ANCHOR, instantOf(row["removed_at"]))
        assertEquals(acting.admin.id.toString(), row["removed_by_admin_id"].toString())
        assertEquals("INAPPROPRIATE_CONTENT", row["removal_reason_code"])
        assertEquals("Explicit content", row["removal_reason"])
        assertTrue(row["quarantine_state"] in listOf("PENDING", "DONE"))
        for (column in listOf("s3_key", "thumbnail_s3_key", "medium_s3_key", "display_order")) {
            assertEquals(before[column], row[column], "$column is unchanged")
        }

        val audit = fixtures.auditRows("PHOTO_REMOVED").single()
        assertEquals("CAT_PHOTO", audit["target_type"])
        assertEquals(photo.id.toString(), audit["target_id"])
        assertTrue(audit["details"].toString().contains(owner.id.toString()), "details name the owner user, not the cat")

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(owner).size) }
        assertEquals(1, sent.size, "nobody else is notified")
        assertEquals("A photo was removed from your Cat Spell profile", emailsTo(owner).single().subject)
    }

    // ---- conflict and no-op rules (A2, A4) ----

    @Test
    fun `a PENDING user photo and a PENDING cat photo are a 409 PHOTO_NOT_ACTIVE and stay unchanged`() {
        val owner = users.setupUser("pending-owner@example.com", "Pending Owner", "MALE", "Mittens")
        val userPending = fixtures.seedUserPhoto(owner.id, status = "PENDING", displayOrder = 5)
        val catPending = fixtures.seedCatPhoto(UUID.fromString(requireNotNull(owner.catId)), status = "PENDING", displayOrder = 5)
        val userBefore = fixtures.photoRow("user_photos", userPending.id)
        val catBefore = fixtures.photoRow("cat_photos", catPending.id)
        sent.clear()

        remove("user", userPending.id).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("PHOTO_NOT_ACTIVE"))
        remove("cat", catPending.id).andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("PHOTO_NOT_ACTIVE"))

        assertUntouched("user_photos", userPending.id, userBefore, "pending user photo")
        assertEquals(catBefore, fixtures.photoRow("cat_photos", catPending.id), "pending cat photo unchanged")
    }

    @Test
    fun `removing an already removed photo is a silent 200 no-op that keeps the first removal`() {
        val user = users.registerVerifiedUser("noop-owner@example.com")
        val photo = fixtures.seedUserPhoto(user.id)
        sent.clear()

        remove("user", photo.id).andExpect(status().isOk)
        val afterFirst = fixtures.photoRow("user_photos", photo.id)
        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(user).size) }

        support.clock.advance(Duration.ofHours(1))
        val later = support.authenticated("photo-ops-later@example.com") // the first admin's access token has expired
        val second = objectMapper.readTree(
            remove("user", photo.id, removeBody("A different reason", "SPAM"), later.token).andExpect(status().isOk).andReturn().response.contentAsString
        )

        assertFalse(second["applied"].asBoolean())
        assertEquals("REMOVED", second["status"].asText())
        // quarantine_state is excluded: the after-commit quarantine (plan 05) may finish it between the two reads.
        assertEquals(
            afterFirst - "quarantine_state", fixtures.photoRow("user_photos", photo.id) - "quarantine_state",
            "the row is identical, removed_at not overwritten"
        )
        assertEquals(ADMIN_TEST_ANCHOR, instantOf(fixtures.photoRow("user_photos", photo.id)["removed_at"]))
        assertEquals(1, photoAudit(), "still one audit row")
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(4)).untilAsserted { assertEquals(1, sent.size, "still one notice") }
    }

    // ---- 404, 400 and 401 matrix (A4, D-03, D-05, T-21-18, T-21-21) ----

    @Test
    fun `unknown ids, cross-type ids, bad types and bad bodies are rejected and leave no trace`() {
        val owner = users.setupUser("matrix-owner@example.com", "Matrix Owner", "FEMALE", "Tigger")
        val userPhoto = fixtures.latestUserPhoto(owner.id)
        val catPhoto = fixtures.latestCatPhoto(UUID.fromString(requireNotNull(owner.catId)))
        val userBefore = fixtures.photoRow("user_photos", userPhoto.id)
        val catBefore = fixtures.photoRow("cat_photos", catPhoto.id)
        sent.clear()

        remove("user", UUID.randomUUID()).andExpect(status().isNotFound)
        remove("cat", UUID.randomUUID()).andExpect(status().isNotFound)
        remove("cat", userPhoto.id).andExpect(status().isNotFound)
        remove("user", catPhoto.id).andExpect(status().isNotFound)

        remove("dog", userPhoto.id).andExpect(status().isBadRequest)
        remove("USER", userPhoto.id).andExpect(status().isBadRequest)
        remove("Cat", catPhoto.id).andExpect(status().isBadRequest)
        remove("user", "not-a-uuid").andExpect(status().isBadRequest)

        val badBodies = listOf<Pair<String, Map<String, Any?>>>(
            "blank reason" to removeBody("   "),
            "empty reason" to removeBody(""),
            "null reason" to removeBody(null),
            "missing reason" to mapOf("reasonCode" to "SPAM"),
            "1001 characters" to removeBody("r".repeat(1001)),
            "missing code" to mapOf("reason" to "why"),
            "null code" to removeBody("why", null),
            "unknown code" to removeBody("why", "NOPE")
        )
        badBodies.forEach { (label, body) ->
            remove("user", userPhoto.id, body).andExpect(status().isBadRequest)
            remove("cat", catPhoto.id, body).andExpect(status().isBadRequest)
            assertEquals(userBefore, fixtures.photoRow("user_photos", userPhoto.id), "$label: user photo unchanged")
        }

        remove("user", userPhoto.id, token = null).andExpect(status().isUnauthorized)
        remove("cat", catPhoto.id, token = owner.token).andExpect(status().isUnauthorized)

        assertEquals(catBefore, fixtures.photoRow("cat_photos", catPhoto.id), "cat photo unchanged")
        assertUntouched("user_photos", userPhoto.id, userBefore, "matrix")
    }

    @Test
    fun `a 1000 character reason is accepted and stored whole`() {
        val user = users.registerVerifiedUser("max-reason@example.com")
        val photo = fixtures.seedUserPhoto(user.id)
        val reason = "m".repeat(1000)

        remove("user", photo.id, removeBody(reason)).andExpect(status().isOk)

        assertEquals(reason, fixtures.photoRow("user_photos", photo.id)["removal_reason"])
        assertEquals(reason, fixtures.auditRows("PHOTO_REMOVED").single()["reason"])
    }

    // ---- D-12: sanctioned owners still get the notice; removal creates or lifts no sanction ----

    @Test
    fun `a banned owner still receives the notice and the removal changes no sanction`() {
        val owner = users.registerVerifiedUser("banned-owner@example.com")
        val photo = fixtures.seedUserPhoto(owner.id)
        SanctionActions(sanctionService, accessGate, jdbcTemplate, clock).ban(owner.id)
        val sanctionsBefore = jdbcTemplate.queryForList("SELECT * FROM user_sanctions WHERE user_id = ?", owner.id)
        sent.clear()

        remove("user", photo.id).andExpect(status().isOk)

        await().atMost(Duration.ofSeconds(5)).untilAsserted { assertEquals(1, emailsTo(owner).size) }
        assertEquals(sanctionsBefore, jdbcTemplate.queryForList("SELECT * FROM user_sanctions WHERE user_id = ?", owner.id))
    }

    // ---- D-16: no renumbering ----

    @Test
    fun `removing the middle photo of a gallery leaves the survivors at positions 0 and 2`() {
        val user = users.registerVerifiedUser("gallery-owner@example.com")
        val first = fixtures.seedUserPhoto(user.id, displayOrder = 0)
        val middle = fixtures.seedUserPhoto(user.id, displayOrder = 1)
        val last = fixtures.seedUserPhoto(user.id, displayOrder = 2)
        val firstBefore = fixtures.photoRow("user_photos", first.id)
        val lastBefore = fixtures.photoRow("user_photos", last.id)

        remove("user", middle.id).andExpect(status().isOk)

        assertEquals(0, fixtures.photoRow("user_photos", first.id)["display_order"])
        assertEquals(2, fixtures.photoRow("user_photos", last.id)["display_order"])
        assertEquals(1, fixtures.photoRow("user_photos", middle.id)["display_order"], "the removed row keeps its position too")
        assertEquals(firstBefore, fixtures.photoRow("user_photos", first.id))
        assertEquals(lastBefore, fixtures.photoRow("user_photos", last.id))
    }

    // ---- T-21-19: concurrency ----

    @Test
    fun `two concurrent removals of one photo produce one audit row and one notice`() {
        val user = users.registerVerifiedUser("race-owner@example.com")
        val photo = fixtures.seedUserPhoto(user.id)
        sent.clear()
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val futures = (1..2).map {
                pool.submit<String> {
                    start.await()
                    remove("user", photo.id).andExpect(status().isOk).andReturn().response.contentAsString
                }
            }
            start.countDown()
            val bodies = futures.map { objectMapper.readTree(it.get(60, TimeUnit.SECONDS)) }

            assertEquals(1, bodies.count { it["applied"].asBoolean() }, "exactly one request applied the removal")
        } finally {
            pool.shutdownNow()
        }
        assertEquals("REMOVED", fixtures.photoRow("user_photos", photo.id)["status"])
        assertEquals(1, photoAudit())
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(5)).untilAsserted {
            assertEquals(1, emailsTo(user).size, "exactly one notice")
        }
    }

    // ---- T-21-17 style: the actor is the principal ----

    @Test
    fun `an adminId in the body is ignored and the principal is stored`() {
        val user = users.registerVerifiedUser("actor-owner@example.com")
        val photo = fixtures.seedUserPhoto(user.id)
        val other = UUID.randomUUID()

        remove("user", photo.id, removeBody() + mapOf("adminId" to other.toString(), "removedByAdminId" to other.toString()))
            .andExpect(status().isOk)

        assertEquals(acting.admin.id.toString(), fixtures.photoRow("user_photos", photo.id)["removed_by_admin_id"].toString())
        assertEquals(acting.admin.id.toString(), fixtures.auditRows("PHOTO_REMOVED").single()["actor_admin_id"].toString())
    }
}
