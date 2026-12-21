package com.catspell.api.profile

import com.catspell.api.profile.service.StorageService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.presigner.S3Presigner

class StoragePublicUrlTest {

    private fun service(baseUrl: String) =
        StorageService(mock(S3Client::class.java), mock(S3Presigner::class.java), "photos", baseUrl)

    @Test
    fun `joins base url and key without doubled slashes`() {
        assertEquals("https://cdn.example.com/users/a/b.jpg", service("https://cdn.example.com/").publicUrl("users/a/b.jpg"))
        assertEquals("https://cdn.example.com/users/a/b.jpg", service(" https://cdn.example.com ").publicUrl("/users/a/b.jpg"))
    }

    @Test
    fun `keeps a path prefix in the base url`() {
        assertEquals("http://localhost:9002/catspell-photos/k.jpg", service("http://localhost:9002/catspell-photos").publicUrl("k.jpg"))
    }

    @Test
    fun `returns null when unset or blank or key is null`() {
        assertNull(service("").publicUrl("k.jpg"))
        assertNull(service("   ").publicUrl("k.jpg"))
        assertNull(service("https://cdn.example.com").publicUrl(null))
    }
}
