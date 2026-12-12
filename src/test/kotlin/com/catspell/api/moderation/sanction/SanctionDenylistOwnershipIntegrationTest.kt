package com.catspell.api.moderation.sanction

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.auth.model.User
import com.catspell.api.auth.model.UserRepository
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.BannedEmailService
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Per-sanction denylist ownership (WR-03, D-06, SANC-06). Two accounts whose emails normalize to one mailbox each own a
 * banned_emails row; lifting one ban must never release a mailbox another open ban still owns, in either lift order and
 * under a lift-versus-ban race. Not @Transactional: gate eviction is AFTER_COMMIT. Runs on the Hibernate test schema, so
 * the composite key comes from the @IdClass mapping; the partial open-BAN index is proven on the Flyway database only.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SanctionDenylistOwnershipIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var gate: AccountAccessGate
    @Autowired lateinit var bannedEmailService: BannedEmailService
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var clock: Clock

    private lateinit var support: SanctionTestSupport
    private lateinit var actions: SanctionActions

    @BeforeEach
    fun setUp() {
        support = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        actions = SanctionActions(sanctionService, gate, jdbcTemplate, clock)
    }

    private class Alias(val local: String) {
        val plain = "$local@example.com"
        val tagged = "$local+1@example.com"
        val third = "$local+2@Example.com"
    }

    private fun newAlias() = Alias("own-${UUID.randomUUID()}")

    private fun saveUser(email: String): User = userRepository.save(User(email = email, passwordHash = "x"))

    private fun rowsFor(hash: String): Int =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM banned_emails WHERE email_hash = ?", Int::class.java, hash)!!

    private fun owners(hash: String): List<UUID> =
        jdbcTemplate.queryForList("SELECT source_sanction_id FROM banned_emails WHERE email_hash = ?", UUID::class.java, hash)
            .filterNotNull()

    private fun registerCode(email: String): Pair<Int, String?> {
        val result = support.register(email)
        val body = result.response.contentAsString
        val code = if (body.isBlank()) null else objectMapper.readTree(body)["code"]?.asText()
        return result.response.status to code
    }

    private fun assertAllSpellingsDenied(alias: Alias, denied: Boolean) {
        listOf(alias.plain, alias.plain.uppercase(), alias.tagged, alias.third).forEach {
            assertEquals(denied, bannedEmailService.isDenied(it), "isDenied($it)")
        }
    }

    @Test
    fun `alias pair lifted first then second keeps the mailbox denied until the last ban is lifted`() {
        val alias = newAlias()
        val first = saveUser(alias.plain)
        val second = saveUser(alias.tagged)
        val hash = bannedEmailService.hash(alias.plain)

        val firstBan = actions.ban(first.id!!)
        val secondBan = actions.ban(second.id!!)
        assertEquals(setOf(firstBan.id, secondBan.id), owners(hash).toSet())
        assertEquals(2, rowsFor(hash))

        assertEquals(1, actions.lift(first.id!!))
        assertAllSpellingsDenied(alias, true)
        assertEquals(1, rowsFor(hash))
        assertEquals(listOf(secondBan.id), owners(hash))
        assertEquals(403, registerCode(alias.third).first)
        assertEquals("ACCOUNT_BANNED", registerCode(alias.third).second)

        assertEquals(1, actions.lift(second.id!!))
        assertAllSpellingsDenied(alias, false)
        assertEquals(0, rowsFor(hash))
        assertEquals(201, registerCode(alias.third).first)
    }

    @Test
    fun `alias pair lifted in the opposite order gives the symmetric result`() {
        val alias = newAlias()
        val first = saveUser(alias.plain)
        val second = saveUser(alias.tagged)
        val hash = bannedEmailService.hash(alias.plain)

        val firstBan = actions.ban(first.id!!)
        actions.ban(second.id!!)

        assertEquals(1, actions.lift(second.id!!))
        assertAllSpellingsDenied(alias, true)
        assertEquals(listOf(firstBan.id), owners(hash))
        assertEquals("ACCOUNT_BANNED", registerCode(alias.third).second)

        assertEquals(1, actions.lift(first.id!!))
        assertAllSpellingsDenied(alias, false)
        assertEquals(0, rowsFor(hash))
        assertEquals(201, registerCode(alias.third).first)
    }

    @Test
    fun `lifting a user with a suspension and a ban releases only the ban's row and a second lift returns 0`() {
        val alias = newAlias()
        val other = newAlias()
        val user = saveUser(alias.plain)
        val bystander = saveUser(other.plain)
        actions.suspend(user.id!!)
        actions.ban(user.id!!)
        val bystanderBan = actions.ban(bystander.id!!)
        val hash = bannedEmailService.hash(alias.plain)
        assertEquals(1, rowsFor(hash))

        assertEquals(2, actions.lift(user.id!!), "the suspension and the ban are both lifted")
        assertEquals(0, rowsFor(hash))
        assertFalse(bannedEmailService.isDenied(alias.plain))
        assertEquals(listOf(bystanderBan.id), owners(bannedEmailService.hash(other.plain)), "another mailbox is untouched")

        assertEquals(0, actions.lift(user.id!!), "a second lift lifts nothing")
    }

    @Test
    fun `releaseForSanction removes only its own rows and is idempotent`() {
        val email = "rel-${UUID.randomUUID()}@example.com"
        val hash = bannedEmailService.hash(email)
        val s1 = UUID.randomUUID()
        val s2 = UUID.randomUUID()
        bannedEmailService.deny(email, UUID.randomUUID(), s1)
        bannedEmailService.deny(email, UUID.randomUUID(), s2)
        assertEquals(2, rowsFor(hash))

        assertEquals(1, bannedEmailService.releaseForSanction(s1))
        assertTrue(bannedEmailService.isDenied(email))
        assertEquals(0, bannedEmailService.releaseForSanction(s1), "releasing the same sanction again releases nothing")
        assertEquals(0, bannedEmailService.releaseForSanction(UUID.randomUUID()), "an unknown sanction releases nothing")
        assertEquals(listOf(s2), owners(hash))
        assertTrue(bannedEmailService.isDenied(email))

        assertEquals(1, bannedEmailService.releaseForSanction(s2))
        assertFalse(bannedEmailService.isDenied(email))
        assertEquals(0, rowsFor(hash))
    }

    @Test
    fun `deny of one mailbox under the same sanction twice leaves one row`() {
        val email = "idem-${UUID.randomUUID()}@example.com"
        val hash = bannedEmailService.hash(email)
        val sanctionId = UUID.randomUUID()

        bannedEmailService.deny(email, UUID.randomUUID(), sanctionId)
        bannedEmailService.deny(email.uppercase(), UUID.randomUUID(), sanctionId)

        assertEquals(1, rowsFor(hash))
    }

    @Test
    fun `deny under two different sanctions leaves one row each`() {
        val local = "two-${UUID.randomUUID()}"
        val hash = bannedEmailService.hash("$local@example.com")

        bannedEmailService.deny("$local@example.com", UUID.randomUUID(), UUID.randomUUID())
        bannedEmailService.deny("$local+tag@example.com", UUID.randomUUID(), UUID.randomUUID())

        assertEquals(2, rowsFor(hash))
    }

    @Test
    fun `the denylist survives deleting every user row for both aliases`() {
        val alias = newAlias()
        val first = saveUser(alias.plain)
        val second = saveUser(alias.tagged)
        val hash = bannedEmailService.hash(alias.plain)
        actions.ban(first.id!!)
        actions.ban(second.id!!)

        jdbcTemplate.execute("TRUNCATE TABLE users CASCADE")

        assertTrue(bannedEmailService.isDenied(alias.plain))
        assertTrue(bannedEmailService.isDenied(alias.tagged))
        assertEquals(2, rowsFor(hash))
    }

    @Test
    fun `no plaintext address is ever stored in banned_emails`() {
        val alias = newAlias()
        actions.ban(saveUser(alias.plain).id!!)
        actions.ban(saveUser(alias.tagged).id!!)

        val leaked = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM banned_emails WHERE email_hash LIKE '%@%' OR email_hash LIKE ?",
            Int::class.java, "%${alias.local}%"
        )
        assertEquals(0, leaked)
    }

    @Test
    fun `a lift racing the ban of another owner never releases the second owner's mailbox`() {
        repeat(20) { round ->
            val alias = newAlias()
            val first = saveUser(alias.plain)
            val second = saveUser(alias.tagged)
            val hash = bannedEmailService.hash(alias.plain)
            actions.ban(first.id!!)

            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val lift = pool.submit { start.await(); actions.lift(first.id!!) }
                val ban = pool.submit { start.await(); actions.ban(second.id!!) }
                start.countDown()
                lift.get(30, TimeUnit.SECONDS)
                ban.get(30, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }

            assertTrue(bannedEmailService.isDenied(alias.plain), "round $round: the second owner's mailbox must stay denied")
            assertEquals(1, rowsFor(hash), "round $round: exactly the second ban's row remains")
        }
    }

    @Test
    fun `concurrent deny under two sanctions leaves two rows and under one sanction leaves one`() {
        val email = "conc-${UUID.randomUUID()}@example.com"
        val hash = bannedEmailService.hash(email)

        runConcurrently { bannedEmailService.deny(email, UUID.randomUUID(), UUID.randomUUID()) }
        assertEquals(2, rowsFor(hash), "two different sanctions each own a row")

        val sameEmail = "conc-${UUID.randomUUID()}@example.com"
        val sameHash = bannedEmailService.hash(sameEmail)
        val shared = UUID.randomUUID()
        runConcurrently { bannedEmailService.deny(sameEmail, UUID.randomUUID(), shared) }
        assertEquals(1, rowsFor(sameHash), "one sanction racing itself leaves one row without error")
        assertNotEquals(hash, sameHash)
    }

    private fun runConcurrently(block: () -> Unit) {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map { pool.submit { start.await(); block() } }
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}
