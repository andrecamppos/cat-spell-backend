package com.catspell.api.moderation.admin

import com.catspell.api.email.service.EmailSender
import com.catspell.api.push.service.PushSendService
import io.mockk.mockk
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

/**
 * Shared fixture of every moderation action test (Phase 21): relaxed MockK replacements for the outbound email and push
 * providers, so notices are observable and can be made to fail. Importing this one class keeps all those tests on a single
 * cached Spring context. Each test must `clearMocks` on both beans in `@BeforeEach`. Bean names are unique so they never
 * collide with the production beans; `@Primary` makes them win by type.
 */
@TestConfiguration
class ModerationNoticeTestConfig {

    @Bean
    @Primary
    fun moderationNoticeEmailSender(): EmailSender = mockk(relaxed = true)

    @Bean
    @Primary
    fun moderationNoticePushSendService(): PushSendService = mockk(relaxed = true)
}
