package com.catspell.api.moderation.service

import com.catspell.api.moderation.model.BannedEmailRepository
import com.catspell.api.waitlist.service.WaitlistEmailNormalizer
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.util.HexFormat
import java.util.UUID

/**
 * Registration denylist for banned mailboxes (D-06). Addresses are normalized exactly like the waitlist (trim,
 * lowercase, strip a +suffix on the last '@') and only the SHA-256 hex of the result is persisted, so no plaintext
 * address is ever stored or logged. Gmail dot-aliasing and other provider-specific rules are out of scope.
 */
@Service
class BannedEmailService(
    private val bannedEmailRepository: BannedEmailRepository,
    private val clock: Clock
) {

    fun normalize(raw: String): String = WaitlistEmailNormalizer.normalize(raw)

    fun hash(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(normalize(raw).toByteArray(Charsets.UTF_8))
        return HexFormat.of().formatHex(digest)
    }

    /** Idempotent and race-safe: banning an already denied mailbox leaves the first row untouched. */
    @Transactional
    fun deny(rawEmail: String, sourceUserId: UUID, sourceSanctionId: UUID) {
        bannedEmailRepository.insertIfAbsent(hash(rawEmail), sourceUserId, sourceSanctionId, clock.instant())
    }

    @Transactional(readOnly = true)
    fun isDenied(rawEmail: String): Boolean = bannedEmailRepository.existsById(hash(rawEmail))

    /** Removes the denylist rows created by one sanction; returns how many were deleted. */
    @Transactional
    fun releaseForSanction(sanctionId: UUID): Int = bannedEmailRepository.deleteBySourceSanctionId(sanctionId)
}
