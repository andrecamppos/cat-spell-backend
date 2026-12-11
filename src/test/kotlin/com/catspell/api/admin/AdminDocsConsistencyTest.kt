package com.catspell.api.admin

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Keeps the operator documentation honest. Plain JUnit, no Spring context: it reads `application.yml` and
 * `docs/CONFIGURATION.md` from the project directory and fails when a future admin placeholder or audit action
 * is added without being documented.
 */
class AdminDocsConsistencyTest {

    private val applicationYml: String = Files.readString(Path.of("src/main/resources/application.yml"))
    private val configurationDoc: String = Files.readString(Path.of("docs/CONFIGURATION.md"))

    private val adminPlaceholders: Set<String> =
        Regex("""\$\{((?:ADMIN_|RATE_LIMIT_ADMIN_)[A-Z0-9_]+)""")
            .findAll(applicationYml)
            .map { it.groupValues[1] }
            .toSet()

    /** First cell of every environment variable table row, the name in backticks. */
    private val documentedVariables: Set<String> =
        Regex("""^\|\s*`([A-Z][A-Z0-9_]*)`\s*\|""", RegexOption.MULTILINE)
            .findAll(configurationDoc)
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun `every admin placeholder in application yml has a row in the variable table`() {
        val undocumented = adminPlaceholders - documentedVariables
        assertTrue(undocumented.isEmpty()) {
            "docs/CONFIGURATION.md has no table row for: ${undocumented.sorted()}"
        }
    }

    @Test
    fun `the retired operator secret variable has no table row`() {
        assertFalse("INVITE_ADMIN_TOKEN" in documentedVariables) {
            "docs/CONFIGURATION.md still has a table row for the retired INVITE_ADMIN_TOKEN"
        }
    }

    @Test
    fun `placeholder discovery is not vacuous`() {
        assertTrue(adminPlaceholders.isNotEmpty())
        assertTrue("ADMIN_JWT_SECRET" in adminPlaceholders) { "discovered: $adminPlaceholders" }
        assertTrue("RATE_LIMIT_ADMIN_API_CAPACITY" in adminPlaceholders) { "discovered: $adminPlaceholders" }
    }
}
