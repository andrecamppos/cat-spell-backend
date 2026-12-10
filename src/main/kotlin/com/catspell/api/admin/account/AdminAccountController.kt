package com.catspell.api.admin.account

import com.catspell.api.admin.audit.AdminRequestMetaResolver
import com.catspell.api.admin.security.AdminPrincipal
import com.catspell.api.common.exception.AdminConflictException
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Minimal admin account-management API (D-04). The access boundary is the admin JWT filter chain: a caller without a
 * live admin session gets the generic 401 before the body is read. The acting admin is always the authenticated
 * [AdminPrincipal], never anything in the request.
 */
@RestController
@RequestMapping("/api/admin/admins")
class AdminAccountController(
    private val accountService: AdminAccountService,
    private val metaResolver: AdminRequestMetaResolver
) {

    @GetMapping
    fun list(): ResponseEntity<List<AdminSummary>> = ResponseEntity.ok(accountService.list())

    @PostMapping
    fun create(
        @Valid @RequestBody body: CreateAdminRequest,
        @AuthenticationPrincipal principal: AdminPrincipal,
        request: HttpServletRequest
    ): ResponseEntity<AdminSummary> {
        val summary = try {
            accountService.create(principal, body, metaResolver.from(request))
        } catch (_: DataIntegrityViolationException) {
            // Lost the unique-email race (the check-then-insert window); the transaction rolled back, nothing audited.
            throw AdminConflictException("ADMIN_EMAIL_EXISTS", "An admin with this email already exists")
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(summary)
    }
}
