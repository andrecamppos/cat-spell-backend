package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.discovery.model.SwipeRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * SANC-04, the feed half: the SQL twin of the gate in both UNION branches of findDiscoveryFeed (D-08). Not @Transactional:
 * the gate eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
@AutoConfigureMockMvc
class FeedSanctionPredicateIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var swipeRepository: SwipeRepository
    @Autowired lateinit var clock: Clock

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUpSupport() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    private fun feedPage(token: String, pageSize: Int, cursor: String? = null): JsonNode {
        val request = get("/api/discovery/feed").param("pageSize", pageSize.toString()).header("Authorization", "Bearer $token")
        if (cursor != null) request.param("cursor", cursor)
        val result = mockMvc.perform(request).andExpect(status().isOk).andReturn()
        return objectMapper.readTree(result.response.contentAsString)
    }

    private fun cardUserIds(page: JsonNode): List<UUID> {
        val cards = page["cards"]
        return (0 until cards.size()).map { UUID.fromString(cards[it]["userId"].asText()) }
    }

    private fun hasCursor(page: JsonNode): Boolean = page.has("cursor") && !page["cursor"].isNull

    @Test
    fun `feed presence equals not restricted by the gate for every sanction state across both card types`() {
        val requester = support.setupUser("fp-req@example.com", "FpReq", "FEMALE", "FpReqCat")
        val cSusp = support.setupUser("fp-c-susp@example.com", "FpCSusp", "MALE", "FpCatSusp")
        val cBan = support.setupUser("fp-c-ban@example.com", "FpCBan", "MALE", "FpCatBan")
        val cLifted = support.setupUser("fp-c-lifted@example.com", "FpCLifted", "MALE", "FpCatLifted")
        val cExpired = support.setupUser("fp-c-expired@example.com", "FpCExpired", "MALE", "FpCatExpired")
        val cOk = support.setupUser("fp-c-ok@example.com", "FpCOk", "MALE", "FpCatOk")
        val hSusp = support.setupHumanUser("fp-h-susp@example.com", "FpHSusp", "MALE")
        val hBan = support.setupHumanUser("fp-h-ban@example.com", "FpHBan", "MALE")
        val hOk = support.setupHumanUser("fp-h-ok@example.com", "FpHOk", "MALE")

        actions.suspend(cSusp.id)
        actions.ban(cBan.id)
        actions.suspend(cLifted.id)
        actions.lift(cLifted.id)
        actions.suspend(cExpired.id)
        actions.expire(cExpired.id)
        actions.suspend(hSusp.id)
        actions.ban(hBan.id)

        val targets = mapOf(
            "C-susp" to cSusp, "C-ban" to cBan, "C-lifted" to cLifted, "C-expired" to cExpired,
            "C-ok" to cOk, "H-susp" to hSusp, "H-ban" to hBan, "H-ok" to hOk
        )
        val feed = support.feedCardTypes(requester.token)

        targets.forEach { (label, user) ->
            val shown = user.id in feed
            assertEquals(!gate.isRestricted(user.id), shown, "$label: feed presence must equal NOT gate.isRestricted")
        }
        // Spot-check the expected truth so a gate and SQL that are both wrong cannot agree silently.
        assertEquals(setOf(cLifted.id, cExpired.id, cOk.id, hOk.id), feed.keys)
        assertEquals("CAT", feed[cOk.id])
        assertEquals("HUMAN", feed[hOk.id])
    }

    @Test
    fun `the suspension boundary is strict greater-than at the repository level`() {
        val requester = support.setupUser("fa-req@example.com", "FaReq", "FEMALE", "FaReqCat")
        val target = support.setupUser("fa-target@example.com", "FaTarget", "MALE", "FaTargetCat")
        val endsAt = Instant.now().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MILLIS)
        jdbcTemplate.update(
            """
            INSERT INTO user_sanctions (id, user_id, type, reason_code, starts_at, ends_at, created_by_admin_id)
            VALUES (?, ?, 'SUSPENSION', 'HARASSMENT', ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(), target.id, Timestamp.from(endsAt.minus(Duration.ofHours(2))), Timestamp.from(endsAt), actions.adminId
        )

        fun feedAt(now: Instant): Set<UUID> = swipeRepository.findDiscoveryFeed(
            requesterId = requester.id,
            lat = 40.7128,
            lng = -74.0060,
            maxDistanceMeters = 100_000_000.0,
            pageSize = 50,
            offset = 0,
            now = now
        ).map { it.getUserId() }.toSet()

        assertTrue(target.id in feedAt(endsAt), "now equal to ends_at: the suspension is over, the user is shown again")
        assertFalse(target.id in feedAt(endsAt.minusMillis(1)), "one millisecond before ends_at: the user is hidden")
        assertFalse(target.id in feedAt(endsAt.minus(Duration.ofHours(1))), "well inside the suspension: the user is hidden")
    }

    @Test
    fun `an all-restricted candidate set answers 200 with an empty cards array and no cursor`() {
        val requester = support.setupUser("fe-req@example.com", "FeReq", "FEMALE", "FeReqCat")
        val cat = support.setupUser("fe-cat@example.com", "FeCat", "MALE", "FeCatCat")
        val human = support.setupHumanUser("fe-human@example.com", "FeHuman", "MALE")
        assertEquals(setOf(cat.id, human.id), support.feedUserIds(requester.token), "both candidates visible before the sanctions")

        actions.suspend(cat.id)
        actions.ban(human.id)

        val page = feedPage(requester.token, 20)
        assertEquals(0, page["cards"].size())
        assertFalse(hasCursor(page), "no cursor when nothing is left")
    }

    @Test
    fun `walking the feed with a small page size returns exactly the unrestricted candidates without duplicates or gaps`() {
        val requester = support.setupUser("fg-req@example.com", "FgReq", "FEMALE", "FgReqCat")
        val healthy = listOf(
            support.setupUser("fg-ok1@example.com", "FgOk1", "MALE", "FgCatOk1"),
            support.setupUser("fg-ok2@example.com", "FgOk2", "MALE", "FgCatOk2"),
            support.setupHumanUser("fg-ok3@example.com", "FgOk3", "MALE"),
            support.setupHumanUser("fg-ok4@example.com", "FgOk4", "MALE"),
            support.setupHumanUser("fg-ok5@example.com", "FgOk5", "MALE")
        )
        val restricted = listOf(
            support.setupUser("fg-r1@example.com", "FgR1", "MALE", "FgCatR1"),
            support.setupUser("fg-r2@example.com", "FgR2", "MALE", "FgCatR2"),
            support.setupHumanUser("fg-r3@example.com", "FgR3", "MALE"),
            support.setupHumanUser("fg-r4@example.com", "FgR4", "MALE")
        )
        actions.suspend(restricted[0].id)
        actions.ban(restricted[1].id)
        actions.suspend(restricted[2].id)
        actions.ban(restricted[3].id)

        val collected = mutableListOf<UUID>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = feedPage(requester.token, 2, cursor)
            collected += cardUserIds(page)
            cursor = if (hasCursor(page)) {
                val raw = "${page["cursor"]["seed"].asDouble()},${page["cursor"]["offset"].asInt()}"
                Base64.getEncoder().encodeToString(raw.toByteArray())
            } else null
            pages++
        } while (cursor != null && pages < 10)

        assertEquals(healthy.size, collected.size, "no duplicates and no gaps")
        assertEquals(healthy.map { it.id }.toSet(), collected.toSet())
        assertTrue(collected.none { id -> restricted.any { it.id == id } }, "no restricted user on any page")
        assertEquals(3, pages, "five candidates at page size two is three pages, so the filter ran before LIMIT")
    }
}
