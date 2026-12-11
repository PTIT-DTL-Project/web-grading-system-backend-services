-- Adds the Vietnamese-fold search columns on assignments (accent/case-insensitive
-- title/topic matching) plus the partial indexes the folded LIKE search used.
--
-- History note (2026-12-08): this migration originally shipped with the folded
-- search feature, ran against the dev DB on 2026-11-22, and was then DELETED from
-- the repository when the feature was reverted — without ever being committed
-- (git log --all -S "title_folded" is empty). That left flyway_schema_history
-- holding an applied V9 with no file on disk. This file is a deliberate
-- reconstruction so the history can be replayed consistently: V9 re-creates what
-- V10__2026-12-10__drop_assignment_fold_columns.sql removes. No code references
-- these columns; they exist only so the migration chain validates end-to-end.
--
-- Idempotent (IF NOT EXISTS everywhere): safe to re-run on a database that
-- already has the columns from the original run.
ALTER TABLE assignments ADD COLUMN IF NOT EXISTS title_folded VARCHAR(512) NOT NULL DEFAULT '';
ALTER TABLE assignments ADD COLUMN IF NOT EXISTS topic_folded VARCHAR(255) NOT NULL DEFAULT '';

CREATE INDEX IF NOT EXISTS idx_assignments_title_folded
    ON assignments (title_folded)
    WHERE (deleted_at IS NULL);
CREATE INDEX IF NOT EXISTS idx_assignments_topic_folded
    ON assignments (topic_folded)
    WHERE (deleted_at IS NULL);
