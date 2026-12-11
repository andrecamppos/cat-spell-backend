package com.catspell.api.admin.account

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Operator identity (ADM-01), a table separate from `users`. Single role: `role` always holds "ADMIN" (V26 CHECK).
 * The email is stored lowercase (V26 CHECK); callers normalize before saving. Timestamps come from the injected
 * Clock in services, so [createdAt] and [updatedAt] have no default here.
 */
@Entity
@Table(name = "admins")
class Admin(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null,

    @Column(name = "email", nullable = false, unique = true, length = 255)
    var email: String,

    @Column(name = "password_hash", nullable = false, length = 100)
    var passwordHash: String,

    @Column(name = "role", nullable = false, length = 16)
    var role: String = "ADMIN",

    @Column(name = "enabled", nullable = false)
    var enabled: Boolean = true,

    @Column(name = "must_change_password", nullable = false)
    var mustChangePassword: Boolean = true,

    @Column(name = "failed_attempts", nullable = false)
    var failedAttempts: Int = 0,

    @Column(name = "failure_window_started_at")
    var failureWindowStartedAt: Instant? = null,

    @Column(name = "locked_until")
    var lockedUntil: Instant? = null,

    @Column(name = "totp_secret_enc", columnDefinition = "TEXT")
    var totpSecretEnc: String? = null,

    @Column(name = "totp_confirmed_at")
    var totpConfirmedAt: Instant? = null,

    @Column(name = "totp_last_used_step")
    var totpLastUsedStep: Long? = null,

    @Column(name = "recovery_request_id", length = 128)
    var recoveryRequestId: String? = null,

    @Column(name = "password_changed_at")
    var passwordChangedAt: Instant? = null,

    @Column(name = "created_by_admin_id")
    var createdByAdminId: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Admin) return false
        return id != null && id == other.id
    }

    override fun hashCode(): Int = javaClass.hashCode()
}
