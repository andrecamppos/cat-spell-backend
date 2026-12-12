-- Sanction enforcement storage (Phase 20, D-07 and D-06).
--
-- user_sanctions: append-only sanction history, one row per suspension or ban. No status column is added to users; whether a
-- user is sanctioned is derived lazily from these rows (open = lifted_at IS NULL AND (ends_at IS NULL OR ends_at > now)), so a
-- suspension expires without any scheduled job. A SUSPENSION always has an end date and a BAN never has one: the database
-- refuses every other combination (chk_user_sanctions_ends). user_id has NO ON DELETE clause on purpose: sanction history is
-- never hard-deleted, so deleting a sanctioned user fails loudly until a future account-deletion feature decides on retention.
-- reason_code is validated by a Kotlin enum only (no CHECK) so later phases can add codes without a migration.
CREATE TABLE user_sanctions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID          NOT NULL REFERENCES users(id),
    type                VARCHAR(12)   NOT NULL,
    reason_code         VARCHAR(32)   NOT NULL,
    reason_text         VARCHAR(1000),
    starts_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    ends_at             TIMESTAMPTZ,
    lifted_at           TIMESTAMPTZ,
    lifted_by_admin_id  UUID REFERENCES admins(id),
    created_by_admin_id UUID          NOT NULL REFERENCES admins(id),
    report_id           UUID REFERENCES reports(id) ON DELETE SET NULL,
    CONSTRAINT chk_user_sanctions_type CHECK (type IN ('SUSPENSION', 'BAN')),
    CONSTRAINT chk_user_sanctions_ends CHECK (
        (type = 'BAN' AND ends_at IS NULL) OR (type = 'SUSPENSION' AND ends_at IS NOT NULL)
    )
);

-- Active-sanction lookups (the feed, match and chat gates) only ever care about rows that were not lifted.
CREATE INDEX idx_user_sanctions_active ON user_sanctions (user_id) WHERE lifted_at IS NULL;

-- banned_emails: the registration denylist (D-06). One row per banned mailbox, keyed by the SHA-256 hex of the normalized
-- address (trim, lowercase, strip a +suffix); the raw address is never stored. Deliberately NO foreign keys: a row must survive
-- deleting the user or the sanction it came from, otherwise a banned person could simply re-register.
CREATE TABLE banned_emails (
    email_hash         VARCHAR(64) PRIMARY KEY,
    source_user_id     UUID,
    source_sanction_id UUID,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
