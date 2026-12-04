package com.catspell.api.email

import com.catspell.api.email.service.EmailMessage
import com.catspell.api.email.service.EmailSendStatus
import com.catspell.api.email.service.LoggingEmailSender
import com.catspell.api.email.service.ResendEmailSender
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference

class ResendEmailSenderTest {

    private lateinit var server: HttpServer
    private val capturedAuth = AtomicReference<String?>()
    private val capturedBody = AtomicReference<String?>()
    private val capturedPath = AtomicReference<String?>()

    // Responder under test: status code + body, or a delay in ms before answering.
    @Volatile private var status = 200
    @Volatile private var responseBody = """{"id":"re-123"}"""
    @Volatile private var delayMs = 0L

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            capturedPath.set(exchange.requestURI.path)
            capturedAuth.set(exchange.requestHeaders.getFirst("Authorization"))
            capturedBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            if (delayMs > 0) Thread.sleep(delayMs)
            val bytes = responseBody.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    private fun baseUrl() = "http://127.0.0.1:${server.address.port}"

    private fun sender(timeoutMs: Long = 2000, baseUrl: String = baseUrl()) =
        ResendEmailSender("re_test_key", "Cat Spell <noreply@example.com>", baseUrl, timeoutMs)

    private fun message(
        subject: String = "Verify your email",
        html: String = "<p>link</p>",
        text: String = "link"
    ) = EmailMessage(to = "someone@example.com", subject = subject, htmlBody = html, textBody = text)

    @Test
    fun `2xx returns SUCCESS with the provider message id`() {
        val result = sender().send(message())

        assertThat(result.status).isEqualTo(EmailSendStatus.SUCCESS)
        assertThat(result.messageId).isEqualTo("re-123")
    }

    @Test
    fun `request posts to emails with bearer auth and the message fields`() {
        sender().send(message())

        assertThat(capturedPath.get()).isEqualTo("/emails")
        assertThat(capturedAuth.get()).isEqualTo("Bearer re_test_key")
        val body = capturedBody.get()!!
        assertThat(body).contains(""""from":"Cat Spell <noreply@example.com>"""")
        assertThat(body).contains(""""to":["someone@example.com"]""")
        assertThat(body).contains(""""subject":"Verify your email"""")
        assertThat(body).contains(""""html":"<p>link</p>"""")
        assertThat(body).contains(""""text":"link"""")
    }

    @Test
    fun `quotes backslashes newlines and control characters are JSON escaped`() {
        sender().send(message(subject = "He said \"hi\"", text = "a\\b\nc\td\u0001"))

        val body = capturedBody.get()!!
        assertThat(body).contains(""""subject":"He said \"hi\"""")
        assertThat(body).contains(""""text":"a\\b\nc\td\u0001"""")
    }

    @Test
    fun `non-2xx returns ERROR with the status and does not throw`() {
        status = 403
        responseBody = """{"message":"forbidden"}"""

        val result = sender().send(message())

        assertThat(result.status).isEqualTo(EmailSendStatus.ERROR)
        assertThat(result.errorDetail).isEqualTo("HTTP 403")
        assertThat(result.messageId).isNull()
    }

    @Test
    fun `server error returns ERROR`() {
        status = 500

        assertThat(sender().send(message()).status).isEqualTo(EmailSendStatus.ERROR)
    }

    @Test
    fun `slow provider times out and returns ERROR without hanging`() {
        delayMs = 3000

        val started = System.nanoTime()
        val result = sender(timeoutMs = 300).send(message())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(result.status).isEqualTo(EmailSendStatus.ERROR)
        assertThat(elapsedMs).isLessThan(2500)
    }

    @Test
    fun `unreachable provider returns ERROR without throwing`() {
        val closedPort = server.address.port
        server.stop(0)

        val result = sender(baseUrl = "http://127.0.0.1:$closedPort").send(message())

        assertThat(result.status).isEqualTo(EmailSendStatus.ERROR)
    }

    @Test
    fun `error detail never contains the recipient or body`() {
        status = 500
        responseBody = "someone@example.com secret-body"

        val result = sender().send(message())

        assertThat(result.errorDetail).doesNotContain("someone@example.com", "secret-body")
    }

    @Test
    fun `blank api key or from address fails construction`() {
        assertThatThrownBy { ResendEmailSender("", "a@b.com", "http://x", 1000) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("RESEND_API_KEY")
        assertThatThrownBy { ResendEmailSender("key", " ", "http://x", 1000) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("EMAIL_FROM")
    }

    @Test
    fun `resend sender selected only when email enabled`() {
        val runner = ApplicationContextRunner()
            .withUserConfiguration(LoggingEmailSender::class.java, ResendEmailSender::class.java)
            .withPropertyValues("email.resend.api-key=re_test", "email.from=a@b.com")

        runner.withPropertyValues("email.enabled=true").run { context ->
            assertThat(context).hasSingleBean(ResendEmailSender::class.java)
            assertThat(context).doesNotHaveBean(LoggingEmailSender::class.java)
        }
        runner.withPropertyValues("email.enabled=false").run { context ->
            assertThat(context).hasSingleBean(LoggingEmailSender::class.java)
            assertThat(context).doesNotHaveBean(ResendEmailSender::class.java)
        }
    }

    @Test
    fun `enabled with missing credentials fails context startup`() {
        ApplicationContextRunner()
            .withUserConfiguration(ResendEmailSender::class.java)
            .withPropertyValues("email.enabled=true")
            .run { context -> assertThat(context).hasFailed() }
    }
}
