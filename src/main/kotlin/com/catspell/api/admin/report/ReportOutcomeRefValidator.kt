package com.catspell.api.admin.report

import com.catspell.api.cat.model.CatPhotoRepository
import com.catspell.api.common.exception.AdminConflictException
import com.catspell.api.moderation.model.Report
import com.catspell.api.moderation.model.ReportOutcome
import com.catspell.api.moderation.model.SanctionType
import com.catspell.api.moderation.model.UserSanctionRepository
import com.catspell.api.moderation.model.UserWarningRepository
import com.catspell.api.profile.model.PhotoStatus
import com.catspell.api.profile.model.UserPhotoRepository
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Proves that the optional `outcomeRefId` of a resolve points at a real row that belongs to the reported user and fits the
 * outcome (D-01, T-22-21). Resolve is record-only, so this class reads through repositories only and never calls the
 * Phase 21 warning, sanction or photo-removal services.
 *
 * A reference must belong to the reported user. A warning does not have to carry this report's id: an admin may warn first
 * and link later, and one reference may serve several reports of the same user. For a photo report the reference must be
 * that very photo. The reporter relation of a report is never read, and no message echoes the input.
 */
@Component
class ReportOutcomeRefValidator(
    private val userWarningRepository: UserWarningRepository,
    private val userSanctionRepository: UserSanctionRepository,
    private val userPhotoRepository: UserPhotoRepository,
    private val catPhotoRepository: CatPhotoRepository
) {

    /** A reference makes no sense for NO_ACTION and DISMISSED: nothing was done, so there is nothing to link (400). */
    fun requireRefAllowed(outcome: ReportOutcome, refId: UUID?) {
        if (refId != null && (outcome == ReportOutcome.NO_ACTION || outcome == ReportOutcome.DISMISSED)) {
            throw IllegalArgumentException("outcomeRefId is not allowed for this outcome")
        }
    }

    /** The reference must match the outcome and the reported user of [report], else 409 `REPORT_OUTCOME_REF_INVALID`. */
    fun requireMatches(report: Report, outcome: ReportOutcome, refId: UUID) {
        val reportedUserId = report.reported.id
        val matches = when (outcome) {
            ReportOutcome.WARNED -> userWarningRepository.findById(refId).map { it.userId == reportedUserId }.orElse(false)
            ReportOutcome.SUSPENDED -> sanctionMatches(refId, SanctionType.SUSPENSION, reportedUserId)
            ReportOutcome.BANNED -> sanctionMatches(refId, SanctionType.BAN, reportedUserId)
            ReportOutcome.PHOTO_REMOVED -> photoMatches(report, refId, reportedUserId)
            ReportOutcome.NO_ACTION, ReportOutcome.DISMISSED -> false
        }
        if (!matches) throw AdminConflictException(CODE_REF_INVALID, "outcomeRefId does not match the outcome")
    }

    private fun sanctionMatches(refId: UUID, type: SanctionType, userId: UUID?): Boolean =
        userSanctionRepository.findById(refId).map { it.type == type && it.userId == userId }.orElse(false)

    /** A REMOVED user photo or cat photo owned by the reported user; for a photo report it must be the report's own photo. */
    private fun photoMatches(report: Report, refId: UUID, userId: UUID?): Boolean {
        val reportedPhotoId = report.photoId
        if (reportedPhotoId != null && reportedPhotoId != refId) return false
        val userPhoto = userPhotoRepository.findById(refId).orElse(null)
        if (userPhoto != null) return userPhoto.status == PhotoStatus.REMOVED && userPhoto.user.id == userId
        val catPhoto = catPhotoRepository.findById(refId).orElse(null)
        return catPhoto != null && catPhoto.status == PhotoStatus.REMOVED && catPhoto.catProfile.user.id == userId
    }

    companion object {
        const val CODE_REF_INVALID = "REPORT_OUTCOME_REF_INVALID"
    }
}
