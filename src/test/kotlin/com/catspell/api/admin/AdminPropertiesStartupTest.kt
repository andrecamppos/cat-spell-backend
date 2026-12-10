package com.catspell.api.admin

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.auth.AdminPasswordService
import com.catspell.api.admin.auth.TotpSecretCipher
import com.catspell.api.admin.auth.TotpService
import com.catspell.api.admin.config.AdminBeansConfig
import com.catspell.api.admin.config.AdminClockConfig
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.common.security.ClientIpResolver
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.mock.web.MockHttpServletRequest
import java.util.Base64

/**
 * Fail-fast startup rules for `app.admin.jwt-secret` and `app.admin.totp-encryption-key` (D-01): a weak, malformed or
 * missing key stops the application with a fixed message that never echoes the value. Plain JUnit +
 * ApplicationContextRunner, no Testcontainers.
 */
class AdminPropertiesStartupTest {

    private val userSecret = b64(ByteArray(64) { 7 })
    private val goodAdminSecret = b64(ByteArray(64) { 9 })
    private val goodAesKey = b64(ByteArray(32) { 5 })

    private val runner = ApplicationContextRunner()
        .withUserConfiguration(AdminBeansConfig::class.java, AdminJwtService::class.java, AdminClockConfig::class.java)

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun rootCause(error: Throwable): Throwable {
        var current = error
        while (current.cause != null && current.cause !== current) {
            current = current.cause!!
        }
        return current
    }

    private fun props(adminSecret: String = goodAdminSecret, aesKey: String = goodAesKey, jwtSecret: String = userSecret) =
        arrayOf(
            "jwt.secret=$jwtSecret",
            "app.admin.jwt-secret=$adminSecret",
            "app.admin.totp-encryption-key=$aesKey"
        )

    private fun assertFailsWith(message: String, secretText: String, vararg properties: String) {
        runner.withPropertyValues(*properties).run { context ->
            assertThat(context).hasFailed()
            val root = rootCause(requireNotNull(context.startupFailure))
            assertThat(root.message).isEqualTo(message)
            if (secretText.isNotEmpty()) assertThat(root.message).doesNotContain(secretText)
        }
    }

    @Test
    fun `valid properties start the context and expose the admin beans`() {
        runner.withPropertyValues(*props()).run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context).hasSingleBean(AdminJwtService::class.java)
            assertThat(context).hasSingleBean(TotpService::class.java)
            assertThat(context).hasSingleBean(TotpSecretCipher::class.java)
            assertThat(context).hasSingleBean(AdminPasswordService::class.java)
        }
    }

    @Test
    fun `blank admin jwt secret fails startup`() {
        assertFailsWith("app.admin.jwt-secret is required", "", *props(adminSecret = ""))
    }

    @Test
    fun `non base64 admin jwt secret fails startup without echoing it`() {
        val bad = "not-base64-secret-value!!"
        assertFailsWith("app.admin.jwt-secret must be valid base64", bad, *props(adminSecret = bad))
    }

    @Test
    fun `63 byte admin jwt secret fails startup without echoing it`() {
        val short = b64(ByteArray(63) { 1 })
        assertFailsWith("app.admin.jwt-secret must decode to at least 64 bytes", short, *props(adminSecret = short))
    }

    @Test
    fun `admin jwt secret equal to the user jwt secret fails startup without echoing it`() {
        assertFailsWith(
            "app.admin.jwt-secret must differ from jwt.secret", userSecret, *props(adminSecret = userSecret)
        )
    }

    @Test
    fun `aes key of wrong size, blank or malformed fails startup without echoing it`() {
        val expected = "app.admin.totp-encryption-key must decode to exactly 32 bytes"
        val keys = listOf(b64(ByteArray(31) { 3 }), b64(ByteArray(33) { 3 }), "", "not-base64-key-value!!")
        for (key in keys) {
            assertFailsWith(expected, key, *props(aesKey = key))
        }
    }

    @Test
    fun `request meta uses the trusted client ip and truncates the user agent`() {
        val resolver = AdminRequestMetaResolver(ClientIpResolver(setOf("127.0.0.1")))

        val untrusted = MockHttpServletRequest().apply {
            remoteAddr = "203.0.113.9"
            addHeader("X-Forwarded-For", "198.51.100.77")
            addHeader("User-Agent", "u".repeat(600))
        }
        val meta = resolver.from(untrusted)
        assertThat(meta.ip).isEqualTo("203.0.113.9")
        assertThat(meta.userAgent).hasSize(512)

        val trusted = MockHttpServletRequest().apply {
            remoteAddr = "127.0.0.1"
            addHeader("X-Forwarded-For", "198.51.100.77")
        }
        val trustedMeta = resolver.from(trusted)
        assertThat(trustedMeta.ip).isEqualTo("198.51.100.77")
        assertThat(trustedMeta.userAgent).isNull()
    }
}
