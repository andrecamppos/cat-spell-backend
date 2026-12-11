package com.catspell.api.moderation.service

import com.catspell.api.moderation.model.BlockRepository
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The single hidden-pair predicate every visibility surface calls (D-08). It extends the v2.2 block predicate with the
 * sanction gate: a pair is hidden when either side is restricted or a block exists either way
 * (BlockRepository.existsBlockBetween is the same query BlockService.isBlockedEitherWay runs). It depends on the
 * repository, not on BlockService, because BlockService depends on MatchService and MatchService depends on this
 * policy; injecting BlockService here would create a constructor cycle.
 */
@Service
class InteractionPolicy(
    private val gate: AccountAccessGate,
    private val blockRepository: BlockRepository
) {

    /** Cheap cache checks run first, so the block query is skipped whenever a restriction already decides it. */
    fun isHidden(viewerId: UUID, targetId: UUID): Boolean =
        gate.isRestricted(targetId) || gate.isRestricted(viewerId) || blockRepository.existsBlockBetween(viewerId, targetId)

    fun isRestricted(userId: UUID): Boolean = gate.isRestricted(userId)

    fun restrictedAmong(ids: Collection<UUID>): Set<UUID> = gate.restrictedAmong(ids)
}
