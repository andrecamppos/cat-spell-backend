package com.catspell.api.admin.auth

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.util.UUID

/**
 * Admin password hashing and policy: BCrypt cost 12, 72-byte-safe matching, a dummy compare for unknown accounts
 * (D-13) and the new-password policy (D-07). Plain class with no Spring annotation: plan 19-04 registers the bean.
 * The encoder is a private field on purpose — a second `PasswordEncoder` bean would break existing by-type
 * injection in `AuthService`.
 *
 * Passwords never appear in exception messages or logs.
 */
class AdminPasswordService {

    private val encoder = BCryptPasswordEncoder(12)

    // Hash of a random value, computed once, so dummyMatches costs one real BCrypt-12 comparison.
    private val dummyHash: String = requireNotNull(encoder.encode(UUID.randomUUID().toString()))

    fun hash(raw: String): String {
        requireValidByteLength(raw)
        return requireNotNull(encoder.encode(raw))
    }

    /** True only for a genuine match. Never throws: over-length input (BCrypt would reject it) is a non-match. */
    fun matches(raw: String, hash: String): Boolean {
        if (utf8Length(raw) > MAX_BYTES) return false
        return try {
            encoder.matches(raw, hash)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    /** Burns one BCrypt-12 comparison so an unknown email costs the same as a wrong password (D-13). */
    fun dummyMatches(raw: String) {
        matches(raw, dummyHash)
    }

    /** New-password policy: at least [MIN_LENGTH] characters (code points) and at most [MAX_BYTES] UTF-8 bytes. */
    fun requireValidNewPassword(raw: String) {
        require(raw.codePointCount(0, raw.length) >= MIN_LENGTH) { "Password must be at least $MIN_LENGTH characters" }
        requireValidByteLength(raw)
    }

    private fun requireValidByteLength(raw: String) {
        require(utf8Length(raw) <= MAX_BYTES) { "Password must be at most $MAX_BYTES bytes" }
    }

    private fun utf8Length(raw: String): Int = raw.toByteArray(Charsets.UTF_8).size

    companion object {
        const val MIN_LENGTH = 12
        const val MAX_BYTES = 72
    }
}
