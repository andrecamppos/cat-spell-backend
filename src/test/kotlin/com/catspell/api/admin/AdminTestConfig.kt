package com.catspell.api.admin

import com.catspell.api.admin.account.AdminRepository
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpSecretCipher
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.session.AdminSessionRepository
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Anchor of every admin test clock. Its epoch second is divisible by 30, so TOTP step boundaries fall exactly on
 * the anchor and on multiples of 30 seconds after it.
 */
val ADMIN_TEST_ANCHOR: Instant = Instant.parse("2030-01-15T10:00:00Z")

/** A [Clock] tests can move. Thread-safe enough for tests: the instant is a single volatile reference. */
class MutableClock(private val anchor: Instant) : Clock() {

    @Volatile
    private var current: Instant = anchor

    fun set(instant: Instant) {
        current = instant
    }

    fun advance(by: Duration) {
        current = current.plus(by)
    }

    /** Back to the anchor; call from `@BeforeEach` so cached Spring contexts start every test at the same time. */
    fun reset() {
        current = anchor
    }

    override fun instant(): Instant = current

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this
}

/**
 * Import into a `@SpringBootTest` to replace the production [Clock] with a [MutableClock] and to get the shared
 * [AdminTestSupport] seeding helper. Test infrastructure only.
 */
@TestConfiguration
class AdminTestConfig {

    @Bean
    @Primary
    fun mutableClock(): MutableClock = MutableClock(ADMIN_TEST_ANCHOR)

    @Bean
    fun adminTestSupport(
        clock: MutableClock,
        adminRepository: AdminRepository,
        adminSessionRepository: AdminSessionRepository,
        adminJwtService: AdminJwtService,
        adminPasswordService: AdminPasswordService,
        totpSecretCipher: TotpSecretCipher,
        totpService: TotpService
    ): AdminTestSupport = AdminTestSupport(
        clock, adminRepository, adminSessionRepository, adminJwtService, adminPasswordService, totpSecretCipher,
        totpService
    )
}
