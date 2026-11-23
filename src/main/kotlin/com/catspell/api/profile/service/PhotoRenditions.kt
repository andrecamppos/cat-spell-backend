package com.catspell.api.profile.service

import net.coobird.thumbnailator.Thumbnails
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO

/**
 * Derived photo renditions shared by the upload (confirm) path and the medium backfill, so keys
 * and encoding are identical regardless of how a rendition was produced.
 */
object PhotoRenditions {
    const val MEDIUM_MAX_EDGE = 800
    const val MEDIUM_JPEG_QUALITY = 0.8f

    /**
     * Aspect-preserving JPEG with the long edge capped at [MEDIUM_MAX_EDGE]. Images already within
     * the cap are re-encoded at their original size (never upscaled).
     */
    fun medium(data: ByteArray): ByteArray {
        val builder = Thumbnails.of(ByteArrayInputStream(data))
        val longEdge = readLongEdge(data)
        if (longEdge != null && longEdge <= MEDIUM_MAX_EDGE) {
            builder.scale(1.0)
        } else {
            builder.size(MEDIUM_MAX_EDGE, MEDIUM_MAX_EDGE)
        }
        val output = ByteArrayOutputStream()
        builder
            .outputFormat("jpeg")
            .outputQuality(MEDIUM_JPEG_QUALITY.toDouble())
            .toOutputStream(output)
        return output.toByteArray()
    }

    fun userMediumKey(userId: UUID, photoId: UUID): String = "medium/$userId/$photoId.jpg"

    fun catMediumKey(catId: UUID, photoId: UUID): String = "medium/cats/$catId/$photoId.jpg"

    private fun readLongEdge(data: ByteArray): Int? {
        return try {
            ImageIO.createImageInputStream(ByteArrayInputStream(data))?.use { stream ->
                val readers = ImageIO.getImageReaders(stream)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    reader.input = stream
                    maxOf(reader.getWidth(0), reader.getHeight(0))
                } finally {
                    reader.dispose()
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}
