package com.catspell.api.moderation.admin

import com.catspell.api.moderation.service.ModerationAppealContact
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/**
 * Fail-fast startup rule for `app.moderation.appeal-email` (D-10): a blank, malformed or missing address stops the
 * application and the failure never echoes the supplied value. Plain JUnit + ApplicationContextRunner.
 */
class ModerationPropertiesStartupTest {

    private val runner = ApplicationContextRunner().withUserConfiguration(ModerationAppealContact::class.java)

    private fun rootCause(error: Throwable): Throwable {
        var current = error
        while (current.cause != null && current.cause !== current) current = current.cause!!
        return current
    }

    @Test
    fun `a valid address starts the context and exposes the bean`() {
        runner.withPropertyValues("app.moderation.appeal-email=appeals@catspell.example").run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context.getBean(ModerationAppealContact::class.java).email).isEqualTo("appeals@catspell.example")
        }
    }

    @Test
    fun `a blank address fails startup`() {
        for (blank in listOf("", "   ")) {
            runner.withPropertyValues("app.moderation.appeal-email=$blank").run { context ->
                assertThat(context).hasFailed()
                assertThat(rootCause(requireNotNull(context.startupFailure)).message)
                    .isEqualTo("app.moderation.appeal-email is required")
            }
        }
    }

    @Test
    fun `an address without an at sign fails startup without echoing the value`() {
        val bad = "support-desk-not-an-address"
        runner.withPropertyValues("app.moderation.appeal-email=$bad").run { context ->
            assertThat(context).hasFailed()
            val message = rootCause(requireNotNull(context.startupFailure)).message
            assertThat(message).isEqualTo("app.moderation.appeal-email must be an email address")
            assertThat(message).doesNotContain(bad)
        }
    }

    @Test
    fun `a missing property fails startup`() {
        runner.run { context ->
            assertThat(context).hasFailed()
            assertThat(rootCause(requireNotNull(context.startupFailure)).message)
                .contains("app.moderation.appeal-email")
        }
    }
}
