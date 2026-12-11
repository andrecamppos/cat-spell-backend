package com.catspell.api.admin.audit

import com.catspell.api.common.security.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component

/**
 * Builds audit request metadata from an HTTP request. The address comes from the same [ClientIpResolver] bean the
 * rate limiter uses, so the throttle and the audit trail always agree on who the client is and a forged forwarding
 * header from an untrusted peer is ignored (D-09). [AdminRequestMeta.of] bounds the values to the column sizes.
 */
@Component
class AdminRequestMetaResolver(private val clientIpResolver: ClientIpResolver) {

    fun from(request: HttpServletRequest): AdminRequestMeta =
        AdminRequestMeta.of(clientIpResolver.resolve(request), request.getHeader("User-Agent"))
}
