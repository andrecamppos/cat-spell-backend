package com.catspell.api.moderation.sanction

import com.catspell.api.moderation.model.BlockRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.InteractionPolicy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class InteractionPolicyTest {

    private val gate = mockk<AccountAccessGate>()
    private val blockRepository = mockk<BlockRepository>()
    private val policy = InteractionPolicy(gate, blockRepository)

    private val viewer = UUID.randomUUID()
    private val target = UUID.randomUUID()

    private fun stub(viewerRestricted: Boolean, targetRestricted: Boolean, blocked: Boolean) {
        every { gate.isRestricted(viewer) } returns viewerRestricted
        every { gate.isRestricted(target) } returns targetRestricted
        every { blockRepository.existsBlockBetween(viewer, target) } returns blocked
    }

    @Test
    fun `isHidden follows the truth table of viewer restricted target restricted and blocked`() {
        for (viewerRestricted in listOf(false, true)) {
            for (targetRestricted in listOf(false, true)) {
                for (blocked in listOf(false, true)) {
                    stub(viewerRestricted, targetRestricted, blocked)
                    val expected = viewerRestricted || targetRestricted || blocked
                    assertEquals(
                        expected,
                        policy.isHidden(viewer, target),
                        "viewerRestricted=$viewerRestricted targetRestricted=$targetRestricted blocked=$blocked"
                    )
                }
            }
        }
    }

    @Test
    fun `isHidden is false when nobody is restricted and no block exists`() {
        stub(viewerRestricted = false, targetRestricted = false, blocked = false)

        assertFalse(policy.isHidden(viewer, target))
    }

    @Test
    fun `isHidden does not run the block query when the target is restricted`() {
        stub(viewerRestricted = false, targetRestricted = true, blocked = false)

        assertTrue(policy.isHidden(viewer, target))

        verify(exactly = 0) { blockRepository.existsBlockBetween(any(), any()) }
    }

    @Test
    fun `isHidden does not run the block query when the viewer is restricted`() {
        stub(viewerRestricted = true, targetRestricted = false, blocked = false)

        assertTrue(policy.isHidden(viewer, target))

        verify(exactly = 0) { blockRepository.existsBlockBetween(any(), any()) }
    }

    @Test
    fun `isRestricted and restrictedAmong delegate to the gate`() {
        val ids = listOf(viewer, target)
        every { gate.isRestricted(viewer) } returns true
        every { gate.restrictedAmong(ids) } returns setOf(target)

        assertTrue(policy.isRestricted(viewer))
        assertEquals(setOf(target), policy.restrictedAmong(ids))
    }
}
