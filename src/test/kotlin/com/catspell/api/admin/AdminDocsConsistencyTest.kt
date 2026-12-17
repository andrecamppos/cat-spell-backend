package com.catspell.api.admin

import com.catspell.api.admin.audit.AdminAuditAction
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.FileSystemResource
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

    @Test
    fun `every audit action appears in the documentation as a backticked token`() {
        val missing = AdminAuditAction.entries.map { it.name }.filter { "`$it`" !in configurationDoc }
        assertTrue(missing.isEmpty()) { "docs/CONFIGURATION.md does not describe audit actions: $missing" }
    }

    @Test
    fun `the admin guide replaces the operator endpoints section`() {
        val headings = Regex("""^#{2,4}\s+(.+)$""", RegexOption.MULTILINE)
            .findAll(configurationDoc)
            .map { it.value.trimStart('#').trim() }
            .toList()
        assertTrue(headings.any { it.startsWith("Admin Identity") }) { "no heading starting with 'Admin Identity'" }
        assertFalse(headings.any { it == "Operator Endpoints" }) { "the retired 'Operator Endpoints' heading is still present" }
    }

    @Test
    fun `the four rate-limit families are named in the families table`() {
        val rows = configurationDoc.lines().filter { it.startsWith("|") }
        listOf("Auth", "Waitlist join", "Operator auth", "Operator API").forEach { family ->
            assertTrue(rows.any { it.startsWith("| $family |") }) { "no families table row for '$family'" }
        }
    }

    /** The flattened OpenAPI file; Spring's YAML loader rejects invalid YAML and duplicate keys. */
    private val openApi: Map<String, String> by lazy {
        val factory = YamlPropertiesFactoryBean()
        factory.setResources(FileSystemResource("docs/openapi.yaml"))
        val properties = requireNotNull(factory.getObject()) { "docs/openapi.yaml produced no properties" }
        properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    @Test
    fun `openapi parses as yaml`() {
        assertTrue(openApi.isNotEmpty())
        assertTrue(openApi.keys.any { it.startsWith("paths./api/") }) { "no /api paths found" }
    }

    @Test
    fun `every admin route has an operation and no extra admin route is documented`() {
        val missing = ADMIN_ROUTES.filter { (method, path) -> "paths.$path.$method.operationId" !in openApi }
        assertTrue(missing.isEmpty()) { "docs/openapi.yaml lacks operations for: $missing" }

        val documented = openApi.keys
            .mapNotNull { Regex("""^paths\.(/api/admin[^\s]*?)\.(get|post|put|patch|delete)\.operationId$""").find(it) }
            .map { it.groupValues[2] to it.groupValues[1] }
            .toSet()
        assertTrue(documented == ADMIN_ROUTES.toSet()) {
            "documented admin routes differ from the real ones: extra=${documented - ADMIN_ROUTES.toSet()} missing=${ADMIN_ROUTES.toSet() - documented}"
        }
    }

    @Test
    fun `the admin bearer scheme replaces the shared secret scheme`() {
        assertTrue(openApi["components.securitySchemes.adminBearer.type"] == "http")
        assertTrue(openApi["components.securitySchemes.adminBearer.scheme"] == "bearer")
        assertFalse(openApi.keys.any { it.startsWith("components.securitySchemes.adminToken") }) {
            "the retired adminToken scheme is still defined"
        }

        // No admin operation names any scheme other than adminBearer.
        val schemeRefs = Regex("""^paths\./api/admin[^\s]*?\.(?:get|post|put|patch|delete)\.security\[\d+]\.([A-Za-z0-9_]+)""")
        val others = openApi.keys.mapNotNull { schemeRefs.find(it)?.groupValues?.get(1) }.filter { it != "adminBearer" }
        assertTrue(others.isEmpty()) { "admin operations reference other schemes: $others" }

        // login, totp and refresh authenticate from the request body and declare an empty security list.
        listOf("login", "totp", "refresh").forEach { step ->
            val key = "paths./api/admin/auth/$step.post.security"
            assertTrue(key in openApi && openApi[key] == "") { "$step must declare an empty security list" }
        }
        // Every other admin operation, apart from change-password, must demand adminBearer.
        val optionalBearer = setOf("post" to "/api/admin/auth/change-password")
        val unprotected = ADMIN_ROUTES.filter { route ->
            route !in optionalBearer &&
                route.second.removePrefix("/api/admin/auth/") !in setOf("login", "totp", "refresh") &&
                openApi.keys.none { it.startsWith("paths.${route.second}.${route.first}.security[") && it.contains(".adminBearer") }
        }
        assertTrue(unprotected.isEmpty()) { "operations without adminBearer: $unprotected" }
    }

    @Test
    fun `the admin schemas are defined`() {
        val expected = listOf(
            "AdminLoginRequest", "AdminLoginResponse", "AdminTotpRequest", "AdminSessionResponse",
            "AdminRefreshRequest", "AdminChangePasswordRequest", "AdminSummary", "CreateAdminRequest",
            "ResetAdminPasswordRequest", "AdminActionRequest", "AuditPage", "AuditEntryResponse",
            "ConvertWaitlistRequest", "WarnUserRequest", "WarnUserResponse", "SuspendUserRequest", "SuspendUserResponse",
            "BanUserRequest", "BanUserResponse", "LiftSanctionRequest", "LiftSanctionResponse",
            "RemovePhotoRequest", "RemovePhotoResponse", "ApprovePhotoRequest", "ApprovePhotoResponse", "PhotoReviewQueuePage", "PhotoReviewQueueItem",
            "ReportActionRequest", "ReportStateResponse", "ReportGroupResponse", "ReportGroupPage",
            "ReportDetailResponse", "ReportDetailPage", "ResolveReportRequest", "ResolveReportResponse",
            "BulkResolveReportsRequest", "BulkResolveReportsResponse", "RevealReporterResponse", "RevealedReporter",
            "ReportStatus", "ReportOutcome", "PhotoReportRequest"
        )
        val missing = expected.filter { name -> openApi.keys.none { it.startsWith("components.schemas.$name.") } }
        assertTrue(missing.isEmpty()) { "components.schemas lacks: $missing" }
    }

    @Test
    fun `the audit action filter lists every audit action`() {
        val actionIndex = openApi.entries
            .firstNotNullOfOrNull { Regex("""^paths\./api/admin/audit\.get\.parameters\[(\d+)]\.name$""").find(it.key)?.takeIf { _ -> it.value == "action" } }
            ?.groupValues?.get(1)
        assertTrue(actionIndex != null) { "the audit list has no `action` parameter" }
        val enumKey = Regex("""^paths\./api/admin/audit\.get\.parameters\[$actionIndex]\.schema\.enum\[\d+]$""")
        val documented = openApi.entries.filter { enumKey.matches(it.key) }.map { it.value }.toSet()
        val known = AdminAuditAction.entries.map { it.name }.toSet()
        assertTrue((known - documented).isEmpty()) { "the audit list `action` parameter lacks: ${known - documented}" }
        assertTrue((documented - known).isEmpty()) { "the audit list `action` parameter names unknown actions: ${documented - known}" }
    }

    @Test
    fun `the warn suspend and ban requests define the optional reportId link`() {
        listOf("WarnUserRequest", "SuspendUserRequest", "BanUserRequest").forEach { schema ->
            assertTrue("components.schemas.$schema.properties.reportId.type" in openApi) {
                "$schema has no reportId property"
            }
            assertFalse(openApi.keys.any { it.startsWith("components.schemas.$schema.required") && openApi[it] == "reportId" }) {
                "$schema must not require reportId"
            }
        }
    }

    private companion object {
        /** Method and path of every admin route, matching the controllers. */
        val ADMIN_ROUTES: List<Pair<String, String>> = listOf(
            "post" to "/api/admin/auth/login",
            "post" to "/api/admin/auth/totp",
            "post" to "/api/admin/auth/refresh",
            "post" to "/api/admin/auth/logout",
            "post" to "/api/admin/auth/change-password",
            "post" to "/api/admin/invites",
            "get" to "/api/admin/waitlist",
            "post" to "/api/admin/waitlist/{id}/invite",
            "get" to "/api/admin/admins",
            "post" to "/api/admin/admins",
            "post" to "/api/admin/admins/{id}/disable",
            "post" to "/api/admin/admins/{id}/enable",
            "post" to "/api/admin/admins/{id}/reset-totp",
            "post" to "/api/admin/admins/{id}/reset-password",
            "post" to "/api/admin/admins/{id}/unlock",
            "post" to "/api/admin/users/{id}/warn",
            "post" to "/api/admin/users/{id}/suspend",
            "post" to "/api/admin/users/{id}/ban",
            "post" to "/api/admin/users/{id}/lift",
            "post" to "/api/admin/photos/{type}/{photoId}/remove",
            "post" to "/api/admin/photos/{type}/{photoId}/approve",
            "get" to "/api/admin/photos/review-queue",
            "get" to "/api/admin/audit",
            "get" to "/api/admin/reports/groups",
            "get" to "/api/admin/reports/groups/{reportedUserId}",
            "post" to "/api/admin/reports/{id}/claim",
            "post" to "/api/admin/reports/{id}/release",
            "post" to "/api/admin/reports/{id}/takeover",
            "post" to "/api/admin/reports/{id}/resolve",
            "post" to "/api/admin/reports/{id}/dismiss",
            "post" to "/api/admin/reports/bulk-resolve",
            "post" to "/api/admin/reports/{id}/reveal-reporter"
        )
    }
}
