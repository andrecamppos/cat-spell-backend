-- Phase 22 (Reports Triage): turns the append-only reports table into a status-bearing admin queue.
-- Flyway applies this file; the default test profile builds the schema from the entities instead (create-drop), so the
-- defaults, CHECKs, foreign keys and indexes below are proven only by the dedicated Flyway tests.

-- (a) Status, claim, outcome and photo columns. The default alone turns every legacy row into OPEN (no backfill needed).
ALTER TABLE reports
    ADD COLUMN status               VARCHAR(12)   NOT NULL DEFAULT 'OPEN',
    ADD COLUMN claimed_by_admin_id  UUID          REFERENCES admins(id),
    ADD COLUMN claimed_at           TIMESTAMPTZ,
    ADD COLUMN resolved_by_admin_id UUID          REFERENCES admins(id),
    ADD COLUMN resolved_at          TIMESTAMPTZ,
    ADD COLUMN outcome              VARCHAR(20),
    -- Polymorphic link to a warning, sanction or photo: deliberately no foreign key.
    ADD COLUMN outcome_ref_id       UUID,
    ADD COLUMN resolution_reason    VARCHAR(1000),
    -- Two source tables (user_photos, cat_photos), so no foreign key; a removed photo leaves the report intact.
    ADD COLUMN photo_type           VARCHAR(4),
    ADD COLUMN photo_id             UUID;

-- (b) The state machine is enforced by the database. outcome has no CHECK on its values: the Kotlin enum validates it, so
-- later phases can add outcomes without a migration. RESOLVED rows keep their claim columns as claim history.
ALTER TABLE reports
    ADD CONSTRAINT chk_reports_status CHECK (status IN ('OPEN', 'IN_REVIEW', 'RESOLVED')),
    ADD CONSTRAINT chk_reports_photo_ref CHECK (
        (photo_type IS NULL AND photo_id IS NULL)
        OR (photo_type IN ('USER', 'CAT') AND photo_id IS NOT NULL)
    ),
    ADD CONSTRAINT chk_reports_state CHECK (
        (status = 'OPEN'
            AND claimed_by_admin_id IS NULL AND claimed_at IS NULL
            AND outcome IS NULL AND resolved_at IS NULL AND resolved_by_admin_id IS NULL AND resolution_reason IS NULL)
        OR (status = 'IN_REVIEW'
            AND claimed_by_admin_id IS NOT NULL AND claimed_at IS NOT NULL
            AND outcome IS NULL AND resolved_at IS NULL AND resolved_by_admin_id IS NULL AND resolution_reason IS NULL)
        OR (status = 'RESOLVED'
            AND outcome IS NOT NULL AND resolved_at IS NOT NULL AND resolved_by_admin_id IS NOT NULL)
    );

-- (c) D-15: deleting a reporter account must not delete the report; a later reveal then answers reporter = null.
-- chk_reports_no_self stays valid: a NULL comparison passes a CHECK. The constraint is dropped by its PostgreSQL default
-- name WITHOUT IF EXISTS, so a wrong name fails loudly instead of silently keeping the cascade.
ALTER TABLE reports ALTER COLUMN reporter_id DROP NOT NULL;
ALTER TABLE reports DROP CONSTRAINT reports_reporter_id_fkey;
ALTER TABLE reports ADD CONSTRAINT reports_reporter_id_fkey
    FOREIGN KEY (reporter_id) REFERENCES users(id) ON DELETE SET NULL;

-- (d) Group aggregate / per-user detail, and the photo lookup used by Phase 23.
CREATE INDEX idx_reports_reported_status ON reports (reported_id, status);
CREATE INDEX idx_reports_photo ON reports (photo_type, photo_id) WHERE photo_id IS NOT NULL;
