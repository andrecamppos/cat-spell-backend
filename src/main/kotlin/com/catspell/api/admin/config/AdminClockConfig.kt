package com.catspell.api.admin.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * Single source of "now" for the admin identity and audit code. Services take a [Clock] instead of calling
 * `Instant.now()` so tests can pin time with a `@Primary` Clock bean (no conditional annotation here on purpose).
 */
@Configuration
class AdminClockConfig {

    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
