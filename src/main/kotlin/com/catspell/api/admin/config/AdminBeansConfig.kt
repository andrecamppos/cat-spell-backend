package com.catspell.api.admin.config

import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpSecretCipher
import com.catspell.api.admin.auth.TotpService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * Registers the plain admin primitives as beans. The AES key is validated while the bean is built, so a blank,
 * malformed or wrongly sized `app.admin.totp-encryption-key` stops startup with a fixed message that never contains
 * the key. No password encoder bean is declared here: the one in `SecurityConfig` must remain the only
 * `PasswordEncoder` for by-type injection, and [AdminPasswordService] keeps its own private encoder.
 */
@Configuration
class AdminBeansConfig {

    @Bean
    fun totpService(clock: Clock): TotpService = TotpService(clock)

    @Bean
    fun totpSecretCipher(@Value("\${app.admin.totp-encryption-key:}") key: String): TotpSecretCipher =
        TotpSecretCipher.fromBase64(key)

    @Bean
    fun adminPasswordService(): AdminPasswordService = AdminPasswordService()
}
