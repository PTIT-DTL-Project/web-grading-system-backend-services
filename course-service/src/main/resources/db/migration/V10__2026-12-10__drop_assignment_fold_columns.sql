-- Drops the dead Vietnamese-fold search columns on assignments.
--
-- Pairs with V9__2026-11-12__assignment_search_fold.sql, which re-creates them
-- (that file is a reconstruction — see its header — of the fold-search migration
-- that was deleted from the repo after the feature was reverted before commit).
-- V10 removes what V9 added, so a fresh database replays the chain and lands on
-- the same schema as a database that already lived through the feature.
--
-- No Java source references these columns (revert was complete); they existed in
-- the dev DB only because the original V9 ran there on 2026-11-22.
-- Review: 2026-12-08, user report — orphan columns with no owning code must not
-- linger in the schema.
DROP INDEX IF EXISTS idx_assignments_title_folded;
DROP INDEX IF EXISTS idx_assignments_topic_folded;
ALTER TABLE assignments DROP COLUMN IF EXISTS title_folded;
ALTER TABLE assignments DROP COLUMN IF EXISTS topic_folded;
