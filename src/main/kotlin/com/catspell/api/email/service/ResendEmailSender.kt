package com.catspell.api.email.service

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Sends email through the Resend HTTP API (https://resend.com/docs/api-reference/emails/send-email).
 * Connect and request timeouts are bounded so a stalled provider can't hang callers
 * (the waitlist convert relies on this).
 */
@Component
@ConditionalOnProperty(name = ["email.enabled"], havingValue = "true")
class ResendEmailSender(
    @Value("\${email.resend.api-key:}") private val apiKey: String,
    @Value("\${email.from:}") private val from: String,
    @Value("\${email.resend.base-url:https://api.resend.com}") private val baseUrl: String,
    @Value("\${email.resend.timeout-ms:5000}") private val timeoutMs: Long
) : EmailSender {

    private val log = LoggerFactory.getLogger(ResendEmailSender::class.java)

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(timeoutMs))
        .build()

    init {
        require(apiKey.isNotBlank()) { "RESEND_API_KEY must be set when EMAIL_ENABLED=true" }
        require(from.isNotBlank()) { "EMAIL_FROM must be set when EMAIL_ENABLED=true" }
    }

    override fun send(message: EmailMessage): EmailResult {
        val body = """{"from":${json(from)},"to":[${json(message.to)}],""" +
            """"subject":${json(message.subject)},"html":${json(message.htmlBody)},"text":${json(message.textBody)}}"""
        val request = HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/emails"))
            .timeout(Duration.ofMillis(timeoutMs))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() in 200..299) {
                EmailResult(EmailSendStatus.SUCCESS, messageId = ID_REGEX.find(response.body())?.groupValues?.get(1))
            } else {
                // Never log the address or body: they carry single-use auth tokens.
                log.warn("Resend rejected email: status={}", response.statusCode())
                EmailResult(EmailSendStatus.ERROR, errorDetail = "HTTP ${response.statusCode()}")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            EmailResult(EmailSendStatus.ERROR, errorDetail = "interrupted")
        } catch (e: Exception) {
            log.warn("Resend send failed: {}", e.javaClass.simpleName)
            EmailResult(EmailSendStatus.ERROR, errorDetail = e.javaClass.simpleName)
        }
    }

    private fun json(value: String): String {
        val sb = StringBuilder("\"")
        for (c in value) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private companion object {
        val ID_REGEX = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")
    }
}
