package com.catspell.api.moderation.model

/**
 * Which photo table a moderator removal targets. [pathSegment] is the exact, case-sensitive value of the `type` path
 * segment of `POST /api/admin/photos/{type}/{photoId}/remove`; [auditTargetType] is the audit row's target type.
 */
enum class PhotoKind(val pathSegment: String, val auditTargetType: String) {
    USER("user", "USER_PHOTO"),
    CAT("cat", "CAT_PHOTO");

    companion object {
        /** The kind for [segment], or null when it is not exactly one of the known lowercase segments. */
        fun fromPathSegment(segment: String): PhotoKind? = entries.firstOrNull { it.pathSegment == segment }
    }
}
