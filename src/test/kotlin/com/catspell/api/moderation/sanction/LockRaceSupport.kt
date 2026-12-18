package com.catspell.api.moderation.sanction

import org.awaitility.Awaitility.await
import org.awaitility.core.ConditionTimeoutException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Forces a lock interleaving deterministically (Phase 23.1, shared by the email-change and lift-vs-ban race tests). A
 * plain per-test class, not a bean: build it in @BeforeEach from the autowired transaction manager and JdbcTemplate.
 *
 * [holdThenRace] runs a "holder" inside one open transaction, starts a "contender" on another thread, and waits until the
 * contender is observed blocked on a lock (the blocking-pids view) before letting the holder commit. No sleep ordering. The
 * statement the contender is stuck on is returned, so a test can pin WHICH statement waits (the lock statement, not a
 * later UPDATE of the same row).
 *
 * Connection budget: holder, contender and the poll share at most 3 of the 4 Hikari connections of the test pool.
 */
class LockRaceSupport(
    transactionManager: PlatformTransactionManager,
    private val jdbcTemplate: JdbcTemplate
) {

    private val tx = TransactionTemplate(transactionManager)

    // pg_stat_activity is snapshotted per transaction, so every poll runs in its own fresh transaction on its own
    // connection: it must never reuse the holder's open transaction or it would keep seeing the first snapshot.
    private val pollTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    data class RaceOutcome<T>(val result: Result<T>, val blocked: Boolean, val blockedOn: List<String>)

    /** The text of every statement of this database that is currently waiting on a lock held by another session. */
    fun blockedStatements(): List<String> = pollTx.execute {
        jdbcTemplate.queryForList(
            "SELECT query FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock' " +
                "AND cardinality(pg_blocking_pids(pid)) > 0",
            String::class.java
        ).filterNotNull()
    }!!

    /** Runs [block] in a transaction; service calls inside it join it and keep their locks until it commits. */
    fun <T> inTx(block: () -> T): T {
        @Suppress("UNCHECKED_CAST")
        return tx.execute { block() } as T
    }

    fun <T> holdThenRace(holder: () -> Unit, contender: () -> T): RaceOutcome<T> {
        val executor = Executors.newSingleThreadExecutor()
        try {
            var future: Future<Result<T>>? = null
            var blocked = false
            var blockedOn: List<String> = emptyList()
            tx.executeWithoutResult {
                holder()
                val submitted = executor.submit(Callable { runCatching { contender() } })
                future = submitted
                try {
                    await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(25))
                        .until(Callable { submitted.isDone || blockedStatements().isNotEmpty() })
                } catch (e: ConditionTimeoutException) {
                    throw AssertionError(
                        "was never observed within 10 s: a finished contender or a statement blocked on a lock",
                        e
                    )
                }
                blocked = !submitted.isDone
                blockedOn = blockedStatements()
            }
            val result = future!!.get(30, TimeUnit.SECONDS)
            return RaceOutcome(result, blocked, blockedOn)
        } finally {
            executor.shutdownNow()
        }
    }
}
