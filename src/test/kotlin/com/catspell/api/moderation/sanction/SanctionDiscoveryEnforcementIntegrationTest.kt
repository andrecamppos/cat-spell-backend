package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.discovery.model.SwipeRequest
import com.catspell.api.discovery.service.DiscoveryService
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BlockService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID

/**
 * SANC-04, the profile and swipe half: a sanctioned target answers exactly what an absent one answers (D-05, D-08), the
 * guard runs before the duplicate-swipe check, and nothing about the sanction is observable from the response. Not
 * @Transactional: the gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionDiscoveryEnforcementIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var discoveryService: DiscoveryService
    @Autowired lateinit var blockService: BlockService
    @Autowired lateinit var clock: Clock

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    // ---- raw route helpers (the status is asserted by the caller) ----

    private fun ownerProfile(token: String, catId: String): MvcResult =
        mockMvc.perform(get("/api/discovery/cats/$catId/owner").header("Authorization", "Bearer $token")).andReturn()

    private fun userProfile(token: String, userId: UUID): MvcResult =
        mockMvc.perform(get("/api/discovery/users/$userId/profile").header("Authorization", "Bearer $token")).andReturn()

    private fun swipeCatRaw(token: String, catId: String, action: String = "LIKE"): MvcResult = swipeRaw(token, mapOf("catId" to catId, "action" to action))

    private fun swipeUserRaw(token: String, userId: UUID, action: String = "LIKE"): MvcResult =
        swipeRaw(token, mapOf("targetUserId" to userId.toString(), "action" to action))

    private fun swipeRaw(token: String, body: Map<String, String>): MvcResult =
        mockMvc.perform(
            post("/api/discovery/swipe").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andReturn()

    /** The response body as a map without the per-request `instance` path, so two bodies can be compared for equality. */
    private fun comparableBody(result: MvcResult): Map<*, *> {
        val body = objectMapper.readValue(result.response.contentAsString, Map::class.java).toMutableMap()
        body.remove("instance")
        return body
    }

    private fun assertSameAsAbsent(label: String, actual: MvcResult, absent: MvcResult) {
        assertEquals(404, actual.response.status, "$label: status")
        assertEquals(404, absent.response.status, "$label: the absent control is a 404 too")
        assertEquals(comparableBody(absent), comparableBody(actual), "$label: body must equal the absent-resource body")
    }

    private fun swipeCount(swiper: UUID, target: UUID): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM swipes WHERE swiper_id = ? AND target_user_id = ?", Int::class.java, swiper, target) ?: 0

    private fun matchCount(): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM matches", Int::class.java) ?: 0

    private fun uniquePair(tag: String): Triple<SanctionTestSupport.TestUser, SanctionTestSupport.TestUser, SanctionTestSupport.TestUser> = Triple(
        support.setupUser("sd-r-$tag@example.com", "SdR$tag", "FEMALE", "SdRCat$tag"),
        support.setupUser("sd-s-$tag@example.com", "SdS$tag", "MALE", "SdSCat$tag"),
        support.setupUser("sd-c-$tag@example.com", "SdC$tag", "MALE", "SdCCat$tag")
    )

    // ---- (a) cat owner-profile route ----

    @Test
    fun `owner-profile of a suspended or banned owner is the same 404 as a nonexistent cat and a healthy owner still answers 200`() {
        val (r, s, control) = uniquePair("a")
        val ban = support.setupUser("sd-ban-a@example.com", "SdBanA", "MALE", "SdBanCatA")

        assertEquals(200, ownerProfile(r.token, s.catId!!).response.status, "visible before the sanction")
        actions.suspend(s.id)
        actions.ban(ban.id)

        val absent = ownerProfile(r.token, UUID.randomUUID().toString())
        assertSameAsAbsent("suspended owner", ownerProfile(r.token, s.catId!!), absent)
        assertSameAsAbsent("banned owner", ownerProfile(r.token, ban.catId!!), absent)
        assertEquals("Cat not found", comparableBody(ownerProfile(r.token, s.catId!!))["detail"])
        assertEquals(200, ownerProfile(r.token, control.catId!!).response.status, "the control owner still answers 200")
    }

    // ---- (b) user-profile route ----

    @Test
    fun `user-profile of a suspended or banned user is the same 404 as a nonexistent user and a healthy user still answers 200`() {
        val (r, s, control) = uniquePair("b")
        val ban = support.setupUser("sd-ban-b@example.com", "SdBanB", "MALE", "SdBanCatB")

        assertEquals(200, userProfile(r.token, s.id).response.status, "visible before the sanction")
        actions.suspend(s.id)
        actions.ban(ban.id)

        val absent = userProfile(r.token, UUID.randomUUID())
        assertSameAsAbsent("suspended user", userProfile(r.token, s.id), absent)
        assertSameAsAbsent("banned user", userProfile(r.token, ban.id), absent)
        assertEquals("User profile not found", comparableBody(userProfile(r.token, s.id))["detail"])
        assertEquals(200, userProfile(r.token, control.id).response.status, "the control user still answers 200")
    }

    // ---- (c) swipe by cat and by user ----

    @Test
    fun `swiping a suspended or banned target answers 404 with the original messages and stores nothing`() {
        val (r, s, _) = uniquePair("c")
        val ban = support.setupUser("sd-ban-c@example.com", "SdBanC", "MALE", "SdBanCatC")
        actions.suspend(s.id)
        actions.ban(ban.id)

        val byCat = swipeCatRaw(r.token, s.catId!!)
        assertEquals(404, byCat.response.status)
        assertEquals("Cat not found", comparableBody(byCat)["detail"])
        val byCatBan = swipeCatRaw(r.token, ban.catId!!)
        assertEquals(404, byCatBan.response.status)
        assertEquals("Cat not found", comparableBody(byCatBan)["detail"])

        val byUser = swipeUserRaw(r.token, s.id)
        assertEquals(404, byUser.response.status)
        assertEquals("User not found", comparableBody(byUser)["detail"])
        val byUserBan = swipeUserRaw(r.token, ban.id)
        assertEquals(404, byUserBan.response.status)
        assertEquals("User not found", comparableBody(byUserBan)["detail"])

        assertEquals(0, swipeCount(r.id, s.id), "no swipe row for the suspended target")
        assertEquals(0, swipeCount(r.id, ban.id), "no swipe row for the banned target")
    }

    // ---- (d) ordering: guard before the duplicate check ----

    @Test
    fun `a repeated swipe on a now restricted target is 404 not 409 and 409 returns once the sanction is lifted`() {
        val (r, s, _) = uniquePair("d")
        assertEquals(200, swipeCatRaw(r.token, s.catId!!).response.status, "first swipe lands")

        actions.suspend(s.id)
        assertEquals(404, swipeCatRaw(r.token, s.catId!!).response.status, "restricted target: 404, never 409")

        actions.lift(s.id)
        assertEquals(409, swipeCatRaw(r.token, s.catId!!).response.status, "guard released: the duplicate rule is back")
    }

    @Test
    fun `a repeated user swipe on a now restricted target is 404 not 409 and 409 returns once the sanction is lifted`() {
        val (r, s, _) = uniquePair("d2")
        assertEquals(200, swipeUserRaw(r.token, s.id).response.status, "first swipe lands")

        actions.ban(s.id)
        assertEquals(404, swipeUserRaw(r.token, s.id).response.status, "restricted target: 404, never 409")

        actions.lift(s.id)
        assertEquals(409, swipeUserRaw(r.token, s.id).response.status, "guard released: the duplicate rule is back")
    }

    // ---- (e) no match through a restricted target ----

    @Test
    fun `a restricted target cannot complete a match through the reverse like`() {
        val (r, s, _) = uniquePair("e")
        support.swipeCat(s.token, r.catId!!)
        assertEquals(0, matchCount())

        actions.suspend(s.id)
        val result = swipeCatRaw(r.token, s.catId!!)

        assertEquals(404, result.response.status)
        assertEquals(0, matchCount(), "no matches row")
        assertEquals(0, swipeCount(r.id, s.id), "no swipe row")
    }

    // ---- (f) restoration after expiry and lift ----

    @Test
    fun `profile and swipe routes answer normally after the suspension expires or is lifted with no data change`() {
        val (r, expired, _) = uniquePair("f")
        val lifted = support.setupUser("sd-lifted-f@example.com", "SdLiftedF", "MALE", "SdLiftedCatF")
        actions.suspend(expired.id)
        actions.suspend(lifted.id)
        assertEquals(404, ownerProfile(r.token, expired.catId!!).response.status)
        assertEquals(404, userProfile(r.token, lifted.id).response.status)

        actions.expire(expired.id)
        actions.lift(lifted.id)

        assertEquals(200, ownerProfile(r.token, expired.catId!!).response.status)
        assertEquals(200, userProfile(r.token, expired.id).response.status)
        assertEquals(200, ownerProfile(r.token, lifted.catId!!).response.status)
        assertEquals(200, userProfile(r.token, lifted.id).response.status)
        assertEquals(200, swipeCatRaw(r.token, expired.catId!!).response.status)
        assertEquals(200, swipeUserRaw(r.token, lifted.id).response.status)
        assertEquals(1, swipeCount(r.id, expired.id))
        assertEquals(1, swipeCount(r.id, lifted.id))
    }

    // ---- (g) viewer side defence in depth ----

    @Test
    fun `a restricted viewer is refused at the service level with the same not-found answer`() {
        val (r, s, _) = uniquePair("g")
        actions.suspend(r.id)

        assertThrows<ResourceNotFoundException> { discoveryService.getOwnerProfile(r.id, UUID.fromString(s.catId!!)) }
        assertThrows<ResourceNotFoundException> { discoveryService.getUserProfile(r.id, s.id) }
        assertThrows<ResourceNotFoundException> {
            discoveryService.swipe(r.id, SwipeRequest(catId = UUID.fromString(s.catId!!), action = "LIKE"))
        }
        assertThrows<ResourceNotFoundException> {
            discoveryService.swipe(r.id, SwipeRequest(targetUserId = s.id, action = "LIKE"))
        }
        assertEquals(0, swipeCount(r.id, s.id), "nothing stored for a restricted viewer")
    }

    // ---- (h) a plain block is unchanged ----

    @Test
    fun `a plain block still yields the same 404s after the rewiring from BlockService`() {
        val (r, s, _) = uniquePair("h")
        blockService.block(r.id, s.id)

        assertSameAsAbsent("blocked owner", ownerProfile(r.token, s.catId!!), ownerProfile(r.token, UUID.randomUUID().toString()))
        assertSameAsAbsent("blocked user", userProfile(r.token, s.id), userProfile(r.token, UUID.randomUUID()))
        assertEquals(404, swipeCatRaw(r.token, s.catId!!).response.status)
        assertEquals(404, swipeUserRaw(r.token, s.id).response.status)
        // The other direction of the block is hidden too.
        assertEquals(404, ownerProfile(s.token, r.catId!!).response.status)
        assertTrue(swipeCount(r.id, s.id) == 0)
    }
}
