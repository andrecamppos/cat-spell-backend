package com.catspell.api.moderation.admin

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.chat.model.SendMessageRequest
import com.catspell.api.chat.service.ChatService
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.push.service.PushSendService
import io.mockk.clearMocks
import io.mockk.every
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * PHOTO-04 / D-13 / D-16: once an admin removes a photo, none of its keys (original, thumbnail, medium) appears in any
 * user-facing response, and the first remaining ACTIVE photo is the one shown, with no renumbering. Every scan fetches the
 * raw response body and has a positive control: the same body contained the key before the removal, and contains the
 * surviving photo's key after it, so an empty or failing response cannot pass for "hidden". Assertions use database state
 * and API responses only, never storage (the quarantine may or may not have moved the objects yet). Not @Transactional.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class, ModerationNoticeTestConfig::class)
class AdminPhotoVisibilityIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var emailSender: EmailSender
    @Autowired lateinit var pushSendService: PushSendService
    @Autowired lateinit var chatService: ChatService

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var acting: AdminSeed

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        acting = support.authenticated("visibility-ops@example.com")
        clearMocks(emailSender, pushSendService)
        every { emailSender.send(any()) } returns EmailResult(EmailSendStatus.SUCCESS)
    }

    // ---- helpers ----

    /** A cat owner with two real user photos (orders 0 and 1) and two real cat photos (orders 0 and 1). */
    private class Owner(
        val user: SanctionTestSupport.TestUser,
        val catId: UUID,
        val firstUser: ModerationTestSupport.SeededPhoto,
        val secondUser: ModerationTestSupport.SeededPhoto,
        val firstCat: ModerationTestSupport.SeededPhoto,
        val secondCat: ModerationTestSupport.SeededPhoto
    )

    private fun ownerWithTwoPhotos(email: String, name: String): Owner {
        val user = users.setupUser(email, name, "FEMALE", "${name}Cat")
        val catId = UUID.fromString(requireNotNull(user.catId))
        val firstUser = fixtures.latestUserPhoto(user.id)
        val firstCat = fixtures.latestCatPhoto(catId)
        users.addUserPhoto(user.token)
        users.addCatPhoto(user.token, requireNotNull(user.catId))
        return Owner(user, catId, firstUser, fixtures.latestUserPhoto(user.id), firstCat, fixtures.latestCatPhoto(catId))
    }

    private fun adminRemove(type: String, photoId: UUID) {
        val body = mapOf("reasonCode" to "INAPPROPRIATE_CONTENT", "reason" to "Explicit content")
        mockMvc.perform(
            post("/api/admin/photos/$type/$photoId/remove")
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    /** The raw response body of an authenticated GET, 200 required. */
    private fun body(path: String, token: String, pageSize: Boolean = false): String {
        val request = get(path).header("Authorization", "Bearer $token")
        if (pageSize) request.param("pageSize", "50")
        return mockMvc.perform(request).andExpect(status().isOk).andReturn().response.contentAsString
    }

    private fun feed(token: String) = body("/api/discovery/feed", token, pageSize = true)

    /** The three storage keys of one photo row, as an array ready to spread into a varargs assertion. */
    private fun keysOf(table: String, photo: ModerationTestSupport.SeededPhoto): Array<String> {
        val row = fixtures.photoRow(table, photo.id)
        return arrayOf(row["s3_key"] as String, row["thumbnail_s3_key"] as String, row["medium_s3_key"] as String)
    }

    private fun displayOrder(table: String, id: UUID): Int = (fixtures.photoRow(table, id)["display_order"] as Number).toInt()

    private fun card(feedBody: String, userId: UUID): JsonNode {
        val cards = objectMapper.readTree(feedBody)["cards"]
        return (0 until cards.size()).map { cards[it] }.single { it["userId"].asText() == userId.toString() }
    }

    // ---- feed, owner profile, user profile and the owner's own lists ----

    @Test
    fun `tracer - a removed user photo and a removed cat photo vanish from the feed, both profiles and the owner's lists`() {
        val a = ownerWithTwoPhotos("vis-a@example.com", "VisA")
        val b = users.setupUser("vis-b@example.com", "VisB", "MALE", "VisBCat")
        val removedUser = keysOf("user_photos", a.firstUser)
        val removedCat = keysOf("cat_photos", a.firstCat)
        val ownerPath = "/api/discovery/cats/${a.catId}/owner"
        val userPath = "/api/discovery/users/${a.user.id}/profile"
        val ownUserList = "/api/profile/photos"
        val ownCatList = "/api/cats/${a.catId}/photos"

        // positive controls: before the removal every scan contains the keys
        assertThat(feed(b.token)).contains(removedUser[1], removedUser[2], removedCat[1], removedCat[2])
        assertThat(body(ownerPath, b.token)).contains(removedUser[0], removedUser[1])
        assertThat(body(userPath, b.token)).contains(removedUser[0], removedUser[1])
        assertThat(body(ownUserList, a.user.token)).contains(removedUser[0], removedUser[1])
        assertThat(body(ownCatList, a.user.token)).contains(removedCat[0], removedCat[1])

        adminRemove("user", a.firstUser.id)
        adminRemove("cat", a.firstCat.id)

        val feedAfter = feed(b.token)
        assertThat(feedAfter).doesNotContain(*removedUser)
        assertThat(feedAfter).doesNotContain(*removedCat)
        assertThat(feedAfter).contains(a.secondUser.thumbnailKey!!, a.secondCat.thumbnailKey!!)

        val ownerAfter = body(ownerPath, b.token)
        assertThat(ownerAfter).doesNotContain(*removedUser)
        assertThat(ownerAfter).contains(a.secondUser.thumbnailKey!!)

        val userAfter = body(userPath, b.token)
        assertThat(userAfter).doesNotContain(*removedUser)
        assertThat(userAfter).contains(a.secondUser.thumbnailKey!!)

        val ownUserAfter = body(ownUserList, a.user.token)
        assertThat(ownUserAfter).doesNotContain(*removedUser)
        assertThat(ownUserAfter).contains(a.secondUser.thumbnailKey!!)

        val ownCatAfter = body(ownCatList, a.user.token)
        assertThat(ownCatAfter).doesNotContain(*removedCat)
        assertThat(ownCatAfter).contains(a.secondCat.thumbnailKey!!)

        // D-16: the next ACTIVE photo is primary and nothing was renumbered
        assertEquals(1, displayOrder("user_photos", a.secondUser.id))
        assertEquals(1, displayOrder("cat_photos", a.secondCat.id))
        val shown = card(feedAfter, a.user.id)
        assertEquals(a.secondUser.thumbnailKey, shown["userPhotoThumbnail"].asText())
        assertEquals(a.secondUser.mediumKey, shown["userPhotoMedium"].asText())
        assertEquals(a.secondCat.thumbnailKey, shown["catPhotoThumbnail"].asText())
        assertEquals(a.secondCat.mediumKey, shown["catPhotoMedium"].asText())
    }

    @Test
    fun `removing a non-primary photo leaves the feed card on the first photo`() {
        val a = ownerWithTwoPhotos("vis-np-a@example.com", "VisNpA")
        val b = users.setupUser("vis-np-b@example.com", "VisNpB", "MALE", "VisNpBCat")
        val removedUser = keysOf("user_photos", a.secondUser)
        val removedCat = keysOf("cat_photos", a.secondCat)

        adminRemove("user", a.secondUser.id)
        adminRemove("cat", a.secondCat.id)

        val after = feed(b.token)
        assertThat(after).doesNotContain(*removedUser)
        assertThat(after).doesNotContain(*removedCat)
        assertThat(after).contains(a.firstUser.thumbnailKey!!, a.firstCat.thumbnailKey!!)
        val shown = card(after, a.user.id)
        assertEquals(a.firstUser.thumbnailKey, shown["userPhotoThumbnail"].asText())
        assertEquals(a.firstCat.thumbnailKey, shown["catPhotoThumbnail"].asText())
        assertEquals(0, displayOrder("user_photos", a.firstUser.id))
        assertEquals(0, displayOrder("cat_photos", a.firstCat.id))
    }

    // ---- matches and conversations ----

    @Test
    fun `a removed photo disappears from the matches list and the conversations list`() {
        val a = ownerWithTwoPhotos("vis-m-a@example.com", "VisMA")
        val b = users.setupUser("vis-m-b@example.com", "VisMB", "MALE", "VisMBCat")
        val matchId = users.matchPair(a.user, b)
        chatService.sendMessage(a.user.id, SendMessageRequest(matchId = matchId, content = "hi"))
        val removedUser = keysOf("user_photos", a.firstUser)
        val removedCat = keysOf("cat_photos", a.firstCat)

        // positive controls
        val matchesBefore = body("/api/matches", b.token)
        assertThat(matchesBefore).contains(removedUser[1], removedCat[1])
        val conversationsBefore = body("/api/conversations", b.token)
        assertThat(conversationsBefore).contains(removedUser[1], removedCat[1])

        adminRemove("user", a.firstUser.id)
        adminRemove("cat", a.firstCat.id)

        val matchesAfter = body("/api/matches", b.token)
        assertThat(matchesAfter).doesNotContain(*removedUser)
        assertThat(matchesAfter).doesNotContain(*removedCat)
        assertThat(matchesAfter).contains(a.secondUser.thumbnailKey!!, a.secondCat.thumbnailKey!!)

        val conversationsAfter = body("/api/conversations", b.token)
        assertThat(conversationsAfter).doesNotContain(*removedUser)
        assertThat(conversationsAfter).doesNotContain(*removedCat)
        assertThat(conversationsAfter).contains(a.secondUser.thumbnailKey!!, a.secondCat.thumbnailKey!!)
    }

    // ---- blocks ----

    @Test
    fun `a removed photo disappears from the blocks list and the next active photo is shown`() {
        val a = ownerWithTwoPhotos("vis-bl-a@example.com", "VisBlA")
        val b = users.setupUser("vis-bl-b@example.com", "VisBlB", "MALE", "VisBlBCat")
        mockMvc.perform(post("/api/blocks/${a.user.id}").header("Authorization", "Bearer ${b.token}"))
            .andExpect(status().isNoContent)
        val removedUser = keysOf("user_photos", a.firstUser)

        assertThat(body("/api/blocks", b.token)).contains(removedUser[1])

        adminRemove("user", a.firstUser.id)

        val after = body("/api/blocks", b.token)
        assertThat(after).doesNotContain(*removedUser)
        assertThat(after).contains(a.secondUser.thumbnailKey!!)
    }

    // ---- last photo (eligibility) ----

    @Test
    fun `a user whose only photo is removed leaves the feed and shows no photos`() {
        val b = users.setupUser("vis-l-b@example.com", "VisLB", "MALE", "VisLBCat")
        val e = users.setupHumanUser("vis-l-e@example.com", "VisLE", "FEMALE")
        val onlyPhoto = fixtures.latestUserPhoto(e.id)
        val removed = keysOf("user_photos", onlyPhoto)
        val profilePath = "/api/discovery/users/${e.id}/profile"

        assertEquals("HUMAN", users.feedCardTypes(b.token)[e.id], "positive control: E is served before the removal")
        assertThat(feed(b.token)).contains(removed[1])
        assertThat(body(profilePath, b.token)).contains(removed[1])

        adminRemove("user", onlyPhoto.id)

        assertEquals(null, users.feedCardTypes(b.token)[e.id], "E is no longer eligible for the feed")
        val feedAfter = feed(b.token)
        assertThat(feedAfter).doesNotContain(*removed)
        val profileAfter = body(profilePath, b.token)
        assertThat(profileAfter).doesNotContain(*removed)
        assertEquals(0, objectMapper.readTree(profileAfter)["photos"].size(), "the profile lists no photos")
    }

    @Test
    fun `a cat whose only photo is removed is never served as a cat card`() {
        val b = users.setupUser("vis-c-b@example.com", "VisCB", "MALE", "VisCBCat")
        val c = users.setupUser("vis-c-c@example.com", "VisCC", "FEMALE", "VisCCCat")
        val catId = UUID.fromString(requireNotNull(c.catId))
        val onlyCatPhoto = fixtures.latestCatPhoto(catId)
        val removed = keysOf("cat_photos", onlyCatPhoto)

        assertEquals("CAT", users.feedCardTypes(b.token)[c.id], "positive control: the cat is served before the removal")
        assertThat(feed(b.token)).contains(removed[1], removed[2])
        assertThat(body("/api/cats/$catId/photos", c.token)).contains(removed[0])

        adminRemove("cat", onlyCatPhoto.id)

        val feedAfter = feed(b.token)
        assertThat(feedAfter).doesNotContain(*removed)
        assertEquals(false, users.feedCardTypes(b.token)[c.id] == "CAT", "never served as a CAT card without an active cat photo")
        assertThat(body("/api/cats/$catId/photos", c.token)).doesNotContain(*removed)
    }
}
