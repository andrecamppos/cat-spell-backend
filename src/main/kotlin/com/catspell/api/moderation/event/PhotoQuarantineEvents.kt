package com.catspell.api.moderation.event

import com.catspell.api.moderation.model.PhotoKind
import java.util.UUID

/**
 * Published inside the removal transaction and handled after commit by [PhotoQuarantineListener] (D-15). Ids only: no
 * storage key, because keys embed user ids and must never travel through logs or events.
 */
data class PhotoQuarantineRequestedEvent(val kind: PhotoKind, val photoId: UUID)
