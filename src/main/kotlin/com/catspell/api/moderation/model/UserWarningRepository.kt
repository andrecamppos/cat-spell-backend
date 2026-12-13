package com.catspell.api.moderation.model

import org.springframework.data.repository.Repository
import java.util.Optional
import java.util.UUID

/**
 * Deliberately NOT a JpaRepository/CrudRepository: warnings are append-only history (D-06), so the only operations exposed
 * are insert (`save`) and read. No application code can update or delete a row through this repository, so the history does
 * not rely on caller discipline alone (same stance as AdminAuditLogRepository).
 */
interface UserWarningRepository : Repository<UserWarning, UUID> {

    fun save(warning: UserWarning): UserWarning

    fun findById(id: UUID): Optional<UserWarning>

    fun count(): Long

    fun findByUserIdOrderByCreatedAtDesc(userId: UUID): List<UserWarning>
}
