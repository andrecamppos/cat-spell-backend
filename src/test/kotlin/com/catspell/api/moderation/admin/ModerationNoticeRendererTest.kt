package com.catspell.api.moderation.admin

import com.catspell.api.email.service.ModerationNoticeEmailRenderer
import com.catspell.api.moderation.event.ModerationNoticeEvent
import com.catspell.api.moderation.event.ModerationNoticeListener
import com.catspell.api.moderation.event.NoticeKind
import com.catspell.api.moderation.event.noticeLabel
import com.catspell.api.moderation.model.SanctionReasonCode
import com.catspell.api.moderation.service.ModerationAppealContact
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Pure unit tests of the notice renderer and the push composer: all four kinds, escaping, header injection, no URL. */
class ModerationNoticeRendererTest {

    private val renderer = ModerationNoticeEmailRenderer()
    private val appeal = "appeals@catspell.example"
    private val endsAt = Instant.parse("2031-02-03T04:05:06Z")

    private val subjects = mapOf(
        NoticeKind.WARNING to "Warning about your Cat Spell account",
        NoticeKind.SUSPENSION to "Your Cat Spell account has been suspended",
        NoticeKind.BAN to "Your Cat Spell account has been banned",
        NoticeKind.PHOTO_REMOVED to "A photo was removed from your Cat Spell profile"
    )

    private fun event(kind: NoticeKind, text: String = "plain admin text", ends: Instant? = null) =
        ModerationNoticeEvent(UUID.randomUUID(), kind, UUID.randomUUID(), "Spam", text, ends)

    @Test
    fun `each kind has its fixed subject and both bodies carry label, reference and appeal address`() {
        NoticeKind.entries.forEach { kind ->
            val ev = event(kind, ends = if (kind == NoticeKind.SUSPENSION) endsAt else null)
            val message = renderer.render("user@example.com", ev, appeal)

            assertEquals("user@example.com", message.to)
            assertEquals(subjects.getValue(kind), message.subject, "subject of $kind")
            for (body in listOf(message.htmlBody, message.textBody)) {
                assertTrue(body.contains("Spam"), "label in $kind")
                assertTrue(body.contains(ev.referenceId.toString()), "reference in $kind")
                assertTrue(body.contains(appeal), "appeal address in $kind")
                assertTrue(body.contains("plain admin text"), "free text in $kind")
            }
        }
    }

    @Test
    fun `an end date appears only for a suspension and a warning says access is unaffected`() {
        val suspension = renderer.render("u@example.com", event(NoticeKind.SUSPENSION, ends = endsAt), appeal)
        assertTrue(suspension.htmlBody.contains("2031-02-03T04:05:06Z"))
        assertTrue(suspension.textBody.contains("2031-02-03T04:05:06Z"))

        listOf(NoticeKind.WARNING, NoticeKind.BAN, NoticeKind.PHOTO_REMOVED).forEach { kind ->
            val message = renderer.render("u@example.com", event(kind), appeal)
            assertFalse(message.htmlBody.contains("ends at"), "no end date for $kind")
            assertFalse(message.textBody.contains("ends at"), "no end date for $kind")
        }

        val warning = renderer.render("u@example.com", event(NoticeKind.WARNING), appeal)
        assertTrue(warning.htmlBody.contains("access to Cat Spell is unaffected"))
        assertTrue(warning.textBody.contains("access to Cat Spell is unaffected"))
    }

    @Test
    fun `markup in the admin text is escaped in the html part and raw in the text part`() {
        val payload = "<script>alert(1)</script> & \"q\" 'x'"
        val message = renderer.render("u@example.com", event(NoticeKind.WARNING, text = payload), appeal)

        assertTrue(message.htmlBody.contains("&lt;script&gt;"))
        assertFalse(message.htmlBody.contains("<script>"))
        assertTrue(message.htmlBody.contains("&amp;"))
        assertTrue(message.textBody.contains(payload))
    }

    @Test
    fun `a carriage return, line feed and Bcc header in the admin text never reach the subject`() {
        val payload = "x\r\nBcc: attacker@example.com\r\n\r\nbody"
        NoticeKind.entries.forEach { kind ->
            val message = renderer.render("u@example.com", event(kind, text = payload), appeal)
            assertEquals(subjects.getValue(kind), message.subject)
            assertFalse(message.subject.contains("\r") || message.subject.contains("\n"))
            assertFalse(message.subject.contains("attacker"))
        }
    }

    @Test
    fun `every reason code has a non blank label`() {
        SanctionReasonCode.entries.forEach { assertTrue(it.noticeLabel().isNotBlank(), "label of $it") }
    }

    @Test
    fun `the html part contains no url`() {
        NoticeKind.entries.forEach { kind ->
            val message = renderer.render("u@example.com", event(kind), appeal)
            assertFalse(message.htmlBody.contains("http://") || message.htmlBody.contains("https://"), "url in $kind")
            assertFalse(message.textBody.contains("http://") || message.textBody.contains("https://"), "url in $kind")
        }
    }

    @Test
    fun `the push body never contains the free text and the data has exactly type and kind`() {
        val listener = ModerationNoticeListener(mockk(), mockk(), renderer, ModerationAppealContact(appeal), mockk())
        val freeText = "very private admin free text"
        NoticeKind.entries.forEach { kind ->
            val ev = event(kind, text = freeText, ends = if (kind == NoticeKind.SUSPENSION) endsAt else null)
            val payload = listener.buildPushPayload(ev)

            assertFalse(payload.body.contains(freeText), "free text in push of $kind")
            assertFalse(payload.title.contains(freeText))
            assertTrue(payload.body.contains("Spam"), "label in push of $kind")
            assertTrue(payload.body.contains(appeal), "appeal address in push of $kind")
            assertEquals(mapOf("type" to "moderation_notice", "kind" to kind.name), payload.data)
            assertEquals(null, payload.collapseKey)
        }
        val suspension = listener.buildPushPayload(event(NoticeKind.SUSPENSION, ends = endsAt))
        assertTrue(suspension.body.contains("2031-02-03T04:05:06Z"))
    }
}
