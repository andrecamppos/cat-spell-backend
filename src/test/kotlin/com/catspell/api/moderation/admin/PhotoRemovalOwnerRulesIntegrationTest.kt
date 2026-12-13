package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.every
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * PHOTO-04 / ADM-04 / D-13, D-16: what the OWNER of a moderated photo can still do. A removed photo is evidence, so the
 * owner can never delete, confirm or reorder it; it frees its slot under the photo cap (REMOVED never counts, PENDING
 * does) and keeps its stored display position (no renumbering). Photos are seeded straight into the database and removed
 * through the real admin route. Not @Transactional.
 *
 * Quarantine is asynchronous and flips `quarantine_state`, so every row comparison here excludes that one column.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class PhotoRemovalOwnerRulesIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        acting = support.authenticated("owner-rules-ops@example.com")
        clearMocks(emailSender, pushSendService)
        every { emailSender.send(any()) } returns EmailResult(EmailSendStatus.SUCCESS)
    }

    // ---- helpers ----

    private fun adminRemove(type: String, photoId: UUID) {
        val body = mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "Explicit content")
        mockMvc.perform(
            post("/api/admin/photos/$type/$photoId/remove")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    private fun bearer(token: String) = "Bearer $token"

    /** A photo row without the one column the asynchronous quarantine is allowed to change. */
    private fun stable(table: String, id: UUID): Map<String, Any?> = fixtures.photoRow(table, id) - "quarantine_state"

    private fun statusOf(table: String, id: UUID): String = fixtures.photoRow(table, id)["status"] as String

    private fun displayOrder(table: String, id: UUID): Int = (fixtures.photoRow(table, id)["display_order"] as Number).toInt()

    private fun uploadUrl(path: String, token: String): ResultActions =
        mockMvc.perform(
            post(path).header("Authorization", bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("contentType" to "image/jpeg", "fileName" to "photo.jpg")))
        )

    private fun reorder(path: String, token: String, ids: List<UUID>): ResultActions =
        mockMvc.perform(
            put(path).header("Authorization", bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(mapOf("photoIds" to ids.map { it.toString() })))
        )

    /** The listed photos as id to displayOrder, in response order. */
    private fun listed(path: String, token: String): List<Pair<UUID, Int>> {
        val body = mockMvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk)
            .andReturn().response.contentAsString
        val array = objectMapper.readTree(body)
        return (0 until array.size()).map { UUID.fromString(array[it]["id"].asText()) to array[it]["displayOrder"].asInt() }
    }

    private fun userPhotos(userId: UUID, status: String, count: Int, firstOrder: Int = 0) =
        (0 until count).map { fixtures.seedUserPhoto(userId, status = status, displayOrder = firstOrder + it) }

    private fun removedUserPhotos(userId: UUID, count: Int, firstOrder: Int = 0) =
        (0 until count).map {
            fixtures.seedUserPhoto(
                userId, status = "REMOVED", displayOrder = firstOrder + it,
                removedAt = Instant.parse("2026-12-01T10:00:00Z"), quarantineState = "DONE"
            )
        }

    // ---- tracer: user photo ----

    @Test
    fun `tracer - the owner cannot delete or confirm a removed user photo and the list hides it`() {
        val owner = users.registerVerifiedUser("rules-tracer@example.com")
        val first = fixtures.seedUserPhoto(owner.id, displayOrder = 0)
        val second = fixtures.seedUserPhoto(owner.id, displayOrder = 1)

        adminRemove("user", first.id)
        val removedRow = stable("user_photos", first.id)
        assertEquals("REMOVED", removedRow["status"])

        assertEquals(listOf(second.id to 1), listed("/api/profile/photos", owner.token), "only the survivor is listed, at its stored position")

        mockMvc.perform(delete("/api/profile/photos/${first.id}").header("Authorization", bearer(owner.token)))
            .andExpect(status().isNotFound)
        assertEquals(removedRow, stable("user_photos", first.id), "the removed row, its keys and removal data are untouched")

        val confirm = mockMvc.perform(post("/api/profile/photos/${first.id}/confirm").header("Authorization", bearer(owner.token)))
            .andReturn().response.status
        assertTrue(confirm in 400..499, "confirm of a removed photo is refused, was $confirm")
        assertEquals(removedRow, stable("user_photos", first.id), "confirm changed nothing")
        assertEquals("REMOVED", statusOf("user_photos", first.id))
    }

    @Test
    fun `an owner delete of an active photo renumbers the visible photos and leaves a removed row where it was`() {
        val owner = users.registerVerifiedUser("rules-renumber@example.com")
        val a = fixtures.seedUserPhoto(owner.id, displayOrder = 0)
        val b = fixtures.seedUserPhoto(owner.id, displayOrder = 1)
        val c = fixtures.seedUserPhoto(owner.id, displayOrder = 2)
        adminRemove("user", b.id)
        val removedRow = stable("user_photos", b.id)

        mockMvc.perform(delete("/api/profile/photos/${a.id}").header("Authorization", bearer(owner.token)))
            .andExpect(status().isNoContent)

        assertEquals(removedRow, stable("user_photos", b.id), "the removed row keeps its stored position and everything else")
        assertEquals(1, displayOrder("user_photos", b.id))
        assertEquals(listOf(c.id to 0), listed("/api/profile/photos", owner.token), "the survivor is renumbered as before")
    }

    @Test
    fun `reorder naming a removed photo is a 400 and the exact active ids are accepted without touching the removed position`() {
        val owner = users.registerVerifiedUser("rules-reorder@example.com")
        val a = fixtures.seedUserPhoto(owner.id, displayOrder = 0)
        val b = fixtures.seedUserPhoto(owner.id, displayOrder = 1)
        val c = fixtures.seedUserPhoto(owner.id, displayOrder = 2)
        adminRemove("user", b.id)
        val removedRow = stable("user_photos", b.id)

        reorder("/api/profile/photos/reorder", owner.token, listOf(c.id, b.id, a.id)).andExpect(status().isBadRequest)
        assertEquals(0, displayOrder("user_photos", a.id), "a rejected reorder moves nothing")
        assertEquals(2, displayOrder("user_photos", c.id))

        reorder("/api/profile/photos/reorder", owner.token, listOf(c.id, a.id)).andExpect(status().isOk)
        assertEquals(0, displayOrder("user_photos", c.id))
        assertEquals(1, displayOrder("user_photos", a.id))
        assertEquals(removedRow, stable("user_photos", b.id), "the removed row's stored position is untouched")
        assertEquals(listOf(c.id to 0, a.id to 1), listed("/api/profile/photos", owner.token))
    }

    @Test
    fun `the user photo cap counts active and pending photos only and a removal frees exactly one slot`() {
        val owner = users.registerVerifiedUser("rules-cap@example.com")
        val seeded = userPhotos(owner.id, "ACTIVE", 6)
        val path = "/api/profile/photos/upload-url"

        uploadUrl(path, owner.token).andExpect(status().isBadRequest)

        adminRemove("user", seeded.first().id)
        uploadUrl(path, owner.token).andExpect(status().isOk)
        uploadUrl(path, owner.token).andExpect(status().isBadRequest)
    }

    @Test
    fun `five active plus one pending photo is at the cap and removing an active one frees the slot`() {
        val owner = users.registerVerifiedUser("rules-cap-pending@example.com")
        val active = userPhotos(owner.id, "ACTIVE", 5)
        fixtures.seedUserPhoto(owner.id, status = "PENDING", displayOrder = 5)
        val path = "/api/profile/photos/upload-url"

        uploadUrl(path, owner.token).andExpect(status().isBadRequest)

        adminRemove("user", active.first().id)
        uploadUrl(path, owner.token).andExpect(status().isOk)
    }

    @Test
    fun `removed photos never count toward the cap`() {
        val owner = users.registerVerifiedUser("rules-cap-removed@example.com")
        removedUserPhotos(owner.id, 6)

        uploadUrl("/api/profile/photos/upload-url", owner.token).andExpect(status().isOk)
    }

    // ---- cat photos ----

    private data class CatOwner(val token: String, val userId: UUID, val catId: UUID)

    private fun catOwner(email: String, catCount: Int = 1): List<CatOwner> {
        val user = users.registerVerifiedUser(email)
        users.createProfile(user.token, "Owner", "FEMALE")
        return (1..catCount).map { CatOwner(user.token, user.id, UUID.fromString(users.createCat(user.token, "Cat$it"))) }
    }

    private fun catPhotos(catId: UUID, status: String, count: Int, firstOrder: Int = 0) =
        (0 until count).map { fixtures.seedCatPhoto(catId, status = status, displayOrder = firstOrder + it) }

    private fun removedCatPhotos(catId: UUID, count: Int) =
        (0 until count).map {
            fixtures.seedCatPhoto(
                catId, status = "REMOVED", displayOrder = it,
                removedAt = Instant.parse("2026-12-01T10:00:00Z"), quarantineState = "DONE"
            )
        }

    @Test
    fun `the owner cannot delete or confirm a removed cat photo and the list hides it`() {
        val (owner) = catOwner("rules-cat-tracer@example.com")
        val first = fixtures.seedCatPhoto(owner.catId, displayOrder = 0)
        val second = fixtures.seedCatPhoto(owner.catId, displayOrder = 1)
        val base = "/api/cats/${owner.catId}/photos"

        adminRemove("cat", first.id)
        val removedRow = stable("cat_photos", first.id)
        assertEquals("REMOVED", removedRow["status"])
        assertEquals(listOf(second.id to 1), listed(base, owner.token), "only the survivor is listed, at its stored position")

        mockMvc.perform(delete("$base/${first.id}").header("Authorization", bearer(owner.token))).andExpect(status().isNotFound)
        assertEquals(removedRow, stable("cat_photos", first.id), "the removed row, its keys and removal data are untouched")

        val confirm = mockMvc.perform(post("$base/${first.id}/confirm").header("Authorization", bearer(owner.token)))
            .andReturn().response.status
        assertTrue(confirm in 400..499, "confirm of a removed cat photo is refused, was $confirm")
        assertEquals(removedRow, stable("cat_photos", first.id), "confirm changed nothing")
    }

    @Test
    fun `an owner delete of an active cat photo renumbers the visible photos and leaves a removed sibling in place`() {
        val (owner) = catOwner("rules-cat-renumber@example.com")
        val a = fixtures.seedCatPhoto(owner.catId, displayOrder = 0)
        val b = fixtures.seedCatPhoto(owner.catId, displayOrder = 1)
        val c = fixtures.seedCatPhoto(owner.catId, displayOrder = 2)
        adminRemove("cat", b.id)
        val removedRow = stable("cat_photos", b.id)

        mockMvc.perform(delete("/api/cats/${owner.catId}/photos/${a.id}").header("Authorization", bearer(owner.token)))
            .andExpect(status().isNoContent)

        assertEquals(removedRow, stable("cat_photos", b.id), "the removed row keeps its stored position and everything else")
        assertEquals(listOf(c.id to 0), listed("/api/cats/${owner.catId}/photos", owner.token))
    }

    @Test
    fun `cat reorder naming a removed photo is a 400 and the exact active ids are accepted`() {
        val (owner) = catOwner("rules-cat-reorder@example.com")
        val a = fixtures.seedCatPhoto(owner.catId, displayOrder = 0)
        val b = fixtures.seedCatPhoto(owner.catId, displayOrder = 1)
        val c = fixtures.seedCatPhoto(owner.catId, displayOrder = 2)
        adminRemove("cat", b.id)
        val removedRow = stable("cat_photos", b.id)
        val path = "/api/cats/${owner.catId}/photos/reorder"

        reorder(path, owner.token, listOf(c.id, b.id, a.id)).andExpect(status().isBadRequest)
        assertEquals(0, displayOrder("cat_photos", a.id), "a rejected reorder moves nothing")

        reorder(path, owner.token, listOf(c.id, a.id)).andExpect(status().isOk)
        assertEquals(0, displayOrder("cat_photos", c.id))
        assertEquals(1, displayOrder("cat_photos", a.id))
        assertEquals(removedRow, stable("cat_photos", b.id), "the removed row's stored position is untouched")
    }

    @Test
    fun `the cat photo cap counts active and pending photos only and a removal frees exactly one slot`() {
        val (owner) = catOwner("rules-cat-cap@example.com")
        val seeded = catPhotos(owner.catId, "ACTIVE", 10)
        val path = "/api/cats/${owner.catId}/photos/upload-url"

        uploadUrl(path, owner.token).andExpect(status().isBadRequest)

        adminRemove("cat", seeded.first().id)
        uploadUrl(path, owner.token).andExpect(status().isOk)
        uploadUrl(path, owner.token).andExpect(status().isBadRequest)
    }

    @Test
    fun `nine active plus one pending cat photo is at the cap and removed cat photos never count`() {
        val (capped) = catOwner("rules-cat-cap-pending@example.com")
        val active = catPhotos(capped.catId, "ACTIVE", 9)
        fixtures.seedCatPhoto(capped.catId, status = "PENDING", displayOrder = 9)
        val cappedPath = "/api/cats/${capped.catId}/photos/upload-url"

        uploadUrl(cappedPath, capped.token).andExpect(status().isBadRequest)
        adminRemove("cat", active.first().id)
        uploadUrl(cappedPath, capped.token).andExpect(status().isOk)

        val (empty) = catOwner("rules-cat-cap-removed@example.com")
        removedCatPhotos(empty.catId, 10)
        uploadUrl("/api/cats/${empty.catId}/photos/upload-url", empty.token).andExpect(status().isOk)
    }

    @Test
    fun `another user cannot delete a removed cat photo and a photo of another cat is a 404 under the wrong cat`() {
        val (catX, catY) = catOwner("rules-cat-owner@example.com", catCount = 2)
        val other = users.registerVerifiedUser("rules-cat-other@example.com")
        val photo = fixtures.seedCatPhoto(catX.catId)
        adminRemove("cat", photo.id)
        val removedRow = stable("cat_photos", photo.id)

        mockMvc.perform(delete("/api/cats/${catX.catId}/photos/${photo.id}").header("Authorization", bearer(other.token)))
            .andExpect(status().isNotFound)
        mockMvc.perform(delete("/api/cats/${catY.catId}/photos/${photo.id}").header("Authorization", bearer(catY.token)))
            .andExpect(status().isNotFound)
        assertEquals(removedRow, stable("cat_photos", photo.id))

        val live = fixtures.seedCatPhoto(catX.catId, displayOrder = 5)
        mockMvc.perform(delete("/api/cats/${catY.catId}/photos/${live.id}").header("Authorization", bearer(catY.token)))
            .andExpect(status().isNotFound)
        assertEquals("ACTIVE", statusOf("cat_photos", live.id), "a photo of cat X is not reachable under cat Y")
    }

    @Test
    fun `another user cannot delete a removed photo either`() {
        val owner = users.registerVerifiedUser("rules-owner@example.com")
        val other = users.registerVerifiedUser("rules-other@example.com")
        val photo = fixtures.seedUserPhoto(owner.id)
        adminRemove("user", photo.id)
        val removedRow = stable("user_photos", photo.id)

        mockMvc.perform(delete("/api/profile/photos/${photo.id}").header("Authorization", bearer(other.token)))
            .andExpect(status().isNotFound)
        assertEquals(removedRow, stable("user_photos", photo.id))
    }
}
