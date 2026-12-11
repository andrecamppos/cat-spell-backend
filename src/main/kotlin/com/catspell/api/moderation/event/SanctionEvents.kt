package com.catspell.api.moderation.event

import java.util.UUID

/** A user's sanction state changed (applied or lifted). [closeSessions] is true when live sessions must be dropped. */
data class SanctionChangedEvent(val userId: UUID, val closeSessions: Boolean)
