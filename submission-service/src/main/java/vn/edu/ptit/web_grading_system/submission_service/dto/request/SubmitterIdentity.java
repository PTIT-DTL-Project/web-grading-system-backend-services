package vn.edu.ptit.web_grading_system.submission_service.dto.request;

/**
 * Who is submitting, taken from the gateway-stamped identity headers at
 * presigned-url time and stored on the row ({@code student_email}/{@code
 * student_name}, V2 migration). The lecturer's grading view resolves code/name
 * from class_students by {@code student_user_id}, but accounts that never
 * browsed after the roster import have no link — the stored email lets
 * course-service fall back to the roster's own email binding, the declared name
 * covers students belonging to no class at all.
 *
 * <p>Blank header parts are dropped, so a user without an email claim keeps
 * {@code email == null} instead of an empty string that would match nothing.
 */
// Review: 2026-12-07, user report — submission list showed raw user ids.
public record SubmitterIdentity(String email, String fullName) {

    public static SubmitterIdentity of(String email, String firstName, String lastName) {
        String name = ((firstName == null ? "" : firstName.trim()) + " "
                + (lastName == null ? "" : lastName.trim())).trim();
        String trimmedEmail = email == null || email.isBlank() ? null : email.trim();
        return new SubmitterIdentity(trimmedEmail, name.isBlank() ? null : name);
    }

    public boolean hasEmail() {
        return email != null && !email.isBlank();
    }
}
