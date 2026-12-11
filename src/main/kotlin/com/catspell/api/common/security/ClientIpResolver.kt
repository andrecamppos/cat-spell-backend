package com.catspell.api.common.security

import jakarta.servlet.http.HttpServletRequest
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The one source of truth for "which client address is this request from", shared by the rate limiter and (from
 * plan 19-04) the admin audit metadata, so the throttle and the audit always see the same address (D-09).
 *
 * The [TrustedProxyMatcher] is built at construction, so an invalid trusted-proxies entry fails bean creation (and
 * startup) loudly.
 *
 * @param trustedProxies exact IPv4/IPv6 addresses or CIDR ranges allowed to assert a client address via X-Forwarded-For
 * @param log receives the one-shot misconfiguration WARN; the rate limiter passes its own logger so the logger name is
 * unchanged
 */
class ClientIpResolver(
    trustedProxies: Set<String>,
    private val log: Logger = LoggerFactory.getLogger(ClientIpResolver::class.java)
) {

    // D-17 / current IN-05: guards the one-shot misconfiguration WARN, so it can never be used to flood the log.
    private val warnedUntrustedForwardedFor = AtomicBoolean(false)

    private val trustedProxyMatcher = TrustedProxyMatcher(trustedProxies)

    // T-17-30: an internet-facing caller controls every request header it sends but never remoteAddr, so
    // X-Forwarded-For is honored only when the directly-connecting peer is a configured trusted proxy. An untrusted
    // peer is always keyed on its own socket address and can never borrow another IP's bucket by forging the header.
    // T-17-33 / CR-01: for a trusted peer, the key is the rightmost hop that is not itself a trusted proxy, read across
    // every X-Forwarded-For header line in arrival order (Tomcat RemoteIpValve semantics). Hops to the left of it are
    // client-written and never chosen, so both appending proxies (nginx $proxy_add_x_forwarded_for, AWS ALB) and
    // overwriting proxies work. If every hop is trusted, or there is none, the peer address itself is the key.
    // D-15 / current WR-02: every hop is canonicalized (brackets and a trailing `:port` stripped, then re-rendered from
    // the parsed address bytes) before both the trust check and key selection, so `ip:port` hops, trusted hops written
    // with a port and alternative spellings all land on one bucket per address. A hop that is still not an IP literal
    // fails safe: the peer address is the key, so arbitrary hop text can never mint a fresh bucket.
    fun resolve(request: HttpServletRequest): String {
        val remoteAddr = request.remoteAddr
        if (!trustedProxyMatcher.matches(remoteAddr)) {
            // D-17: a reverse proxy missing from the trusted list makes every client share its bucket. Say so once,
            // naming the peer and the setting. The header value is never logged.
            val sentForwardedFor = request.getHeader("X-Forwarded-For") != null
            if (sentForwardedFor && warnedUntrustedForwardedFor.compareAndSet(false, true)) {
                log.warn(
                    "Ignoring X-Forwarded-For from untrusted peer {}; if this is your reverse proxy, add it to " +
                        "rate-limit.trusted-proxies (RATE_LIMIT_TRUSTED_PROXIES)",
                    remoteAddr
                )
            }
            return remoteAddr
        }
        val hops = request.getHeaders("X-Forwarded-For")?.toList().orEmpty()
            .flatMap { line -> line.split(",") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        for (hop in hops.asReversed()) {
            val canonical = TrustedProxyMatcher.canonicalize(hop) ?: return remoteAddr
            if (trustedProxyMatcher.matches(canonical)) continue
            return canonical
        }
        return remoteAddr
    }
}
