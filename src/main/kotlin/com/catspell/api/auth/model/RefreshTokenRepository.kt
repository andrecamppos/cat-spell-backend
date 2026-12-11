package com.catspell.api.auth.model

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface RefreshTokenRepository : JpaRepository<RefreshToken, UUID> {
    fun findByToken(token: String): RefreshToken?
    fun findAllByUserAndRevokedFalse(user: User): List<RefreshToken>

    /** Revokes every still-valid refresh token of one user in a single statement (sanction time, D-09). */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.revoked = true WHERE t.user.id = :userId AND t.revoked = false")
    fun revokeAllForUser(@Param("userId") userId: UUID): Int
}
