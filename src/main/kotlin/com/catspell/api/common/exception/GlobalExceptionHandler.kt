package com.catspell.api.common.exception

import com.catspell.api.common.security.AccountRestrictionProblem
import jakarta.validation.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {

    private val log = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)

    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Validation failed")
        problem.title = "Validation Error"
        problem.setProperty("violations", ex.bindingResult.fieldErrors.map {
            mapOf("field" to it.field, "message" to it.defaultMessage)
        })
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(problem)
    }

    @ExceptionHandler(ConstraintViolationException::class)
    fun handleConstraintViolation(ex: ConstraintViolationException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Validation failed")
        problem.title = "Validation Error"
        problem.setProperty("violations", ex.constraintViolations.map {
            mapOf("field" to it.propertyPath.toString(), "message" to it.message)
        })
        return problem
    }

    @ExceptionHandler(DuplicateEmailException::class)
    fun handleDuplicateEmail(ex: DuplicateEmailException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Email already registered")
        problem.title = "Conflict"
        return problem
    }

    @ExceptionHandler(InvalidCredentialsException::class)
    fun handleInvalidCredentials(ex: InvalidCredentialsException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Invalid credentials")
        problem.title = "Unauthorized"
        return problem
    }

    @ExceptionHandler(InvalidTokenException::class)
    fun handleInvalidToken(ex: InvalidTokenException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.message ?: "Invalid or expired token")
        problem.title = "Unauthorized"
        return problem
    }

    @ExceptionHandler(EmailNotVerifiedException::class)
    fun handleEmailNotVerified(ex: EmailNotVerifiedException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.message ?: "Email address not verified")
        problem.title = "Forbidden"
        problem.setProperty("code", "EMAIL_NOT_VERIFIED")
        return problem
    }

    @ExceptionHandler(AccountRestrictedException::class)
    fun handleAccountRestricted(ex: AccountRestrictedException): ProblemDetail {
        // Same keys as the JwtAuthenticationFilter writer (AccountRestrictionProblem). No free-text reason, report id or
        // reporter identity is ever included.
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, AccountRestrictionProblem.detail(ex.type))
        problem.title = "Forbidden"
        AccountRestrictionProblem.properties(ex.type, ex.reasonCode, ex.endsAt).forEach { (key, value) ->
            problem.setProperty(key, value)
        }
        return problem
    }

    @ExceptionHandler(InviteRequiredException::class)
    fun handleInviteRequired(ex: InviteRequiredException): ProblemDetail {
        // ONE body for invalid, consumed, AND missing-when-gated invite codes — no enumeration channel
        // (D-10, Pitfall 1). Do not branch on the failure reason.
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.message ?: "A valid invite is required to sign up")
        problem.title = "Forbidden"
        problem.setProperty("code", "INVITE_REQUIRED")
        return problem
    }

    @ExceptionHandler(AdminAuthException::class)
    fun handleAdminAuth(ex: AdminAuthException): ProblemDetail {
        // Generic admin 401 — no `code` property that hints whether the account was unknown, the password or code was
        // wrong, the account was locked, or the refresh token was invalid (D-03).
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Not authorized")
        problem.title = "Unauthorized"
        return problem
    }

    @ExceptionHandler(WaitlistEntryNotConvertibleException::class)
    fun handleWaitlistEntryNotConvertible(ex: WaitlistEntryNotConvertibleException): ProblemDetail {
        // PENDING, already INVITED, or lost a concurrent race — no invite issued, no email sent (D-10).
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Waitlist entry is not awaiting an invite")
        problem.title = "Conflict"
        problem.setProperty("code", "WAITLIST_ENTRY_NOT_CONVERTIBLE")
        return problem
    }

    @ExceptionHandler(AdminConflictException::class)
    fun handleAdminConflict(ex: AdminConflictException): ProblemDetail {
        // Business rejection of an admin-management action; the transaction rolled back and nothing was audited.
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Conflict")
        problem.title = "Conflict"
        problem.setProperty("code", ex.code)
        return problem
    }

    @ExceptionHandler(WaitlistInviteDeliveryException::class)
    fun handleWaitlistInviteDelivery(ex: WaitlistInviteDeliveryException): ProblemDetail {
        // The conversion was rolled back; the entry stays CONFIRMED so the operator can retry.
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.message ?: "Invite email could not be delivered")
        problem.title = "Bad Gateway"
        problem.setProperty("code", "WAITLIST_INVITE_DELIVERY_FAILED")
        return problem
    }

    @ExceptionHandler(UnderMinimumAgeException::class)
    fun handleUnderMinimumAge(ex: UnderMinimumAgeException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(
            HttpStatus.UNPROCESSABLE_ENTITY,
            ex.message ?: "You must be at least 18 years old to sign up"
        )
        problem.title = "Unprocessable Entity"
        problem.setProperty("code", "UNDER_MINIMUM_AGE")
        return problem
    }

    @ExceptionHandler(InvalidCurrentPasswordException::class)
    fun handleInvalidCurrentPassword(ex: InvalidCurrentPasswordException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.message ?: "Current password is incorrect")
        problem.title = "Forbidden"
        problem.setProperty("code", "INVALID_CURRENT_PASSWORD")
        return problem
    }

    @ExceptionHandler(ResourceNotFoundException::class)
    fun handleResourceNotFound(ex: ResourceNotFoundException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.message ?: "Resource not found")
        problem.title = "Not Found"
        return problem
    }

    override fun handleHttpMessageNotReadable(
        ex: HttpMessageNotReadableException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Malformed or missing request body")
        problem.title = "Bad Request"
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(problem)
    }

    @ExceptionHandler(PhotoLimitExceededException::class)
    fun handlePhotoLimitExceeded(ex: PhotoLimitExceededException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Maximum 6 photos allowed")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(InvalidPhotoTypeException::class)
    fun handleInvalidPhotoType(ex: InvalidPhotoTypeException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Only JPEG and PNG photos are allowed")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(CatLimitExceededException::class)
    fun handleCatLimitExceeded(ex: CatLimitExceededException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Maximum 5 cats allowed")
        problem.title = "Conflict"
        return problem
    }

    @ExceptionHandler(CatPhotoLimitExceededException::class)
    fun handleCatPhotoLimitExceeded(ex: CatPhotoLimitExceededException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Maximum 10 photos per cat allowed")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(ProfileIncompleteException::class)
    fun handleProfileIncomplete(ex: ProfileIncompleteException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Complete your profile to use discovery")
        problem.title = "Bad Request"
        problem.setProperty("missingFields", ex.missingFields)
        return problem
    }

    @ExceptionHandler(DuplicateSwipeException::class)
    fun handleDuplicateSwipe(ex: DuplicateSwipeException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Already swiped on this profile")
        problem.title = "Conflict"
        return problem
    }

    @ExceptionHandler(SelfSwipeException::class)
    fun handleSelfSwipe(ex: SelfSwipeException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Cannot swipe on yourself")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(SelfBlockException::class)
    fun handleSelfBlock(ex: SelfBlockException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Cannot block yourself")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(SelfReportException::class)
    fun handleSelfReport(ex: SelfReportException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Cannot report yourself")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Invalid argument")
        problem.title = "Bad Request"
        return problem
    }

    @ExceptionHandler(IllegalStateException::class)
    fun handleIllegalState(ex: IllegalStateException): ProblemDetail {
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.message ?: "Invalid state")
        problem.title = "Conflict"
        return problem
    }

    @ExceptionHandler(Exception::class)
    fun handleGenericException(ex: Exception): ProblemDetail {
        log.error("Unexpected error", ex)
        val problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred")
        problem.title = "Internal Server Error"
        return problem
    }
}
