package com.catspell.api.email.service

import com.catspell.api.moderation.event.ModerationNoticeEvent
import com.catspell.api.moderation.event.NoticeKind
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils.htmlEscape

/**
 * Renders the email that tells a user about a moderation action (ADM-06). Subjects are fixed text per kind and never carry
 * user or admin text, so header injection through the reason is impossible. Every interpolated value in the HTML part is
 * HTML-escaped (the admin's free text is untrusted from the mail client's point of view); the text part uses raw strings.
 * Contains no link or URL other than the appeal email address, and nothing about a report or its author (D-09).
 *
 * The bodies are assembled line by line rather than with `trimIndent()` because the admin's free text may span several
 * lines, which would defeat indentation stripping of a raw-string template.
 */
@Component
class ModerationNoticeEmailRenderer {

    fun render(to: String, event: ModerationNoticeEvent, appealEmail: String): EmailMessage {
        val happened = happenedFor(event.kind)
        val until = event.endsAt?.toString()
        val reference = event.referenceId.toString()

        val html = buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html>")
            appendLine("  <body>")
            appendLine("    <p>${htmlEscape(happened)}</p>")
            if (until != null) appendLine("    <p>Your suspension ends at: ${htmlEscape(until)}</p>")
            appendLine("    <p><strong>Reason:</strong> ${htmlEscape(event.reasonLabel)}</p>")
            appendLine("    <p style=\"white-space: pre-wrap\">${htmlEscape(event.reasonText)}</p>")
            appendLine(
                "    <p>To contest this decision, email ${htmlEscape(appealEmail)} " +
                    "and quote reference ${htmlEscape(reference)}.</p>"
            )
            appendLine("  </body>")
            append("</html>")
        }

        val text = buildString {
            appendLine(happened)
            appendLine()
            if (until != null) {
                appendLine("Your suspension ends at: $until")
                appendLine()
            }
            appendLine("Reason: ${event.reasonLabel}")
            appendLine()
            appendLine(event.reasonText)
            appendLine()
            append("To contest this decision, email $appealEmail and quote reference $reference.")
        }

        return EmailMessage(to = to, subject = subjectFor(event.kind), htmlBody = html, textBody = text)
    }

    companion object {
        /** Fixed subject per kind. Also reused as the push title so the wording stays in one place. */
        fun subjectFor(kind: NoticeKind): String = when (kind) {
            NoticeKind.WARNING -> "Warning about your Cat Spell account"
            NoticeKind.SUSPENSION -> "Your Cat Spell account has been suspended"
            NoticeKind.BAN -> "Your Cat Spell account has been banned"
            NoticeKind.PHOTO_REMOVED -> "A photo was removed from your Cat Spell profile"
        }

        private fun happenedFor(kind: NoticeKind): String = when (kind) {
            NoticeKind.WARNING ->
                "You have received a warning about your Cat Spell account. Your access to Cat Spell is unaffected."
            NoticeKind.SUSPENSION -> "Your Cat Spell account has been suspended."
            NoticeKind.BAN -> "Your Cat Spell account has been banned."
            NoticeKind.PHOTO_REMOVED -> "A photo was removed from your Cat Spell profile."
        }
    }
}
