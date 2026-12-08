-- Captures who submitted, straight from the gateway-stamped JWT headers at
-- presigned-url time. The lecturer's per-assignment list resolves code/name from
-- class_students, but that join needs roster.student_user_id — rows the student
-- has not self-linked yet (StudentIdentityService.linkStudent runs on the
-- student's own reads only) leave the lecturer a raw user id. Storing the
-- submitter's email lets course-service fall back to binding roster rows by the
-- same email rule linkStudentIdentity trusts; the declared name covers students
-- of no class at all. Rows created before this migration keep NULL and stay
-- id-fallbacks — historical identity cannot be reconstructed retroactively.
ALTER TABLE submissions ADD COLUMN IF NOT EXISTS student_email VARCHAR(255);
ALTER TABLE submissions ADD COLUMN IF NOT EXISTS student_name VARCHAR(255);
