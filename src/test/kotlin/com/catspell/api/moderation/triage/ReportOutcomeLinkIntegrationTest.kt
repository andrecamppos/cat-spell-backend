package com.catspell.api.moderation.triage

import com.catspell.api.BaseIntegrationTest
import com.catspell.api.admin.ADMIN_TEST_ANCHOR
import com.catspell.api.admin.AdminSeed
import com.catspell.api.admin.AdminTestConfig
import com.catspell.api.admin.AdminTestSupport
import com.catspell.api.moderation.admin.ModerationTestSupport
import com.catspell.api.moderation.sanction.SanctionActions
import com.catspell.api.moderation.sanction.SanctionTestSupport
import com.catspell.api.moderation.service.AccountAccessGate
import com.catspell.api.moderation.service.SanctionService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * D-01 / RPT-02: the optional report link of warn, suspend and ban, and the outcome reference rules of resolve. A link is
 * validated before any write (unknown report 404, report about another user 400) and stored in the warning or sanction
 * row. A resolve reference must be a real row of the reported user that fits the outcome, else 409
 * REPORT_OUTCOME_REF_INVALID with nothing changed. Resolve never writes a warning, sanction or photo row.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminTestConfig::class)
class ReportOutcomeLinkIntegrationTest : BaseIntegrationTest() {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var s3Client: S3Client
    @Autowired lateinit var support: AdminTestSupport
    @Autowired lateinit var sanctionService: SanctionService
    @Autowired lateinit var accessGate: AccountAccessGate
    @Autowired lateinit var clock: Clock

    private lateinit var users: SanctionTestSupport
    private lateinit var fixtures: ModerationTestSupport
    private lateinit var triage: ReportTriageTestSupport
    private lateinit var sanctions: SanctionActions
    private lateinit var acting: AdminSeed
    private lateinit var reported: SanctionTestSupport.TestUser
    private lateinit var other: SanctionTestSupport.TestUser

    @BeforeEach
    fun setUp() {
        support.resetClock()
        users = SanctionTestSupport(mockMvc, objectMapper, s3Client, jdbcTemplate)
        fixtures = ModerationTestSupport(jdbcTemplate, s3Client)
        triage = ReportTriageTestSupport(jdbcTemplate)
        sanctions = SanctionActions(sanctionService, accessGate, jdbcTemplate, clock)
        acting = support.authenticated("ops@example.com")
        reported = users.registerVerifiedUser("reported@example.com")
        other = users.registerVerifiedUser("other@example.com")
    }

    // ---- helpers ----

    private fun adminPost(path: String, body: Map<String, Any?>): ResultActions =
        mockMvc.perform(
            post(path)
                .header("Authorization", support.bearer(acting.token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))
        )

    private fun action(kind: String, userId: Any, extra: Map<String, Any?> = emptyMap()): ResultActions {
        val base = mutableMapOf<String, Any?>("reasonCode" to "SPAM", "reason" to "linked action")
        if (kind == "suspend") base["durationDays"] = 3
        base.putAll(extra)
        return adminPost("/api/admin/users/$userId/$kind", base)
    }

    private fun resolve(reportId: Any, outcome: String, refId: Any? = null): ResultActions =
        adminPost("/api/admin/reports/$reportId/resolve", mapOf("outcome" to outcome, "outcomeRefId" to refId, "reason" to "recorded"))

    private fun claimed(userId: UUID, photoType: String? = null, photoId: UUID? = null): UUID =
        triage.seedReport(
            userId,
            status = "IN_REVIEW",
            claimedByAdminId = acting.admin.id!!,
            claimedAt = ADMIN_TEST_ANCHOR,
            photoType = photoType,
            photoId = photoId
        )

    private fun count(table: String): Int = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    private fun auditRows(action: String): List<Map<String, Any?>> = triage.auditRows(action)

    private fun warnId(userId: UUID): UUID {
        val result = action("warn", userId).andExpect(status().isOk).andReturn()
        return UUID.fromString(objectMapper.readTree(result.response.contentAsString)["warningId"].asString())
    }

    /** Rows resolve must never touch: warnings, sanctions and photo statuses. */
    private fun snapshot(): List<Any?> = listOf(
        count("user_warnings"),
        count("user_sanctions"),
        jdbcTemplate.queryForList("SELECT id::text, status FROM user_photos ORDER BY id::text").toString(),
        jdbcTemplate.queryForList("SELECT id::text, status FROM cat_photos ORDER BY id::text").toString()
    )

    private fun assertAccepted(reportId: UUID, outcome: String, refId: Any?) {
        val before = snapshot()
        resolve(reportId, outcome, refId).andExpect(status().isOk)
        assertEquals(before, snapshot(), "a resolve is record-only")
        assertEquals("RESOLVED", triage.reportRow(reportId)["status"])
        assertEquals(refId?.toString(), triage.reportRow(reportId)["outcome_ref_id"]?.toString())
    }

