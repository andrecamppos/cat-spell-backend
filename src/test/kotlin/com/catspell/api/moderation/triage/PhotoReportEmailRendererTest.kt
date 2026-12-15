package com.catspell.api.moderation.triage

import com.catspell.api.email.service.ReportEmailRenderer
import com.catspell.api.moderation.event.ReportCreatedEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** D-09: the operator email names the reported photo only for photo reports; every other report email is unchanged. */
class PhotoReportEmailRendererTest {

    private val renderer = ReportEmailRenderer()
    private val photoId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val reporterId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    private fun event(photoType: String?, photoId: UUID?) = ReportCreatedEvent(
        reportId = UUID.randomUUID(),
        reporterId = reporterId,
        reportedId = UUID.randomUUID(),
        category = "SPAM",
        details = "bad photo",
        createdAt = Instant.parse("2026-12-15T10:00:00Z"),
        photoType = photoType,
        photoId = photoId
    )

    @Test
    fun `a photo report names the photo type and id in both bodies`() {
        val message = renderer.render("ops@catspell.example", event("CAT", photoId))

        assertTrue(message.htmlBody.contains("<li><strong>Photo:</strong> CAT $photoId</li>"))
        assertTrue(message.textBody.lines().contains("Photo:       CAT $photoId"))
        assertTrue(message.htmlBody.lines().contains("      <li><strong>Photo:</strong> CAT $photoId</li>"))
        assertEquals("New user report: SPAM", message.subject)
        assertTrue(message.htmlBody.contains("<strong>Reporter ID:</strong> $reporterId"))
        assertTrue(message.textBody.contains("Reporter ID: $reporterId"))
    }

    @Test
    fun `a user report has no photo line`() {
        val message = renderer.render("ops@catspell.example", event(null, null))

        assertFalse(message.htmlBody.contains("Photo"))
        assertFalse(message.textBody.contains("Photo"))
        assertEquals("New user report: SPAM", message.subject)
        assertTrue(message.textBody.contains("Reporter ID: $reporterId"))
    }

    @Test
    fun `a half-populated photo reference is ignored`() {
        listOf(event("USER", null), event(null, photoId)).forEach {
            val message = renderer.render("ops@catspell.example", it)
            assertFalse(message.htmlBody.contains("Photo"))
            assertFalse(message.textBody.contains("Photo"))
            assertEquals("New user report: SPAM", message.subject)
        }
    }

    @Test
    fun `a user report body is the photo report body minus the photo line`() {
        val withPhoto = renderer.render("ops@catspell.example", event("USER", photoId))
        val without = renderer.render("ops@catspell.example", event("USER", photoId).copy(photoType = null, photoId = null))

        assertEquals(without.htmlBody.lines().size + 1, withPhoto.htmlBody.lines().size)
        assertEquals(without.textBody.lines().size + 1, withPhoto.textBody.lines().size)
    }
}
