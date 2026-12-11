package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.RefreshToken
import com.catspell.api.auth.model.RefreshTokenRepository
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Enforcement core integration tests (SANC-02, SANC-03, SANC-05, SANC-06). Not @Transactional on purpose: the gate
 * eviction runs AFTER_COMMIT, which never fires inside a test-managed transaction.
 */
@SpringBootTest
class SanctionServiceIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var refreshTokenRepository: RefreshTokenRepository
    @Autowired lateinit var userSanctionRepository: UserSanctionRepository

    private val adminId: UUID = UUID.randomUUID()

    private fun newUser(): User = userRepository.save(User(email = "u-${UUID.randomUUID()}@example.com", passwordHash = "x"))

    private fun newToken(user: User): RefreshToken = refreshTokenRepository.save(
        RefreshToken(user = user, token = UUID.randomUUID().toString(), expiresAt = Instant.now().plus(7, ChronoUnit.DAYS))
    )

    private fun inOneHour(): Instant = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS)

    @Test
    fun `suspend is visible to the gate as soon as the call returns even when absence was cached`() {
        val user = newUser()
        assertNull(gate.restrictionOf(user.id!!))
        val endsAt = inOneHour()

        sanctionService.suspend(user.id!!, adminId, endsAt, SanctionReasonCode.HARASSMENT)

        val restriction = gate.restrictionOf(user.id!!)
        assertNotNull(restriction)
        assertEquals(SanctionType.SUSPENSION, restriction!!.type)
        assertEquals(SanctionReasonCode.HARASSMENT, restriction.reasonCode)
        assertEquals(endsAt, restriction.endsAt!!.truncatedTo(ChronoUnit.MILLIS))
    }

    @Test
    fun `suspend revokes every refresh token of the user and no other user's tokens`() {
        val target = newUser()
        val other = newUser()
        val targetTokens = listOf(newToken(target), newToken(target))
        val otherToken = newToken(other)

        sanctionService.suspend(target.id!!, adminId, inOneHour(), SanctionReasonCode.SPAM)

        targetTokens.forEach { assertTrue(refreshTokenRepository.findById(it.id!!).get().revoked) }
        assertEquals(false, refreshTokenRepository.findById(otherToken.id!!).get().revoked)
    }

    @Test
    fun `suspend with an end instant that is not in the future is rejected and changes nothing`() {
        val user = newUser()
        assertNull(gate.restrictionOf(user.id!!))

        assertThrows<IllegalArgumentException> {
            sanctionService.suspend(user.id!!, adminId, Instant.now().minusSeconds(1), SanctionReasonCode.SPAM)
        }

        assertEquals(0, userSanctionRepository.count())
        assertNull(gate.restrictionOf(user.id!!))
    }

    @Test
    fun `suspend with reason text over 1000 characters is rejected`() {
        val user = newUser()

        assertThrows<IllegalArgumentException> {
            sanctionService.suspend(user.id!!, adminId, inOneHour(), SanctionReasonCode.SPAM, reasonText = "x".repeat(1001))
        }

        assertEquals(0, userSanctionRepository.count())
    }

    @Test
    fun `two suspensions append two rows and the gate reports the later end`() {
        val user = newUser()
        val sooner = inOneHour()
        val later = sooner.plus(2, ChronoUnit.HOURS)

        sanctionService.suspend(user.id!!, adminId, later, SanctionReasonCode.SPAM)
        sanctionService.suspend(user.id!!, adminId, sooner, SanctionReasonCode.HARASSMENT)

        assertEquals(2, userSanctionRepository.count())
        assertEquals(later, gate.restrictionOf(user.id!!)!!.endsAt!!.truncatedTo(ChronoUnit.MILLIS))
    }
}
