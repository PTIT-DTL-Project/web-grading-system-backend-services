-- Drops the dead Vietnamese-fold search columns on assignments.
--
-- History: V9__2026-11-12__assignment_search_fold.sql added title_folded /
-- topic_folded (+ SearchText util, entity fields, folded LIKE search) for an
-- accent/case-insensitive assignment search. The feature was reverted before it
-- was ever committed: git log --all -S "title_folded" is empty, no Java source
-- references the columns, and V9 never existed in the repository. The columns
-- ended up in the dev database only because the migration SQL was applied
-- out-of-band (never through Flyway), so no flyway_schema_history row for
-- version 9 exists and this replacement V9 applies cleanly.
--
-- Idempotent by design: on a database that never got the manual run (fresh
-- envs, other deployments) every statement is a no-op, so the file is safe
-- everywhere the code ships. Review: 2026-12-08, user report — orphan columns
-- with no owning code must not linger in the schema.
DROP INDEX IF EXISTS idx_assignments_title_folded;
DROP INDEX IF EXISTS idx_assignments_topic_folded;
ALTER TABLE assignments DROP COLUMN IF EXISTS title_folded;
ALTER TABLE assignments DROP COLUMN IF EXISTS topic_folded;
