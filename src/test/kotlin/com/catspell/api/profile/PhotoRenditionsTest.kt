package com.catspell.api.profile

import com.catspell.api.profile.service.PhotoRenditions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO

class PhotoRenditionsTest {

    private fun encode(width: Int, height: Int, format: String, type: Int = BufferedImage.TYPE_INT_RGB): ByteArray {
        val img = BufferedImage(width, height, type)
        val g = img.createGraphics()
        g.color = java.awt.Color(200, 100, 50, 255)
        g.fillRect(0, 0, width, height)
        g.dispose()
        val out = ByteArrayOutputStream()
        check(ImageIO.write(img, format, out)) { "no writer for $format" }
        return out.toByteArray()
    }

    private fun decode(bytes: ByteArray): BufferedImage {
        // Verify the JPEG magic bytes, then decode
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        val img = ImageIO.read(ByteArrayInputStream(bytes))
        assertNotNull(img)
        return img
    }

    @Test
    fun `landscape image is capped to 800 long edge with aspect preserved`() {
        val out = decode(PhotoRenditions.medium(encode(2000, 1000, "jpeg")))
        assertEquals(800, out.width)
        assertEquals(400, out.height)
    }

    @Test
    fun `portrait image is capped to 800 long edge with aspect preserved`() {
        val out = decode(PhotoRenditions.medium(encode(1000, 2000, "jpeg")))
        assertEquals(400, out.width)
        assertEquals(800, out.height)
    }

    @Test
    fun `small image is never upscaled`() {
        val out = decode(PhotoRenditions.medium(encode(300, 200, "jpeg")))
        assertEquals(300, out.width)
        assertEquals(200, out.height)
    }

    @Test
    fun `png with alpha channel yields valid jpeg`() {
        val out = decode(PhotoRenditions.medium(encode(1600, 900, "png", BufferedImage.TYPE_INT_ARGB)))
        assertEquals(800, out.width)
        assertEquals(450, out.height)
    }

    @Test
    fun `undecodable bytes throw`() {
        assertThrows(Exception::class.java) { PhotoRenditions.medium(byteArrayOf(1, 2, 3, 4, 5)) }
    }

    @Test
    fun `key builders mirror thumbnail layout under medium prefix`() {
        val owner = UUID.randomUUID()
        val photo = UUID.randomUUID()
        assertEquals("medium/$owner/$photo.jpg", PhotoRenditions.userMediumKey(owner, photo))
        assertEquals("medium/cats/$owner/$photo.jpg", PhotoRenditions.catMediumKey(owner, photo))
    }
}
