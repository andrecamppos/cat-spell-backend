package com.catspell.api.email.service

import org.slf4j.LoggerFactory

data class EmailMessage(
    val to: String,
    val subject: String,
    val htmlBody: String,
    val textBody: String
)

enum class EmailSendStatus { SUCCESS, ERROR }

data class EmailResult(
    val status: EmailSendStatus,
    val messageId: String? = null,
    val errorDetail: String? = null
)

interface EmailSender {
    fun send(message: EmailMessage): EmailResult
}

private val deliveryLog = LoggerFactory.getLogger("com.catspell.api.email.delivery")

/**
 * Sends [message] and logs a warning when the provider didn't accept it, so a failed delivery is never silent.
 * The caller's response is deliberately unaffected (the enumeration-safe auth flows must not reveal failures).
 * Logs only [kind] and the provider's error detail (an HTTP status or exception type) — never the address or body,
 * which carry single-use auth tokens.
 */
fun EmailSender.sendLogged(message: EmailMessage, kind: String): EmailResult {
    val result = try {
        send(message)
    } catch (e: Exception) {
        EmailResult(EmailSendStatus.ERROR, errorDetail = e.javaClass.simpleName)
    }
    if (result.status != EmailSendStatus.SUCCESS) {
        deliveryLog.warn("Email delivery failed: kind={} detail={}", kind, result.errorDetail)
    }
    return result
}
