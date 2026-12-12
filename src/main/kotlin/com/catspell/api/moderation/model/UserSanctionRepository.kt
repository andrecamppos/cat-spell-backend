package com.catspell.api.moderation.model

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface UserSanctionRepository : JpaRepository<UserSanction, UUID> {

    /**
     * Open sanctions for the given users: not lifted and not yet ended. The end boundary is strict: a suspension whose
     * ends_at equals [now] is already expired. The caller supplies [now] from the injected Clock (never database now())
     * so the feed SQL twin and the Kotlin gate share one time source.
     */
    @Query(
        "SELECT s FROM UserSanction s WHERE s.userId IN :ids AND s.liftedAt IS NULL " +
            "AND (s.endsAt IS NULL OR s.endsAt > :now)"
    )
    fun findOpenByUserIds(@Param("ids") ids: Collection<UUID>, @Param("now") now: Instant): List<UserSanction>
}
