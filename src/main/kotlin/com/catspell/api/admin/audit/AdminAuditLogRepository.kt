package com.catspell.api.admin.audit

import org.springframework.data.repository.Repository
import java.util.Optional

/**
 * Deliberately NOT a JpaRepository/CrudRepository: audit rows are append-only (ADM-12, D-10), so the only
 * operations exposed are insert (`save`) and read. No application code can update or delete a row through
 * this repository, so tamper resistance does not rely on caller discipline alone.
 */
interface AdminAuditLogRepository : Repository<AdminAuditLog, Long> {

    fun save(entry: AdminAuditLog): AdminAuditLog

    fun findById(id: Long): Optional<AdminAuditLog>

    fun count(): Long
}
