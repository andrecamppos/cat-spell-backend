-- Admin moderation actions storage (Phase 21, D-06, D-13, D-15).
--
-- user_warnings: append-only warning history, one row per admin warning. A warning changes nothing about access and never
-- escalates into a sanction (D-07), so there is no status or counter column: how many warnings a user has is a count of rows.
-- user_id and admin_id have NO ON DELETE clause on purpose: warning history is never hard-deleted, so deleting a warned user
-- fails loudly until a future account-deletion feature decides on retention (same stance as user_sanctions in V27). report_id
-- is a nullable link to the report the warning answered (set from Phase 22) and is cleared if that report row is removed.
-- reason_code is validated by a Kotlin enum only (no CHECK) so later phases can add codes without a migration. No trigger of
-- any kind is placed on this table.
CREATE TABLE user_warnings (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID          NOT NULL REFERENCES users(id),
    admin_id    UUID          NOT NULL REFERENCES admins(id),
    reason_code VARCHAR(32)   NOT NULL,
    reason_text VARCHAR(1000) NOT NULL,
    report_id   UUID REFERENCES reports(id) ON DELETE SET NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

-- Per-user warning history, newest first.
CREATE INDEX idx_user_warnings_user ON user_warnings (user_id, created_at DESC);

-- Photo removal (D-13, D-15). A moderator removal soft-removes the photo: the row stays with its removal facts and the S3 object
-- is quarantined rather than deleted. quarantine_state is PENDING while the object awaits the quarantine move, then moved or
-- failed. All columns are nullable and nothing is backfilled: no existing photo is removed.
ALTER TABLE user_photos
    ADD COLUMN removed_at          TIMESTAMPTZ,
    ADD COLUMN removed_by_admin_id UUID REFERENCES admins(id),
    ADD COLUMN removal_reason_code VARCHAR(32),
    ADD COLUMN removal_reason      VARCHAR(1000),
    ADD COLUMN quarantine_state    VARCHAR(10);

ALTER TABLE cat_photos
    ADD COLUMN removed_at          TIMESTAMPTZ,
    ADD COLUMN removed_by_admin_id UUID REFERENCES admins(id),
    ADD COLUMN removal_reason_code VARCHAR(32),
    ADD COLUMN removal_reason      VARCHAR(1000),
    ADD COLUMN quarantine_state    VARCHAR(10);

-- The quarantine sweeper only ever scans rows still waiting for the move.
CREATE INDEX idx_user_photos_quarantine_pending ON user_photos (removed_at) WHERE quarantine_state = 'PENDING';
CREATE INDEX idx_cat_photos_quarantine_pending ON cat_photos (removed_at) WHERE quarantine_state = 'PENDING';
