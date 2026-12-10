-- Admin identity + audit (Phase 19). One migration for the whole phase so V27 stays free for Phase 20 (user_sanctions).
--
-- admins: the operator identity, a trust domain separate from users (ADM-01). Single role: `role` defaults to 'ADMIN' and a CHECK
-- allows only that value. The normalized (lowercase) email is the identity: chk_admins_email_lowercase + uq_admins_email stop two
-- operators that differ only by case. TOTP secret is stored encrypted (totp_secret_enc); totp_last_used_step is the replay guard
-- (D-03); recovery_request_id makes the env-driven TOTP reset idempotent per request id (D-02).
CREATE TABLE admins (
    id                        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email                     VARCHAR(255) NOT NULL,
    password_hash             VARCHAR(100) NOT NULL,
    role                      VARCHAR(16)  NOT NULL DEFAULT 'ADMIN',
    enabled                   BOOLEAN      NOT NULL DEFAULT TRUE,
    must_change_password      BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_attempts           INTEGER      NOT NULL DEFAULT 0,
    failure_window_started_at TIMESTAMPTZ,
    locked_until              TIMESTAMPTZ,
    totp_secret_enc           TEXT,
    totp_confirmed_at         TIMESTAMPTZ,
    totp_last_used_step       BIGINT,
    recovery_request_id       VARCHAR(128),
    password_changed_at       TIMESTAMPTZ,
    created_by_admin_id       UUID REFERENCES admins(id),
    created_at                TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at                TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_admins_email UNIQUE (email),
    CONSTRAINT chk_admins_email_lowercase CHECK (email = lower(email)),
    CONSTRAINT chk_admins_role CHECK (role IN ('ADMIN'))
);

-- admin_sessions: one row per login. Access tokens carry the session id; a revoked or expired session stops working at once.
CREATE TABLE admin_sessions (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id       UUID         NOT NULL REFERENCES admins(id) ON DELETE CASCADE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at     TIMESTAMPTZ  NOT NULL,
    revoked_at     TIMESTAMPTZ,
    revoked_reason VARCHAR(32),
    ip             VARCHAR(45),
    user_agent     VARCHAR(512)
);

CREATE INDEX idx_admin_sessions_admin ON admin_sessions(admin_id);

-- admin_refresh_tokens: only the hash of a refresh token is stored. used_at is the single-use claim target (rotation); the
-- entity and repository for this table are declared by a later plan of this phase.
CREATE TABLE admin_refresh_tokens (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id UUID         NOT NULL REFERENCES admin_sessions(id) ON DELETE CASCADE,
    token_hash VARCHAR(64)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ  NOT NULL,
    used_at    TIMESTAMPTZ,
    CONSTRAINT uq_admin_refresh_tokens_hash UNIQUE (token_hash)
);

CREATE INDEX idx_admin_refresh_tokens_session ON admin_refresh_tokens(session_id);

-- admin_audit_log (D-09): append-only evidence store. The BIGINT identity id is the strict ordering key (occurred_at can tie);
-- occurred_at defaults to clock_timestamp() but the application stamps it from its injectable Clock. actor_admin_id and
-- attempted_email are nullable (a failed login has no actor; a system action has no email). `details` is TEXT, never jsonb,
-- and `ip` is VARCHAR(45), never inet, so Hibernate maps both without custom types.
CREATE TABLE admin_audit_log (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at     TIMESTAMPTZ  NOT NULL DEFAULT clock_timestamp(),
    actor_admin_id  UUID REFERENCES admins(id),
    attempted_email VARCHAR(255),
    action          VARCHAR(64)  NOT NULL,
    target_type     VARCHAR(32),
    target_id       VARCHAR(64),
    reason          TEXT,
    outcome         VARCHAR(16)  NOT NULL,
    ip              VARCHAR(45),
    user_agent      VARCHAR(512),
    details         TEXT,
    CONSTRAINT chk_admin_audit_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE'))
);

-- Immutability (D-10): UPDATE/DELETE are rejected per row, TRUNCATE per statement. No REVOKE-based role split (deferred by D-10).
CREATE OR REPLACE FUNCTION admin_audit_log_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'admin_audit_log is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_admin_audit_log_no_update_delete
    BEFORE UPDATE OR DELETE ON admin_audit_log
    FOR EACH ROW EXECUTE FUNCTION admin_audit_log_immutable();

CREATE TRIGGER trg_admin_audit_log_no_truncate
    BEFORE TRUNCATE ON admin_audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION admin_audit_log_immutable();

CREATE INDEX idx_admin_audit_actor       ON admin_audit_log (actor_admin_id, id DESC);
CREATE INDEX idx_admin_audit_action      ON admin_audit_log (action, id DESC);
CREATE INDEX idx_admin_audit_target      ON admin_audit_log (target_type, target_id, id DESC);
CREATE INDEX idx_admin_audit_occurred_at ON admin_audit_log (occurred_at, id DESC);