    private fun assertRefRejected(reportId: UUID, outcome: String, refId: Any?, expected: Int = 409) {
        val rowBefore = triage.reportRow(reportId)
        val auditBefore = auditRows("REPORT_RESOLVED").size + auditRows("REPORT_DISMISSED").size
        val response = resolve(reportId, outcome, refId).andExpect(status().`is`(expected))
        if (expected == 409) response.andExpect(jsonPath("$.code").value("REPORT_OUTCOME_REF_INVALID"))
        assertEquals(rowBefore, triage.reportRow(reportId), "a rejected reference leaves the report untouched")
        assertEquals("IN_REVIEW", triage.reportRow(reportId)["status"])
        assertEquals(auditBefore, auditRows("REPORT_RESOLVED").size + auditRows("REPORT_DISMISSED").size)
    }

    // ---- (a) link plumbing on warn, suspend and ban ----

    @Test
    fun `warn suspend and ban with a reportId store the link and name it in the audit details`() {
        val reportId = claimed(reported.id)

        action("warn", reported.id, mapOf("reportId" to reportId)).andExpect(status().isOk)
        action("suspend", reported.id, mapOf("reportId" to reportId)).andExpect(status().isOk)
        action("ban", reported.id, mapOf("reportId" to reportId)).andExpect(status().isOk)

        assertEquals(reportId, jdbcTemplate.queryForObject("SELECT report_id FROM user_warnings WHERE user_id = ?", UUID::class.java, reported.id))
        assertEquals(
            listOf(reportId, reportId),
            jdbcTemplate.queryForList("SELECT report_id FROM user_sanctions WHERE user_id = ? ORDER BY type", UUID::class.java, reported.id)
        )
        listOf("USER_WARNED", "USER_SUSPENDED", "USER_BANNED").forEach { name ->
            val details = auditRows(name).single()["details"].toString()
            assertTrue(details.contains("reportId=$reportId"), "$name details name the report link: $details")
        }
    }

    @Test
    fun `warn suspend and ban without a reportId leave report_id null and the details unchanged`() {
        action("warn", other.id).andExpect(status().isOk)
        action("suspend", other.id).andExpect(status().isOk)
        action("ban", other.id).andExpect(status().isOk)

        assertNull(jdbcTemplate.queryForObject("SELECT report_id FROM user_warnings WHERE user_id = ?", UUID::class.java, other.id))
        assertEquals(
            listOf(null, null),
            jdbcTemplate.queryForList("SELECT report_id FROM user_sanctions WHERE user_id = ?", UUID::class.java, other.id)
        )
        listOf("USER_WARNED", "USER_SUSPENDED", "USER_BANNED").forEach { name ->
            assertFalse(auditRows(name).single()["details"].toString().contains("reportId"), "$name details carry no link text")
        }
    }

    @Test
    fun `a ban with a reportId on an already banned user is applied false and links nothing`() {
        val existing = sanctions.ban(reported.id)
        val reportId = claimed(reported.id)
        val sanctionsBefore = count("user_sanctions")
        val auditBefore = count("admin_audit_log")

        action("ban", reported.id, mapOf("reportId" to reportId))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.applied").value(false))
            .andExpect(jsonPath("$.sanctionId").value(existing.id.toString()))

        assertEquals(sanctionsBefore, count("user_sanctions"))
        assertEquals(auditBefore, count("admin_audit_log"))
        assertNull(jdbcTemplate.queryForObject("SELECT report_id FROM user_sanctions WHERE id = ?", UUID::class.java, existing.id))
    }

    // ---- (b) rejections write nothing ----

    @Test
    fun `an unknown report a report about another user and a non-UUID reportId are refused with nothing written`() {
        val aboutOther = claimed(other.id)
        val warningsBefore = count("user_warnings")
        val sanctionsBefore = count("user_sanctions")
        val auditBefore = count("admin_audit_log")

        listOf("warn", "suspend", "ban").forEach { kind ->
            action(kind, reported.id, mapOf("reportId" to UUID.randomUUID())).andExpect(status().isNotFound)
            action(kind, reported.id, mapOf("reportId" to aboutOther)).andExpect(status().isBadRequest)
            action(kind, reported.id, mapOf("reportId" to "not-a-uuid")).andExpect(status().isBadRequest)

            assertEquals(warningsBefore, count("user_warnings"), "$kind wrote a warning")
            assertEquals(sanctionsBefore, count("user_sanctions"), "$kind wrote a sanction")
            assertEquals(auditBefore, count("admin_audit_log"), "$kind wrote an audit row")
        }
    }

