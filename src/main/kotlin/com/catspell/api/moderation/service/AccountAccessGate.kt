package com.catspell.api.moderation.service

import com.catspell.api.moderation.model.UserSanctionRepository
import com.github.benmanes.caffeine.cache.CacheLoader
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.LoadingCache
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.Optional
import java.util.UUID

/**
 * Per-user restriction lookup shared by every enforcement surface (D-02, D-08). Entries are cached for
 * `app.sanction.gate-ttl-seconds` and bounded by `app.sanction.gate-max-size`; both are read with inline defaults
 * because the test application.yml shadows the main one. The committing instance evicts an entry right after a sanction
 * changes (SanctionEnforcementListener), the TTL is only the cross-instance backstop. Expiry of a suspension is decided
 * at read time from the [Clock], never by the TTL. Depends only on the repository and the clock so InteractionPolicy and
 * MatchService can depend on it without a bean cycle.
 */
@Component
class AccountAccessGate(
    private val userSanctionRepository: UserSanctionRepository,
    private val clock: Clock,
    @Value("\${app.sanction.gate-ttl-seconds:60}") ttlSeconds: Long,
    @Value("\${app.sanction.gate-max-size:100000}") maxSize: Long
) {

    private val cache: LoadingCache<UUID, Optional<ActiveRestriction>> = Caffeine.newBuilder()
        .maximumSize(maxSize)
        .expireAfterWrite(Duration.ofSeconds(ttlSeconds))
        .build(object : CacheLoader<UUID, Optional<ActiveRestriction>> {
            override fun load(key: UUID): Optional<ActiveRestriction> = loadAll(setOf(key)).getValue(key)

            override fun loadAll(keys: Set<UUID>): Map<UUID, Optional<ActiveRestriction>> {
                val byUser = userSanctionRepository.findOpenByUserIds(keys, clock.instant()).groupBy { it.userId }
                return keys.associateWith { Optional.ofNullable(ActiveRestriction.strongestOf(byUser[it].orEmpty())) }
            }
        })

    /** The user's current restriction, or null. Evaluated against the clock on every read. */
    fun restrictionOf(userId: UUID): ActiveRestriction? =
        cache.get(userId).orElse(null)?.takeIf { it.isActiveAt(clock.instant()) }

    fun isRestricted(userId: UUID): Boolean = restrictionOf(userId) != null

    /** The subset of [ids] that is restricted now; one repository call serves all cache misses. */
    fun restrictedAmong(ids: Collection<UUID>): Set<UUID> {
        if (ids.isEmpty()) return emptySet()
        val now = clock.instant()
        return cache.getAll(ids.toSet()).entries
            .filter { (_, restriction) -> restriction.map { it.isActiveAt(now) }.orElse(false) }
            .mapTo(HashSet()) { it.key }
    }

    fun invalidate(userId: UUID) = cache.invalidate(userId)
}
