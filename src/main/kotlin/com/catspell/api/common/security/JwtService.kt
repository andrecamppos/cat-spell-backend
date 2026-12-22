package com.catspell.api.common.security

import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey

@Service
class JwtService(
    @Value("\${jwt.secret}") private val secret: String,
    @Value("\${jwt.access-token-expiry}") private val accessTokenExpiry: Long
) {
    // Validated eagerly so a missing or weak secret stops startup. Fixed messages only: the value never reaches a log.
    private val secretKey: SecretKey = run {
        check(secret.isNotBlank()) { "jwt.secret is required" }
        val decoded = try {
            java.util.Base64.getDecoder().decode(secret)
        } catch (_: IllegalArgumentException) {
            throw IllegalStateException("jwt.secret must be valid base64")
        }
        check(decoded.size >= MIN_KEY_BYTES) { "jwt.secret must decode to at least 64 bytes" }
        Keys.hmacShaKeyFor(decoded)
    }

    fun generateAccessToken(userId: UUID, email: String): String {
        return Jwts.builder()
            .subject(userId.toString())
            .claim("email", email)
            .issuedAt(Date())
            .expiration(Date(System.currentTimeMillis() + accessTokenExpiry))
            .signWith(secretKey, Jwts.SIG.HS512)
            .compact()
    }

    fun validateToken(token: String): Claims {
        return Jwts.parser()
            .verifyWith(secretKey)
            .build()
            .parseSignedClaims(token)
            .payload
    }

    fun extractUserId(token: String): UUID {
        val claims = validateToken(token)
        return UUID.fromString(claims.subject)
    }

    private companion object {
        const val MIN_KEY_BYTES = 64
    }
}