    // ---- (c) reference matrix through the resolve route ----

    @Test
    fun `WARNED accepts the warning of the reported user and refuses another user's or an unknown warning`() {
        val own = warnId(reported.id)
        val others = warnId(other.id)

        assertAccepted(claimed(reported.id), "WARNED", own)
        assertRefRejected(claimed(reported.id), "WARNED", others)
        assertRefRejected(claimed(reported.id), "WARNED", UUID.randomUUID())
    }

    @Test
    fun `SUSPENDED and BANNED accept only a sanction of their own type and of the reported user`() {
        val suspension = sanctions.suspend(reported.id).id!!
        val ban = sanctions.ban(reported.id).id!!
        val othersSuspension = sanctions.suspend(other.id).id!!

        assertAccepted(claimed(reported.id), "SUSPENDED", suspension)
        assertRefRejected(claimed(reported.id), "SUSPENDED", ban)
        assertRefRejected(claimed(reported.id), "SUSPENDED", othersSuspension)
        assertAccepted(claimed(reported.id), "BANNED", ban)
        assertRefRejected(claimed(reported.id), "BANNED", suspension)
        assertRefRejected(claimed(reported.id), "BANNED", UUID.randomUUID())
    }

    @Test
    fun `PHOTO_REMOVED accepts a REMOVED photo of the reported user or their cat and refuses everything else`() {
        val removedUserPhoto = fixtures.seedUserPhoto(reported.id, status = "REMOVED", removedAt = Instant.now()).id
        val catId = UUID.fromString(users.createCat(reported.token, "Whiskers"))
        val removedCatPhoto = fixtures.seedCatPhoto(catId, status = "REMOVED", removedAt = Instant.now()).id
        val activePhoto = fixtures.seedUserPhoto(reported.id, status = "ACTIVE").id
        val othersRemoved = fixtures.seedUserPhoto(other.id, status = "REMOVED", removedAt = Instant.now()).id

        assertAccepted(claimed(reported.id), "PHOTO_REMOVED", removedUserPhoto)
        assertAccepted(claimed(reported.id), "PHOTO_REMOVED", removedCatPhoto)
        assertRefRejected(claimed(reported.id), "PHOTO_REMOVED", activePhoto)
        assertRefRejected(claimed(reported.id), "PHOTO_REMOVED", othersRemoved)
        assertRefRejected(claimed(reported.id), "PHOTO_REMOVED", UUID.randomUUID())
    }

    @Test
    fun `a photo report only accepts its own removed photo and PHOTO_REMOVED without a reference is allowed`() {
        val ownPhoto = fixtures.seedUserPhoto(reported.id, status = "REMOVED", removedAt = Instant.now()).id
        val otherPhotoOfSameUser = fixtures.seedUserPhoto(reported.id, status = "REMOVED", removedAt = Instant.now()).id

        assertRefRejected(claimed(reported.id, "USER", ownPhoto), "PHOTO_REMOVED", otherPhotoOfSameUser)
        assertAccepted(claimed(reported.id, "USER", ownPhoto), "PHOTO_REMOVED", ownPhoto)
        assertAccepted(claimed(reported.id, "USER", ownPhoto), "PHOTO_REMOVED", null)
    }

    @Test
    fun `NO_ACTION and DISMISSED with a reference are a 400`() {
        val warning = warnId(reported.id)

        assertRefRejected(claimed(reported.id), "NO_ACTION", warning, expected = 400)
        assertRefRejected(claimed(reported.id), "DISMISSED", warning, expected = 400)
    }

    // ---- (d) bulk reference ----

    @Test
    fun `a bulk reference needs every report to be about the reference's user`() {
        val warning = warnId(reported.id)
        val mine = listOf(claimed(reported.id), claimed(reported.id))
        val foreign = claimed(other.id)
        val before = (mine + foreign).map { triage.reportRow(it) }

        adminPost(
            "/api/admin/reports/bulk-resolve",
            mapOf("reportIds" to mine + foreign, "outcome" to "WARNED", "outcomeRefId" to warning, "reason" to "bulk warned")
        ).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("REPORT_OUTCOME_REF_INVALID"))
        assertEquals(before, (mine + foreign).map { triage.reportRow(it) }, "nothing is resolved")
        assertEquals(0, auditRows("REPORT_RESOLVED").size)

        adminPost(
            "/api/admin/reports/bulk-resolve",
            mapOf("reportIds" to mine, "outcome" to "WARNED", "outcomeRefId" to warning, "reason" to "bulk warned")
        ).andExpect(status().isOk)
        mine.forEach { assertEquals(warning, triage.reportRow(it)["outcome_ref_id"]) }
        assertEquals(2, auditRows("REPORT_RESOLVED").size)
    }
}
