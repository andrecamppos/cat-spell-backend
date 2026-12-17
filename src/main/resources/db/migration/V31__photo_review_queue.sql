-- Photo review queue (Phase 23, D-01, D-02, D-03, D-14).
--
-- Every photo row carries a review state: review_status is PENDING_REVIEW while a moderator has not yet looked at a freshly
-- confirmed upload, and APPROVED once someone has (or when nobody needs to). reviewed_at and reviewed_by_admin_id record the
-- approval and stay NULL while the photo is still PENDING_REVIEW. There is no separate review table.
--
-- Unlike V29 (which says nothing is backfilled), the DEFAULT here IS the backfill: every existing row of both tables, in every
-- status (ACTIVE, PENDING, REMOVED), becomes APPROVED through the constant column default, so the queue is empty right after
-- deploy. This file contains no data-modifying statement. Only the confirm-upload paths write PENDING_REVIEW, in the same step
-- that sets status ACTIVE; a presigned-but-unconfirmed upload keeps status PENDING and the APPROVED default and is never queued.
-- Review state never hides a photo from anyone: readers filter on status only (D-14).
--
-- The default test profile builds the schema from the entities with create-drop and does not run this file, so only the
-- Flyway-real tests prove the CHECKs, the foreign keys and the partial indexes. Adding a column with a constant NOT NULL default
-- is a metadata-only change on PostgreSQL 11 and later (assumption A1): no table rewrite is expected, but note it for the
-- deploy window because ALTER TABLE still takes a brief ACCESS EXCLUSIVE lock.
ALTER TABLE user_photos
    ADD COLUMN review_status        VARCHAR(16) NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN reviewed_at          TIMESTAMPTZ,
    ADD COLUMN reviewed_by_admin_id UUID REFERENCES admins(id);

ALTER TABLE cat_photos
    ADD COLUMN review_status        VARCHAR(16) NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN reviewed_at          TIMESTAMPTZ,
    ADD COLUMN reviewed_by_admin_id UUID REFERENCES admins(id);

-- A PENDING_REVIEW row carries no reviewer facts; the only other state is APPROVED.
ALTER TABLE user_photos
    ADD CONSTRAINT chk_user_photos_review
    CHECK (review_status IN ('PENDING_REVIEW', 'APPROVED')
           AND (review_status = 'APPROVED' OR (reviewed_at IS NULL AND reviewed_by_admin_id IS NULL)));

ALTER TABLE cat_photos
    ADD CONSTRAINT chk_cat_photos_review
    CHECK (review_status IN ('PENDING_REVIEW', 'APPROVED')
           AND (review_status = 'APPROVED' OR (reviewed_at IS NULL AND reviewed_by_admin_id IS NULL)));

-- The queue only ever scans rows still waiting for review, oldest first.
CREATE INDEX idx_user_photos_review_pending ON user_photos (created_at, id) WHERE review_status = 'PENDING_REVIEW';
CREATE INDEX idx_cat_photos_review_pending ON cat_photos (created_at, id) WHERE review_status = 'PENDING_REVIEW';
