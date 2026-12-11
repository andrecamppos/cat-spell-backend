package com.catspell.api.moderation.sanction

import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Shared HTTP fixtures for the Phase 20 sanction tests. A plain per-test helper (not a Spring bean): build one with the
 * test's MockMvc, ObjectMapper, S3Client and JdbcTemplate. It drives the real endpoints, so a sanction test can prove a
 * change from a known-visible state. It never touches SanctionService; sanction helpers live in a separate class.
 */
class SanctionTestSupport(
    private val mockMvc: MockMvc,
    private val objectMapper: ObjectMapper,
    private val s3Client: S3Client,
    private val jdbcTemplate: JdbcTemplate
) {

    data class TestUser(
        val token: String,
        val refreshToken: String,
        val catId: String?,
        val id: UUID,
        val email: String
    )

    // ---- account ----

    fun register(email: String, password: String = "password123", dateOfBirth: String = "2000-01-15"): MvcResult {
        val body = mapOf("email" to email, "password" to password, "dateOfBirth" to dateOfBirth)
        return mockMvc.perform(
            post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andReturn()
    }

    fun markVerified(email: String) {
        jdbcTemplate.update("UPDATE users SET email_verified_at = NOW() WHERE email = ?", email)
    }

    fun login(email: String, password: String = "password123"): MvcResult {
        val body = mapOf("email" to email, "password" to password)
        return mockMvc.perform(
            post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andReturn()
    }

    fun registerVerifiedUser(email: String): TestUser {
        register(email)
        markVerified(email)
        val json = objectMapper.readTree(login(email).response.contentAsString)
        return TestUser(
            token = json["accessToken"].asText(),
            refreshToken = json["refreshToken"].asText(),
            catId = null,
            id = userId(email),
            email = email
        )
    }

    fun userId(email: String): UUID =
        UUID.fromString(jdbcTemplate.queryForObject("SELECT id::text FROM users WHERE email = ?", String::class.java, email))

    // ---- profile building ----

    fun createProfile(token: String, displayName: String, gender: String) {
        val body = mapOf(
            "displayName" to displayName, "bio" to "Hello world",
            "gender" to gender, "genderPreference" to "EVERYONE", "ageMin" to 18, "ageMax" to 50, "maxDistanceKm" to 100
        )
        mockMvc.perform(
            post("/api/profile").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isCreated)
    }

    fun setLocation(token: String, lat: Double = 40.7128, lng: Double = -74.0060) {
        val body = mapOf("latitude" to lat, "longitude" to lng)
        mockMvc.perform(
            put("/api/profile/location").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk)
    }

    fun createCat(token: String, name: String): String {
        val body = mapOf("name" to name, "age" to 2, "ageUnit" to "YEARS")
        val result = mockMvc.perform(
            post("/api/cats").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isCreated).andReturn()
        return objectMapper.readTree(result.response.contentAsString)["id"].asText()
    }

    fun addUserPhoto(token: String) {
        val upload = requestUpload("/api/profile/photos/upload-url", token)
        uploadToS3(upload["s3Key"] as String)
        mockMvc.perform(
            post("/api/profile/photos/${upload["photoId"]}/confirm").header("Authorization", "Bearer $token")
        ).andExpect(status().isOk)
    }

    fun addCatPhoto(token: String, catId: String) {
        val upload = requestUpload("/api/cats/$catId/photos/upload-url", token)
        uploadToS3(upload["s3Key"] as String)
        mockMvc.perform(
            post("/api/cats/$catId/photos/${upload["photoId"]}/confirm").header("Authorization", "Bearer $token")
        ).andExpect(status().isOk)
    }

    private fun requestUpload(path: String, token: String): Map<String, Any> {
        val body = mapOf("contentType" to "image/jpeg", "fileName" to "photo.jpg")
        val result = mockMvc.perform(
            post(path).header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk).andReturn()
        @Suppress("UNCHECKED_CAST")
        return objectMapper.readValue(result.response.contentAsString, Map::class.java) as Map<String, Any>
    }

    private fun uploadToS3(s3Key: String) {
        s3Client.putObject(
            PutObjectRequest.builder().bucket("catspell-photos").key(s3Key).contentType("image/jpeg").build(),
            RequestBody.fromBytes(minimalJpeg())
        )
    }

    private fun minimalJpeg(): ByteArray {
        val img = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, 0xFF0000)
        val baos = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(img, "jpeg", baos)
        return baos.toByteArray()
    }

    /** A complete cat owner: verified account, profile, location, one active user photo, one cat with one active photo. */
    fun setupUser(email: String, displayName: String, gender: String, catName: String): TestUser {
        val base = registerVerifiedUser(email)
        createProfile(base.token, displayName, gender)
        setLocation(base.token)
        addUserPhoto(base.token)
        val catId = createCat(base.token, catName)
        addCatPhoto(base.token, catId)
        return base.copy(catId = catId)
    }

    /** The same as [setupUser] without any cat, so the user is a HUMAN card in discovery. */
    fun setupHumanUser(email: String, displayName: String, gender: String): TestUser {
        val base = registerVerifiedUser(email)
        createProfile(base.token, displayName, gender)
        setLocation(base.token)
        addUserPhoto(base.token)
        return base
    }

    // ---- swipes and matches ----

    fun swipeCat(token: String, catId: String, action: String = "LIKE"): JsonNode =
        swipe(token, mapOf("catId" to catId, "action" to action))

    fun swipeUser(token: String, targetUserId: UUID, action: String = "LIKE"): JsonNode =
        swipe(token, mapOf("targetUserId" to targetUserId.toString(), "action" to action))

    private fun swipe(token: String, body: Map<String, String>): JsonNode {
        val result = mockMvc.perform(
            post("/api/discovery/swipe").header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))
        ).andExpect(status().isOk).andReturn()
        return objectMapper.readTree(result.response.contentAsString)
    }

    /** Two mutual cat likes; returns the match id from the second swipe response. */
    fun matchPair(a: TestUser, b: TestUser): UUID {
        swipeCat(a.token, requireNotNull(b.catId) { "${b.email} has no cat" })
        val second = swipeCat(b.token, requireNotNull(a.catId) { "${a.email} has no cat" })
        check(second["matched"].asBoolean()) { "mutual like should have created a match" }
        return UUID.fromString(second["matchId"].asText())
    }

    // ---- visibility readers (the real endpoints) ----

    fun feedUserIds(token: String): Set<UUID> = feedCardTypes(token).keys

    /** userId to card type (CAT or HUMAN) for the first 50 feed cards. */
    fun feedCardTypes(token: String): Map<UUID, String> {
        val result = mockMvc.perform(
            get("/api/discovery/feed").param("pageSize", "50").header("Authorization", "Bearer $token")
        ).andExpect(status().isOk).andReturn()
        val cards = objectMapper.readTree(result.response.contentAsString)["cards"]
        return (0 until cards.size()).associate {
            UUID.fromString(cards[it]["userId"].asText()) to cards[it]["type"].asText()
        }
    }

    fun matchOtherUserIds(token: String): Set<UUID> {
        val result = mockMvc.perform(
            get("/api/matches").header("Authorization", "Bearer $token")
        ).andExpect(status().isOk).andReturn()
        val matches = objectMapper.readTree(result.response.contentAsString)["matches"]
        return (0 until matches.size()).map { UUID.fromString(matches[it]["otherUser"]["userId"].asText()) }.toSet()
    }

    fun conversationIds(token: String): Set<UUID> {
        val result = mockMvc.perform(
            get("/api/conversations").header("Authorization", "Bearer $token")
        ).andExpect(status().isOk).andReturn()
        val convs = objectMapper.readTree(result.response.contentAsString)["conversations"]
        return (0 until convs.size()).map { UUID.fromString(convs[it]["conversationId"].asText()) }.toSet()
    }
}
