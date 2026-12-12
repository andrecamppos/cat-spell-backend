-- Sanction integrity hardening (Phase 20 gap closure, WR-03 and the database half of WR-02).
--
-- WR-03 / D-06: banned_emails rows become owned per sanction. V27 keyed the table by the mailbox hash alone, so two accounts
-- whose emails normalize to one mailbox (a@x.com and a+1@x.com) shared one row owned by whichever ban came first; lifting that
-- ban deleted the row while the other ban was still open and the mailbox became registrable again. The key is now
-- (email_hash, source_sanction_id): one row per mailbox per owning sanction, a mailbox is denied while ANY row for its hash
-- exists, and lifting a ban deletes only the rows it owns. Still NO foreign key to users or user_sanctions (D-06: the denylist
-- survives account deletion) and still only the SHA-256 of the normalized address, never the address.
--
-- WR-02: a partial UNIQUE index lets the database refuse a second open BAN for one user. The predicate has no now(): a BAN never
-- has ends_at (chk_user_sanctions_ends), so lifted_at IS NULL alone defines an open BAN. Every writer of BAN rows must go through
-- SanctionService.ban.
--
-- Numbering: .planning research earmarked V28 for the Phase 22 reports migration; Phase 22 is not planned yet and takes the next
-- free version when it is.
--
-- Precondition: no production rows exist (no endpoint can apply a sanction before Phase 21), so no data repair is needed beyond
-- the defensive backfill below. A database holding two open BAN rows for one user cannot take the unique index and the migration
-- fails loudly instead of choosing a row to keep.

-- A legacy row without an owner becomes permanent: no sanction has the all-zero id, so no lift can ever release it.
UPDATE banned_emails SET source_sanction_id = '00000000-0000-0000-0000-000000000000' WHERE source_sanction_id IS NULL;

ALTER TABLE banned_emails DROP CONSTRAINT banned_emails_pkey;
ALTER TABLE banned_emails ALTER COLUMN source_sanction_id SET NOT NULL;
ALTER TABLE banned_emails ADD CONSTRAINT banned_emails_pkey PRIMARY KEY (email_hash, source_sanction_id);

-- The lift path deletes by sanction id and the composite key leads with email_hash.
CREATE INDEX idx_banned_emails_source_sanction ON banned_emails (source_sanction_id);

CREATE UNIQUE INDEX uq_user_sanctions_open_ban ON user_sanctions (user_id) WHERE type = 'BAN' AND lifted_at IS NULL;
