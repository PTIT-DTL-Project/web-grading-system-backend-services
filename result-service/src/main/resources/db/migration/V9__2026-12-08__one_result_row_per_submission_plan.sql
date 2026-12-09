-- V9__2026-12-08__one_result_row_per_submission_plan.sql — Result Service
--
-- Review: 2026-12-08 — a submission that was graded several times (each grading
-- run posts its own report, with its own step evidence: a fresh container port,
-- new faker emails) left one row per run. The student's result page consumes
-- GET /api/v1/results/{submissionId} and sums every row of a submission, so six
-- 9.00 rows for one plan rendered as 54.00/60.00.
--
-- A (submission, scope, plan) is the identity of a report, so duplicates are
-- junk whatever produced them (manual reset, reaper re-enqueue, retried POST).
-- Keep the newest row of each identity, retire the rest, then enforce the rule
-- with a unique index so a future create path cannot reintroduce it.
--
-- The index is an expression index because plan_id is NULL for a FULL run:
-- a plain (submission_id, scope, plan_id) unique index treats every NULL as
-- distinct and would not constrain FULL rows at all.

-- 1. Retire duplicate rows, keeping the newest of each identity.
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (
               PARTITION BY submission_id,
                            scope,
                            COALESCE(plan_id, '00000000-0000-0000-0000-000000000000'::uuid)
               ORDER BY completed_at DESC NULLS LAST, created_at DESC, id DESC
           ) AS rn
    FROM results
    WHERE deleted_at IS NULL
)
UPDATE results r
SET deleted_at = now(),
    is_latest = false
FROM ranked x
WHERE r.id = x.id
  AND x.rn > 1;

-- 2. Their step rows are unreachable now (reads go through result_id), so retire
--    them as well instead of leaving orphaned evidence behind.
UPDATE step_results s
SET deleted_at = now()
WHERE s.deleted_at IS NULL
  AND EXISTS (
      SELECT 1 FROM results r
      WHERE r.id = s.result_id
        AND r.deleted_at IS NOT NULL
  );

-- 3. A group whose only latest row was just retired would drop out of the
--    lecturer's latest-only view until the next report. Promote the surviving
--    row, but only when no other live row already holds the latest slot for that
--    (student, assignment, plan) — idx_results_latest is unique over it.
UPDATE results r
SET is_latest = true
WHERE r.deleted_at IS NULL
  AND NOT r.is_latest
  AND NOT EXISTS (
      SELECT 1 FROM results o
      WHERE o.deleted_at IS NULL
        AND o.is_latest
        AND o.student_id = r.student_id
        AND o.assignment_id = r.assignment_id
        AND o.plan_id IS NOT DISTINCT FROM r.plan_id
  )
  AND EXISTS (
      SELECT 1 FROM results d
      WHERE d.submission_id = r.submission_id
        AND d.scope = r.scope
        AND d.plan_id IS NOT DISTINCT FROM r.plan_id
        AND d.deleted_at IS NOT NULL
  );

-- 4. Enforce one live row per (submission, scope, plan).
CREATE UNIQUE INDEX IF NOT EXISTS uk_results_submission_scope_plan
    ON results (submission_id, scope, COALESCE(plan_id, '00000000-0000-0000-0000-000000000000'::uuid))
    WHERE deleted_at IS NULL;
