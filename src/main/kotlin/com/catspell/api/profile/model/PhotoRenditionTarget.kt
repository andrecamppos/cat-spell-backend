package com.catspell.api.profile.model

import java.util.UUID

/**
 * Scalar projection of a photo row that still needs a derived rendition. Carries no entity or
 * lazy relation so the backfill can run outside a transaction.
 */
interface PhotoRenditionTarget {
    fun getId(): UUID
    fun getOwnerId(): UUID
    fun getS3Key(): String
}
