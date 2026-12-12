package com.catspell.api.auth.model

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface UserRepository : JpaRepository<User, UUID> {
    fun findByEmail(email: String): User?
    fun existsByEmail(email: String): Boolean

    /**
     * Takes a row lock on the user so concurrent writers of one user's sanction rows serialize (WR-02). It must run
     * inside a read-write transaction (every caller is transactional); the lock is held until that transaction ends.
     * Returns the locked id, or an empty list when the user does not exist. FOR NO KEY UPDATE rather than FOR UPDATE:
     * inserts into tables that reference the user only take a key-share lock on the users row, which this lock does
     * not block.
     */
    @Query(nativeQuery = true, value = "SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE")
    fun lockById(@Param("id") id: UUID): List<UUID>
}
