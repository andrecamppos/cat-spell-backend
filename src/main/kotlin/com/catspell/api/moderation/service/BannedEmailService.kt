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
 * address is ever stored or logged. Rows are owned per sanction (hash plus owning sanction id), so a mailbox stays denied
 * while any owning sanction's row exists. Gmail dot-aliasing and other provider-specific rules are out of scope.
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

    /**
     * Idempotent and race-safe per owner: the same sanction denying the same mailbox twice leaves one row, while a different
     * sanction denying it adds its own row.
     */
    @Transactional
    fun deny(rawEmail: String, sourceUserId: UUID, sourceSanctionId: UUID) {
        bannedEmailRepository.insertIfAbsent(hash(rawEmail), sourceUserId, sourceSanctionId, clock.instant())
    }

    @Transactional(readOnly = true)
    fun isDenied(rawEmail: String): Boolean = bannedEmailRepository.existsByEmailHash(hash(rawEmail))

    /**
     * Removes only the denylist rows owned by one sanction and returns how many were deleted; the mailbox stays denied while
     * any other sanction's row exists.
     */
    @Transactional
    fun releaseForSanction(sanctionId: UUID): Int = bannedEmailRepository.deleteBySourceSanctionId(sanctionId)
}
