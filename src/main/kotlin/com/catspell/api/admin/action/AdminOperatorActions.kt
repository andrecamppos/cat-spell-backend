package com.catspell.api.admin.action

import com.catspell.api.admin.audit.AdminAuditAction
import com.catspell.api.admin.audit.AdminAuditOutcome
import com.catspell.api.admin.audit.AdminAuditService
import com.catspell.api.admin.audit.AdminRequestMeta
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.invite.service.InviteService
import com.catspell.api.waitlist.service.WaitlistService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

/**
 * Audited operator mutations (ADM-11, ADM-12, D-08, D-09). Each method opens ONE transaction, runs the existing
 * service call inside it (the services join the outer transaction) and then writes exactly one audit row through the
 * MANDATORY-propagation [AdminAuditService.record]. Anything that rolls the mutation back therefore also removes its
 * audit row, and a mutation can never commit without one.
 *
 * The acting admin comes only from the authenticated [AdminPrincipal]. The raw invite code is returned to the
 * caller once and never reaches an audit column: the target id is the first [CODE_HASH_PREFIX_LENGTH] hex
 * characters of its SHA-256 and `details` names only the referrer id.
 *
 * Business rejections (unknown referrer, not-convertible entry, unknown entry) throw before the audit write and leave
 * no row: in this phase only authentication events carry the FAILURE outcome (flagged assumption A8).
 */
@Service
class AdminOperatorActions(
    private val inviteService: InviteService,
    private val waitlistService: WaitlistService,
    private val auditService: AdminAuditService
) {

    @Transactional
    fun issueInvite(principal: AdminPrincipal, referrerUserId: UUID?, reason: String, meta: AdminRequestMeta): String {
        val code = inviteService.create(referrerUserId)
        auditService.record(
            action = AdminAuditAction.INVITE_ISSUED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_INVITE,
            targetId = hashPrefix(code),
            reason = reason.trim(),
            details = "referrer=${referrerUserId ?: "none"}"
        )
        return code
    }

    @Transactional
    fun convertWaitlistEntry(principal: AdminPrincipal, entryId: UUID, reason: String, meta: AdminRequestMeta): String {
        val code = waitlistService.convertToInvite(entryId)
        auditService.record(
            action = AdminAuditAction.WAITLIST_CONVERTED,
            outcome = AdminAuditOutcome.SUCCESS,
            actorAdminId = principal.adminId,
            meta = meta,
            targetType = TARGET_WAITLIST_ENTRY,
            targetId = entryId.toString(),
            reason = reason.trim(),
            details = null
        )
        return code
    }

    private fun hashPrefix(rawCode: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(rawCode.toByteArray(Charsets.UTF_8))
        return HexFormat.of().formatHex(digest).take(CODE_HASH_PREFIX_LENGTH)
    }

    private companion object {
        const val TARGET_INVITE = "INVITE"
        const val TARGET_WAITLIST_ENTRY = "WAITLIST_ENTRY"
        const val CODE_HASH_PREFIX_LENGTH = 12
    }
}
