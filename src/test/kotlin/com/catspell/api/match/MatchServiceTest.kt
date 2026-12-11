package com.catspell.api.match

import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.cat.model.CatProfileRepository
import com.catspell.api.chat.model.MessageRepository
import com.catspell.api.discovery.model.SwipeRepository
import com.catspell.api.match.model.Match
import com.catspell.api.match.model.MatchRepository
import com.catspell.api.match.service.MatchService
import com.catspell.api.common.exception.ResourceNotFoundException
import com.catspell.api.moderation.service.InteractionPolicy
import com.catspell.api.profile.model.UserPhotoRepository
import com.catspell.api.profile.model.UserProfileRepository
import com.catspell.api.push.event.MatchCreatedEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.util.UUID

/**
 * Unit tests for the duplicate-match notification-suppression contract (T-9-08): a
 * [MatchCreatedEvent] must be published only on a genuinely new match, never on the
 * existing-match return path or the duplicate-key race fallback.
 */
class MatchServiceTest {

    private val matchRepository = mockk<MatchRepository>()
    private val userRepository = mockk<UserRepository>(relaxed = true)
    private val userProfileRepository = mockk<UserProfileRepository>()
    private val userPhotoRepository = mockk<UserPhotoRepository>()
    private val catProfileRepository = mockk<CatProfileRepository>()
    private val catPhotoRepository = mockk<CatPhotoRepository>()
    private val swipeRepository = mockk<SwipeRepository>(relaxed = true)
    private val messageRepository = mockk<MessageRepository>(relaxed = true)
    private val eventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)

    private val interactionPolicy = mockk<InteractionPolicy>(relaxed = true).apply {
        every { restrictedAmong(any()) } returns emptySet()
        every { isHidden(any(), any()) } returns false
    }

    private val service = MatchService(
        matchRepository,
        userRepository,
        userProfileRepository,
        userPhotoRepository,
        catProfileRepository,
        catPhotoRepository,
        swipeRepository,
        messageRepository,
        eventPublisher,
        interactionPolicy
    )

    private fun savedMatch(id: UUID): Match =
        Match(user1 = mockk(), user2 = mockk()).apply { this.id = id }

    @Test
    fun `createMatch publishes MatchCreatedEvent exactly once on a genuinely new match`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val u1 = if (a < b) a else b
        val u2 = if (a < b) b else a
        val matchId = UUID.randomUUID()

        every { matchRepository.findByUserPair(u1, u2) } returns null
        every { userRepository.getReferenceById(any<UUID>()) } returns mockk<User>()
        every { matchRepository.save(any()) } returns savedMatch(matchId)

        val eventSlot = slot<MatchCreatedEvent>()
        every { eventPublisher.publishEvent(capture(eventSlot)) } returns Unit

        service.createMatch(a, b)

        verify(exactly = 1) { eventPublisher.publishEvent(any<MatchCreatedEvent>()) }
        assertEquals(matchId, eventSlot.captured.matchId)
        assertEquals(u1, eventSlot.captured.userId1)
        assertEquals(u2, eventSlot.captured.userId2)
        verify(exactly = 0) { messageRepository.markAllDeliveredForMatch(any()) }
    }

    @Test
    fun `createMatch does not publish when the match already exists`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val u1 = if (a < b) a else b
        val u2 = if (a < b) b else a

        every { matchRepository.findByUserPair(u1, u2) } returns savedMatch(UUID.randomUUID())

        service.createMatch(a, b)

        verify(exactly = 0) { eventPublisher.publishEvent(any<MatchCreatedEvent>()) }
        verify(exactly = 0) { matchRepository.save(any()) }
        verify(exactly = 0) { messageRepository.markAllDeliveredForMatch(any()) }
    }

    @Test
    fun `createMatch reactivating an ended match marks its undelivered messages delivered before publishing`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val u1 = if (a < b) a else b
        val u2 = if (a < b) b else a
        val id = UUID.randomUUID()
        val existing = savedMatch(id).apply {
            endedAt = Instant.now()
            endedReason = "UNMATCH"
        }

        every { matchRepository.findByUserPair(u1, u2) } returns existing
        every { matchRepository.save(any()) } returns existing

        service.createMatch(a, b)

        verifyOrder {
            messageRepository.markAllDeliveredForMatch(id)
            eventPublisher.publishEvent(any<MatchCreatedEvent>())
        }
        verify(exactly = 1) { messageRepository.markAllDeliveredForMatch(any()) }
        assertNull(existing.endedAt, "reactivated match is active again")
    }

    @Test
    fun `re-swiping the same pair publishes only once across two calls`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val u1 = if (a < b) a else b
        val u2 = if (a < b) b else a
        val existing = savedMatch(UUID.randomUUID())

        // First call: no existing match -> save -> publish. Second call (swapped order):
        // existing match found -> early return, no publish.
        every { matchRepository.findByUserPair(u1, u2) } returnsMany listOf(null, existing)
        every { userRepository.getReferenceById(any<UUID>()) } returns mockk<User>()
        every { matchRepository.save(any()) } returns existing

        service.createMatch(a, b)
        service.createMatch(b, a)

        verify(exactly = 1) { eventPublisher.publishEvent(any<MatchCreatedEvent>()) }
    }

    @Test
    fun `createMatch does not publish on the duplicate-key race fallback`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val u1 = if (a < b) a else b
        val u2 = if (a < b) b else a

        // A concurrent insert won the race: our pre-check saw no match, but the save
        // violates the unique constraint and we fall back to re-reading the winner's row.
        every { matchRepository.findByUserPair(u1, u2) } returnsMany listOf(null, savedMatch(UUID.randomUUID()))
        every { userRepository.getReferenceById(any<UUID>()) } returns mockk<User>()
        every { matchRepository.save(any()) } throws DataIntegrityViolationException("duplicate key")

        service.createMatch(a, b)

        verify(exactly = 0) { eventPublisher.publishEvent(any<MatchCreatedEvent>()) }
    }

    private fun matchWith(me: UUID, other: UUID): Match =
        Match(
            user1 = mockk<User> { every { id } returns me },
            user2 = mockk<User> { every { id } returns other }
        ).apply { id = UUID.randomUUID() }

    @Test
    fun `getMatches drops a match whose other participant is restricted and keeps the order`() {
        val me = UUID.randomUUID()
        val kept1 = UUID.randomUUID()
        val dropped = UUID.randomUUID()
        val kept2 = UUID.randomUUID()
        val m1 = matchWith(me, kept1)
        val m2 = matchWith(me, dropped)
        val m3 = matchWith(me, kept2)
        every { matchRepository.findByUser1IdOrUser2Id(me) } returns listOf(m1, m2, m3)
        every { interactionPolicy.restrictedAmong(setOf(kept1, dropped, kept2)) } returns setOf(dropped)
        every { userProfileRepository.findByUserId(any()) } returns null
        every { userPhotoRepository.findByUserIdOrderByDisplayOrderAsc(any()) } returns emptyList()
        every { catProfileRepository.findByUserId(any()) } returns emptyList()

        val result = service.getMatches(me)

        assertEquals(listOf(m1.id, m3.id), result.matches.map { it.matchId })
        verify(exactly = 1) { interactionPolicy.restrictedAmong(any()) }
    }

    @Test
    fun `unmatch of a hidden pair throws not found and has no side effect`() {
        val me = UUID.randomUUID()
        val other = UUID.randomUUID()
        every { interactionPolicy.isHidden(me, other) } returns true

        val ex = assertThrows<ResourceNotFoundException> { service.unmatch(me, other) }

        assertEquals("Match not found", ex.message)
        verify(exactly = 0) { swipeRepository.deleteSwipesBetween(any(), any()) }
        verify(exactly = 0) { matchRepository.save(any()) }
    }
}
