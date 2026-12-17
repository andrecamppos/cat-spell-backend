package com.catspell.api.admin.config

import com.catspell.api.admin.security.AdminAccessDeniedHandler
import com.catspell.api.admin.security.AdminJwtAuthenticationFilter
import com.catspell.api.admin.security.AdminJwtService
import com.catspell.api.admin.session.AdminSessionRepository
import com.catspell.api.common.security.ProblemDetailAuthenticationEntryPoint
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import java.time.Clock

/**
 * The operator trust boundary (ADM-01): an order-1 chain scoped to every path under `/api/admin` plus the metrics actuator
 * endpoint (`/actuator/metrics`, D-13). Everything except the four POST
 * auth paths needs ROLE_ADMIN, which only [AdminJwtAuthenticationFilter] can grant. The filter is constructed here, not
 * exposed as a bean, so it can never be registered by Boot outside this chain.
 */
@Configuration
class AdminSecurityConfig {

    @Bean
    @Order(1)
    fun adminSecurityFilterChain(
        http: HttpSecurity,
        jwtService: AdminJwtService,
        sessions: AdminSessionRepository,
        clock: Clock,
        entryPoint: ProblemDetailAuthenticationEntryPoint,
        denied: AdminAccessDeniedHandler,
        cors: AdminCorsPolicy
    ): SecurityFilterChain {
        http
            .securityMatcher("/api/admin/**", "/actuator/metrics", "/actuator/metrics/**")
            .csrf { it.disable() }
            .cors { it.configurationSource(cors.source) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it.requestMatchers(HttpMethod.POST, *AdminJwtAuthenticationFilter.PUBLIC_AUTH_PATHS.toTypedArray())
                    .permitAll()
                it.anyRequest().hasRole("ADMIN")
            }
            .addFilterBefore(
                AdminJwtAuthenticationFilter(jwtService, sessions, clock),
                UsernamePasswordAuthenticationFilter::class.java
            )
            .exceptionHandling {
                it.authenticationEntryPoint(entryPoint)
                it.accessDeniedHandler(denied)
            }
        return http.build()
    }
}
