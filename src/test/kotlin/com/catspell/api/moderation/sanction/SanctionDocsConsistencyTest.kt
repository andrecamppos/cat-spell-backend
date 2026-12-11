package com.catspell.api.moderation.sanction

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Keeps the sanction documentation honest. Plain JUnit, no Spring context: it reads `application.yml` and
 * `docs/CONFIGURATION.md` from the project directory and fails when a future SANCTION_ placeholder goes undocumented.
 */
class SanctionDocsConsistencyTest {

    private val applicationYml: String = Files.readString(Path.of("src/main/resources/application.yml"))
    private val configurationDoc: String = Files.readString(Path.of("docs/CONFIGURATION.md"))

    private val sanctionPlaceholders: Set<String> =
        Regex("""\$\{(SANCTION_[A-Z0-9_]+)""")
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
    fun `every sanction placeholder in application yml has a row in the variable table`() {
        val undocumented = sanctionPlaceholders - documentedVariables
        assertTrue(undocumented.isEmpty()) {
            "docs/CONFIGURATION.md has no table row for: ${undocumented.sorted()}"
        }
    }

    @Test
    fun `placeholder discovery is not vacuous`() {
        assertTrue("SANCTION_GATE_TTL_SECONDS" in sanctionPlaceholders) { "discovered: $sanctionPlaceholders" }
        assertTrue("SANCTION_GATE_MAX_SIZE" in sanctionPlaceholders) { "discovered: $sanctionPlaceholders" }
    }

    private val headings: List<String> =
        Regex("""^#{2,4}\s+(.+)$""", RegexOption.MULTILINE)
            .findAll(configurationDoc)
            .map { it.value.trimStart('#').trim() }
            .toList()

    @Test
    fun `the configuration guide has an Account Sanctions section`() {
        assertTrue(headings.any { it.startsWith("Account Sanctions") }) { "no heading starting with 'Account Sanctions'" }
    }

    @Test
    fun `the Account Sanctions section names the single instance limit and the denylist`() {
        val start = configurationDoc.indexOf("### Account Sanctions")
        assertTrue(start >= 0) { "no '### Account Sanctions' heading" }
        val next = configurationDoc.indexOf("\n### ", start + 1)
        val section = configurationDoc.substring(start, if (next < 0) configurationDoc.length else next)
        assertTrue("single instance" in section.lowercase()) { "the section does not mention 'single instance'" }
        assertTrue("denylist" in section.lowercase()) { "the section does not mention 'denylist'" }
    }
}
