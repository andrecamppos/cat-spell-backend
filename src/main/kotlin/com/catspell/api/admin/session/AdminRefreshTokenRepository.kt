package com.catspell.api.admin.session

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/** Declaration only in plan 19-09; consumed by plans 19-10 (issue) and 19-14 (rotation). */
interface AdminRefreshTokenRepository : JpaRepository<AdminRefreshToken, UUID> {

    fun findByTokenHash(hash: String): AdminRefreshToken?

    /**
     * Single-use claim: one conditional UPDATE marks the token used only while it is unused and strictly unexpired
     * (`expiresAt > now`, so a token whose expiry equals now is rejected). Of any concurrent claims for one hash,
     * exactly one sees 1 row. Callers must run it in a read-write transaction.
     */
    @Modifying
    @Query("UPDATE AdminRefreshToken t SET t.usedAt = :now WHERE t.tokenHash = :hash AND t.usedAt IS NULL AND t.expiresAt > :now")
    fun claim(@Param("hash") hash: String, @Param("now") now: Instant): Int
}
