package com.catspell.api.moderation.sanction

import com.catspell.api.moderation.model.SanctionReasonCode
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.FileSystemResource
import java.nio.file.Files
import java.nio.file.Path

/**
 * Keeps the sanction documentation honest. Plain JUnit, no Spring context: it reads `application.yml`,
 * `docs/CONFIGURATION.md`, `docs/API.md` and `docs/openapi.yaml` from the project directory and fails when a future
 * SANCTION_ placeholder, reason code or account-restriction code goes undocumented.
 */
class SanctionDocsConsistencyTest {

    private val applicationYml: String = Files.readString(Path.of("src/main/resources/application.yml"))
    private val configurationDoc: String = Files.readString(Path.of("docs/CONFIGURATION.md"))
    private val apiDoc: String = Files.readString(Path.of("docs/API.md"))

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

    /** The flattened OpenAPI file; Spring's YAML loader rejects invalid YAML and duplicate keys. */
    private val openApi: Map<String, String> by lazy {
        val factory = YamlPropertiesFactoryBean()
        factory.setResources(FileSystemResource("docs/openapi.yaml"))
        val properties = requireNotNull(factory.getObject()) { "docs/openapi.yaml produced no properties" }
        properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private fun openApiText(prefix: String): String =
        openApi.entries.filter { it.key.startsWith(prefix) }.joinToString(System.lineSeparator()) { "${it.key}=${it.value}" }

    @Test
    fun `openapi parses as yaml`() {
        assertTrue(openApi.isNotEmpty())
        assertTrue(openApi.keys.any { it.startsWith("paths./api/") }) { "no /api paths found" }
    }

    @Test
    fun `the coded problem schema lists the account codes, the reason codes and suspendedUntil`() {
        val schema = openApiText("components.schemas.CodedProblemDetail.")
        val missing = (SanctionReasonCode.entries.map { it.name } + listOf("ACCOUNT_SUSPENDED", "ACCOUNT_BANNED"))
            .filter { it !in schema }
        assertTrue(missing.isEmpty()) { "CodedProblemDetail does not mention: $missing" }
        assertTrue("suspendedUntil" in schema) { "CodedProblemDetail does not define suspendedUntil" }
        assertTrue("reasonCode" in schema) { "CodedProblemDetail does not define reasonCode" }
    }

    @Test
    fun `the shared AccountRestricted response exists`() {
        assertTrue(openApi.keys.any { it.startsWith("components.responses.AccountRestricted.") }) {
            "components.responses.AccountRestricted is missing"
        }
    }

    @Test
    fun `login and refresh declare the account restriction and register mentions the ban`() {
        listOf("login", "refresh").forEach { operation ->
            val text = openApiText("paths./api/auth/$operation.post.responses.403")
            val ok = text.contains("#/components/responses/AccountRestricted") ||
                ("ACCOUNT_SUSPENDED" in text && "ACCOUNT_BANNED" in text)
            assertTrue(ok) { "$operation 403 neither references AccountRestricted nor names both account codes" }
        }
        val register = openApiText("paths./api/auth/register.post.responses.403")
        assertTrue("ACCOUNT_BANNED" in register) { "register 403 does not mention ACCOUNT_BANNED" }
    }

    @Test
    fun `change-email 403 names both the wrong password and the banned address`() {
        val text = openApiText("paths./api/auth/change-email.post.responses.403")
        assertTrue("INVALID_CURRENT_PASSWORD" in text) { "change-email 403 does not mention INVALID_CURRENT_PASSWORD" }
        assertTrue("ACCOUNT_BANNED" in text) { "change-email 403 does not mention ACCOUNT_BANNED" }
    }

    @Test
    fun `confirm-email-change declares a 403 that names the ban`() {
        val text = openApiText("paths./api/auth/confirm-email-change.post.responses.403")
        assertTrue(text.isNotEmpty()) { "confirm-email-change has no 403 response" }
        assertTrue("ACCOUNT_BANNED" in text) { "confirm-email-change 403 does not mention ACCOUNT_BANNED" }
    }

    @Test
    fun `the API reference names both email change routes`() {
        listOf("/api/auth/change-email", "/api/auth/confirm-email-change").forEach { route ->
            assertTrue(route in apiDoc) { "docs/API.md does not mention $route" }
        }
    }

    @Test
    fun `the Account Sanctions section documents per-ban denylist ownership and the one open ban rule`() {
        val start = configurationDoc.indexOf("### Account Sanctions")
        assertTrue(start >= 0) { "no '### Account Sanctions' heading" }
        val next = configurationDoc.indexOf("\n### ", start + 1)
        val section = configurationDoc.substring(start, if (next < 0) configurationDoc.length else next).lowercase()
        listOf("email change", "last of their bans", "one open ban").forEach { phrase ->
            assertTrue(phrase in section) { "the Account Sanctions section does not contain '$phrase'" }
        }
    }

    @Test
    fun `the API reference documents the restriction contract`() {
        val tokens = listOf("ACCOUNT_SUSPENDED", "ACCOUNT_BANNED", "reasonCode", "suspendedUntil", "ACCOUNT_RESTRICTED") +
            SanctionReasonCode.entries.map { it.name }
        val missing = tokens.filter { "`$it`" !in apiDoc && "\"$it\"" !in apiDoc }
        assertTrue(missing.isEmpty()) { "docs/API.md does not document: $missing" }
    }
}
