package com.catspell.api.admin.audit

import jakarta.persistence.EntityManager
import jakarta.persistence.criteria.Predicate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Optional audit filters, all joined with AND. [action] and [outcome] are validated against the enums. */
data class AuditFilter(
    val actor: UUID? = null,
    val action: String? = null,
    val targetType: String? = null,
    val targetId: String? = null,
    val outcome: String? = null,
    val from: Instant? = null,
    val to: Instant? = null
)

/**
 * Read-only keyset listing of the audit log, newest first (ADM-13, D-11). Ordered by the monotonic identity id
 * descending, so rows sharing an `occurred_at` keep a total, repeatable order. Every request value reaches
 * the database only as a bound parameter through the Criteria API; the audit repository deliberately has no
 * query methods. Reading the audit log is not itself audited (D-08 covers mutations only).
 */
@Service
class AuditQueryService(
    private val entityManager: EntityManager
) {

    @Transactional(readOnly = true)
    fun list(filter: AuditFilter, limit: Int, cursor: String?): AuditPage {
        val pageSize = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
        val cursorId = cursor?.let { AuditCursor.decode(it) }
        // Validate before touching the database; the messages are fixed and never echo the input.
        val action = filter.action?.let { parseEnum<AdminAuditAction>(it, "action") }
        val outcome = filter.outcome?.let { parseEnum<AdminAuditOutcome>(it, "outcome") }
        require(filter.from == null || filter.to == null || !filter.from.isAfter(filter.to)) {
            "'from' must not be after 'to'"
        }

        val cb = entityManager.criteriaBuilder
        val query = cb.createQuery(AdminAuditLog::class.java)
        val root = query.from(AdminAuditLog::class.java)

        val predicates = mutableListOf<Predicate>()
        filter.actor?.let { predicates += cb.equal(root.get<UUID>("actorAdminId"), it) }
        action?.let { predicates += cb.equal(root.get<String>("action"), it.name) }
        filter.targetType?.let { predicates += cb.equal(root.get<String>("targetType"), it) }
        filter.targetId?.let { predicates += cb.equal(root.get<String>("targetId"), it) }
        outcome?.let { predicates += cb.equal(root.get<String>("outcome"), it.name) }
        filter.from?.let { predicates += cb.greaterThanOrEqualTo(root.get<Instant>("occurredAt"), ceilToMicros(it)) }
        filter.to?.let { predicates += cb.lessThan(root.get<Instant>("occurredAt"), ceilToMicros(it)) }
        cursorId?.let { predicates += cb.lessThan(root.get<Long>("id"), it) }

        query.select(root).where(*predicates.toTypedArray()).orderBy(cb.desc(root.get<Long>("id")))

        // Size plus one: the extra row only tells us whether another page exists.
        val rows = entityManager.createQuery(query).setMaxResults(pageSize + 1).resultList
        val hasMore = rows.size > pageSize
        val items = rows.take(pageSize).map { it.toResponse() }
        return AuditPage(items, if (hasMore) AuditCursor.encode(items.last().id) else null)
    }

    /**
     * Stored timestamps have microsecond precision and the JDBC driver rounds finer bounds, which could flip a
     * boundary row. For both `>= from` and `< to` over microsecond-aligned data, rounding the bound UP to the next
     * microsecond is exact, so a sub-microsecond bound never includes or excludes the wrong row.
     */
    private fun ceilToMicros(instant: Instant): Instant {
        val truncated = instant.truncatedTo(ChronoUnit.MICROS)
        return if (truncated == instant) instant else truncated.plus(1, ChronoUnit.MICROS)
    }

    private inline fun <reified E : Enum<E>> parseEnum(raw: String, name: String): E =
        enumValues<E>().firstOrNull { it.name == raw } ?: throw IllegalArgumentException("Unknown '$name' value")

    private companion object {
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 200
    }
}
