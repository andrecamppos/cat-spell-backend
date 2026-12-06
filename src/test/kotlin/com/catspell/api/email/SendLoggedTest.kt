package com.catspell.api.email

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailResult
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.EmailSender
import com.catspell.api.email.service.sendLogged
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

class SendLoggedTest {

    private val message = EmailMessage("someone@example.com", "subject", "<p>secret-token</p>", "secret-token")
    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger("com.catspell.api.email.delivery") as Logger

    @BeforeEach
    fun attach() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun detach() {
        logger.detachAppender(appender)
    }

    private fun sender(block: () -> EmailResult) = object : EmailSender {
        override fun send(message: EmailMessage) = block()
    }

    @Test
    fun `success is returned and nothing is logged`() {
        val result = sender { EmailResult(EmailSendStatus.SUCCESS, "id-1") }.sendLogged(message, "password-reset")

        assertThat(result.status).isEqualTo(EmailSendStatus.SUCCESS)
        assertThat(appender.list).isEmpty()
    }

    @Test
    fun `provider error logs a warning with kind and detail but no address or body`() {
        val result = sender { EmailResult(EmailSendStatus.ERROR, errorDetail = "HTTP 403") }
            .sendLogged(message, "email-verification")

        assertThat(result.status).isEqualTo(EmailSendStatus.ERROR)
        val event = appender.list.single()
        assertThat(event.level).isEqualTo(Level.WARN)
        assertThat(event.formattedMessage).contains("email-verification", "HTTP 403")
        assertThat(event.formattedMessage).doesNotContain("someone@example.com", "secret-token")
    }

    @Test
    fun `a throwing sender is converted to ERROR and logged without propagating`() {
        val result = sender { throw IllegalStateException("boom someone@example.com") }
            .sendLogged(message, "email-change")

        assertThat(result.status).isEqualTo(EmailSendStatus.ERROR)
        assertThat(result.errorDetail).isEqualTo("IllegalStateException")
        val event = appender.list.single()
        assertThat(event.formattedMessage).contains("email-change", "IllegalStateException")
        assertThat(event.formattedMessage).doesNotContain("someone@example.com")
    }
}
