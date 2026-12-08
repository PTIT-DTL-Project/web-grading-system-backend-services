package vn.edu.ptit.web_grading_system.course_service.service;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import vn.edu.ptit.web_grading_system.course_service.client.ResultServiceClient;
import vn.edu.ptit.web_grading_system.course_service.client.SubmissionInternalClient;
import vn.edu.ptit.web_grading_system.course_service.dto.response.StudentResultResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.response.SubmissionResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.ClassStudent;
import vn.edu.ptit.web_grading_system.course_service.exception.ResourceNotFoundException;
import vn.edu.ptit.web_grading_system.course_service.repository.AssignmentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.ClassStudentRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AssignmentGradingService} ownership, roster mapping and downstream-call behaviour
 * (plan role-split-result-apis-v1.0).
 *
 * <p>The first test of each pair is the important one: the owner check must fail <em>before</em>
 * any Feign interaction, so an assignment this lecturer does not own is never forwarded to
 * result-service or submission-service. Without that ordering the endpoint would leak
 * existence of foreign ids even though it answers 404.
 */
class AssignmentGradingServiceTest {

    private static final UUID OWNER = UUID.fromString("2d93941a-4221-458b-a03d-43bd6315d02e");
    private static final UUID CLASS_ID = UUID.fromString("6f3d6d6e-0000-4000-8000-000000000001");
    private static final UUID ASSIGNMENT_ID = UUID.fromString("6f3d6d6e-0000-4000-8000-000000000007");
    private static final UUID STUDENT = UUID.fromString("3e0b0d0b-0000-4000-8000-000000000006");

    private final AssignmentRepository assignmentRepository = Mockito.mock(AssignmentRepository.class);
    private final ClassStudentRepository classStudentRepository = Mockito.mock(ClassStudentRepository.class);
    private final ResultServiceClient resultServiceClient = Mockito.mock(ResultServiceClient.class);
    private final SubmissionInternalClient submissionInternalClient =
            Mockito.mock(SubmissionInternalClient.class);
    private final Tracer tracer = Mockito.mock(Tracer.class);
    private final Span span = Mockito.mock(Span.class);
    private final Tracer.SpanInScope spanInScope = Mockito.mock(Tracer.SpanInScope.class);

    private AssignmentGradingService service() {
        when(tracer.nextSpan()).thenReturn(span);
        when(span.name(any(String.class))).thenReturn(span);
        when(span.start()).thenReturn(span);
        when(tracer.withSpan(any(Span.class))).thenReturn(spanInScope);
        return new AssignmentGradingService(
                assignmentRepository, classStudentRepository,
                resultServiceClient, submissionInternalClient, tracer);
    }

    private static Assignment ownedAssignment() {
        Assignment assignment = new Assignment();
        assignment.setOwnerId(OWNER);
        assignment.setClassId(CLASS_ID);
        return assignment;
    }

    private static ClassStudent rostered(String studentCode, String studentName) {
        ClassStudent student = new ClassStudent();
        student.setClassId(CLASS_ID);
        student.setStudentCode(studentCode);
        student.setStudentName(studentName);
        student.setStudentUserId(STUDENT);
        return student;
    }

    private static ClassStudent rostered(UUID studentUserId, String studentCode, String studentName) {
        ClassStudent student = new ClassStudent();
        student.setClassId(CLASS_ID);
        student.setStudentCode(studentCode);
        student.setStudentName(studentName);
        student.setStudentUserId(studentUserId);
        return student;
    }

    /** Roster row imported from CSV: email present, user not linked yet. */
    private static ClassStudent rosteredWithEmail(String studentCode, String studentName, String email) {
        ClassStudent student = new ClassStudent();
        student.setClassId(CLASS_ID);
        student.setStudentCode(studentCode);
        student.setStudentName(studentName);
        student.setEmail(email);
        return student;
    }

    private static StudentResultResponse group() {
        return StudentResultResponse.builder()
                .studentUserId(STUDENT)
                .exerciseScore(new BigDecimal("8.50"))
                .results(List.of())
                .build();
    }

    private void ownerExistsOnMyClass() {
        when(assignmentRepository.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER))
                .thenReturn(Optional.of(ownedAssignment()));
    }

    // --- results ---------------------------------------------------------------

    @Test
    void results_refusesAnUnownedAssignmentBeforeAnyFeignCall() {
        when(assignmentRepository.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER))
                .thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service().results(ASSIGNMENT_ID, OWNER, null, false, null, null));

        // Forwarding would turn this endpoint into an oracle for foreign assignment ids.
        verifyNoInteractions(resultServiceClient, submissionInternalClient);
    }

    @Test
    void results_addsTheRosterCodeAndNameTheDataServiceCannotKnow() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered("SV0001", "Nguyen Van A")));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, false))
                .thenReturn(List.of(group()));

        List<StudentResultResponse> out = service().results(ASSIGNMENT_ID, OWNER, null, false, null, null).getContent();

        assertEquals(1, out.size());
        assertEquals("SV0001", out.get(0).getStudentCode());
        assertEquals("Nguyen Van A", out.get(0).getStudentName());
        assertEquals(STUDENT, out.get(0).getStudentUserId());
    }

    @Test
    void results_studentCodeUnknownToThisClassReturnsEmptyWithoutCallingResultService() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered("SV0001", "Nguyen Van A")));

        assertTrue(service().results(ASSIGNMENT_ID, OWNER, "NOPE", false, null, null).getContent().isEmpty());

        verifyNoInteractions(resultServiceClient);
    }

    @Test
    void results_aKnownStudentCodeNarrowsTheDownstreamQueryAndIsTrimmed() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered("SV0001", "Nguyen Van A")));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, STUDENT, false))
                .thenReturn(List.of(group()));

        List<StudentResultResponse> out = service().results(ASSIGNMENT_ID, OWNER, " SV0001 ", false, null, null).getContent();

        assertEquals(1, out.size());
        // The roster code is translated here — only course-service can do it — so the data
        // service never has to know what a student code is.
        verify(resultServiceClient).assignmentResults(ASSIGNMENT_ID, STUDENT, false);
    }

    @Test
    void results_studentWithNullUserIdReturnsEmptyWithoutCallingResultService() {
        ownerExistsOnMyClass();
        ClassStudent student = rostered("SV0001", "Nguyen Van A");
        student.setStudentUserId(null);
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(student));

        assertTrue(service().results(ASSIGNMENT_ID, OWNER, "SV0001", false, null, null).getContent().isEmpty());

        verifyNoInteractions(resultServiceClient);
    }

    @Test
    void results_forwardsIncludeStepsSoTheClassWideReadStaysCheap() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID)).thenReturn(List.of());
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, true))
                .thenReturn(List.of());

        service().results(ASSIGNMENT_ID, OWNER, null, true, null, null);

        verify(resultServiceClient).assignmentResults(ASSIGNMENT_ID, null, true);
    }

    @Test
    void results_aStudentGoneFromTheRosterKeepsTheirRowWithNullCode() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID)).thenReturn(List.of());
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, false))
                .thenReturn(List.of(group()));

        // Dropped row (now skipped via page impl) keeps the class view honest.
        Page<StudentResultResponse> page = service().results(ASSIGNMENT_ID, OWNER, null, false, null, null);
        List<StudentResultResponse> out = page.getContent();
        assertEquals(1, out.size());
        assertEquals(STUDENT, out.get(0).getStudentUserId());
        assertNull(out.get(0).getStudentCode());
        assertNull(out.get(0).getStudentName());
    }

    // --- "all students incl. non-submitters show 0" (review: 2026-10-18) -------------------

    @Test
    void results_wholeClassViewSynthesizesZeroRowsForStudentsWithoutResults() {
        // Two students on the roster; only one has a result row from result-service.
        UUID sv2 = UUID.fromString("4f1c1e1c-0000-4000-8000-000000000007");
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered(STUDENT, "SV0001", "Nguyen Van A"),
                        rostered(sv2, "SV0002", "Tran Van B")));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, false))
                .thenReturn(List.of(group())); // only SV0001 has results

        List<StudentResultResponse> out = service().results(ASSIGNMENT_ID, OWNER, null, false, null, null).getContent();

        assertEquals(2, out.size());
        // Real result row keeps its scored value, sorted by code first.
        StudentResultResponse a = out.get(0);
        assertEquals("SV0001", a.getStudentCode());
        assertEquals(new BigDecimal("8.50"), a.getExerciseScore());
        // Non-submitter synthesised with a temporary 0 and empty evidence.
        StudentResultResponse b = out.get(1);
        assertEquals("SV0002", b.getStudentCode());
        assertEquals(BigDecimal.ZERO, b.getExerciseScore());
        assertTrue(b.getResults().isEmpty());
    }

    @Test
    void results_studentCodeFilterSuppressesSynthesisForUnknownOnlyReturnsTheOneStudent() {
        UUID sv2 = UUID.fromString("4f1c1e1c-0000-4000-8000-000000000007");
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered(STUDENT, "SV0001", "Nguyen Van A"),
                        rostered(sv2, "SV0002", "Tran Van B")));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, sv2, false))
                .thenReturn(List.of(StudentResultResponse.builder()
                        .studentUserId(sv2)
                        .exerciseScore(new BigDecimal("0"))
                        .results(List.of())
                        .build()));

        // Single-student view: no synthesis, the 0 (or any score) for SV0002 only.
        List<StudentResultResponse> out = service().results(ASSIGNMENT_ID, OWNER, "SV0002", false, null, null).getContent();
        assertEquals(1, out.size());
        assertEquals(sv2, out.get(0).getStudentUserId());
        assertEquals("SV0002", out.get(0).getStudentCode());
    }

    @Test
    void results_scopeAndEvidenceSurviveDeserialization() throws Exception {
        // Locks the result-service → course-service wire contract: scope plus
        // the A2 evidence fields must land on the mirror DTOs (unknown fields
        // would be silently dropped, starving the lecturer evidence view).
        // Review: 2026-10-12, lecturer detail parity.
        String json = """
                {"studentUserId":"%s","studentCode":"SV0001","studentName":"N",
                 "exerciseScore":8.50,
                 "results":[{"id":"%s","submissionId":"%s","assignmentId":"%s",
                   "studentId":"%s","planId":null,"planWeight":1,"scope":"FULL",
                   "score":8.50,"maxScore":10.00,"status":"DONE","summaryLog":"s",
                   "latest":true,"startedAt":null,"completedAt":null,
                   "steps":[{"id":"%s","planId":null,"stepId":"%s","stepOrder":1,
                     "stepName":"s","stepType":"HTTP_REQUEST","passed":false,
                     "skipped":false,"weight":1,"score":0.00,
                     "actualValue":"{}","expectedValue":null,
                     "errorMessage":"status: expected 200, got 404",
                     "durationMs":45,"assertionDetails":"[{\\"kind\\":\\"status\\"}]",
                     "extractedVars":null,"requestUrl":"http://x/y",
                     "requestBody":null,"responseStatus":404}]}]}"""
                .formatted(STUDENT, UUID.randomUUID(), UUID.randomUUID(), ASSIGNMENT_ID,
                        STUDENT, UUID.randomUUID(), UUID.randomUUID());
        tools.jackson.databind.ObjectMapper mapper = new tools.jackson.databind.ObjectMapper();
        StudentResultResponse group = mapper.readValue(json, StudentResultResponse.class);

        assertEquals("FULL", group.getResults().get(0).getScope());
        assertEquals("status: expected 200, got 404",
                group.getResults().get(0).getSteps().get(0).getErrorMessage());
        assertEquals("[{\"kind\":\"status\"}]",
                group.getResults().get(0).getSteps().get(0).getAssertionDetails());
        assertEquals("http://x/y",
                group.getResults().get(0).getSteps().get(0).getRequestUrl());
        assertEquals(404,
                group.getResults().get(0).getSteps().get(0).getResponseStatus());
    }

    // --- submissions -----------------------------------------------------------

    @Test
    void submissions_refusesAnUnownedAssignmentBeforeAnyFeignCall() {
        when(assignmentRepository.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER))
                .thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service().submissions(ASSIGNMENT_ID, OWNER, null, null, null));

        verifyNoInteractions(resultServiceClient, submissionInternalClient);
    }

    @Test
    void submissions_enrichesRosterCodeAndNameAndKeepsDepartedRows() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered("SV0001", "Nguyen Van A")));
        UUID planId = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        SubmissionResponse row = SubmissionResponse.builder()
                .id(UUID.randomUUID())
                .assignmentId(ASSIGNMENT_ID)
                .studentId(STUDENT)
                .status("UPLOADED")
                .planId(planId)
                .build();
        SubmissionResponse departed = SubmissionResponse.builder()
                .id(UUID.randomUUID())
                .assignmentId(ASSIGNMENT_ID)
                .studentId(stranger)
                .status("UPLOADED")
                .build();
        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, null, null, null))
                .thenReturn(new PageImpl<>(List.of(row, departed)));

        List<SubmissionResponse> out = service().submissions(ASSIGNMENT_ID, OWNER, null, null, null).getContent();

        assertEquals(2, out.size());
        assertEquals(row.getId(), out.get(0).getId());
        // Mirror contract: planId survives the pass-through (null = whole run).
        assertEquals(planId, out.get(0).getPlanId());
        // Roster enrichment: code/name for members, nulls (row kept) for departed.
        assertEquals("SV0001", out.get(0).getStudentCode());
        assertEquals("Nguyen Van A", out.get(0).getStudentName());
        assertNull(out.get(1).getStudentCode());
        assertNull(out.get(1).getStudentName());
    }

    @Test
    void submissions_filtersByStudentCodeAndReturnsEmptyForUnknown() {
        ownerExistsOnMyClass();
        // SV0002 maps to a distinct user id (different from STUDENT) so the code→userId
        // translation separates the two students.
        UUID sv2 = UUID.fromString("4f1c1e1c-0000-4000-8000-000000000007");
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered(STUDENT, "SV0001", "Nguyen Van A"),
                        rostered(sv2, "SV0002", "Tran Van B")));
        // Review: 2026-12-07 — the studentCode narrowing is applied by submission-service
        // (server-side) so page totals stay exact; course-service only translates the
        // roster code into the user id it is keyed on.
        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, STUDENT, null, null))
                .thenReturn(new PageImpl<>(List.of(
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID)
                                .studentId(STUDENT).status("UPLOADED").build())));

        List<SubmissionResponse> sv1Only = service().submissions(ASSIGNMENT_ID, OWNER, "SV0001", null, null).getContent();
        assertEquals(1, sv1Only.size());
        assertEquals(STUDENT, sv1Only.get(0).getStudentId());
        assertEquals("SV0001", sv1Only.get(0).getStudentCode());

        // Unknown code for this class => no rows (indistinguishable from "no submissions").
        assertTrue(service().submissions(ASSIGNMENT_ID, OWNER, "SV9999", null, null).getContent().isEmpty());
    }

    @Test
    void results_synthesizeSkipsUnlinkedRosterStudentsWithNullUserId() {
        // An imported-but-unlinked roster row has studentUserId=null: it must NOT
        // surface as a /results row with a null key (click-through trap, FE rowKey).
        ownerExistsOnMyClass();
        ClassStudent unlinked = rostered(STUDENT, "SV0001", "Nguyen Van A");
        unlinked.setStudentUserId(null);
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(unlinked));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, false))
                .thenReturn(List.of());

        assertTrue(service().results(ASSIGNMENT_ID, OWNER, null, false, null, null).getContent().isEmpty(), "unlinked roster student must not synthesize a row");
        verify(resultServiceClient).assignmentResults(ASSIGNMENT_ID, null, false);
    }

    // --- pagination ---------------------------------------------------------

    @Test
    void results_paginatesTheSynthezisedWholeClassList() {
        // 3 roster students, none with result rows → 3 synthesised 0-rows.
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(
                        rostered(STUDENT, "SV0001", "A"),
                        rostered(UUID.fromString("4f1c1e1c-0000-4000-8000-000000000007"), "SV0002", "B"),
                        rostered(UUID.fromString("4f1c1e1c-0000-4000-8000-000000000008"), "SV0003", "C")));
        when(resultServiceClient.assignmentResults(ASSIGNMENT_ID, null, false))
                .thenReturn(List.of());

        // page=0, size=2 → first 2 of 3.
        Page<StudentResultResponse> p0 = service().results(ASSIGNMENT_ID, OWNER, null, false, 0, 2);
        assertEquals(2, p0.getContent().size());
        assertEquals(3, p0.getTotalElements());
        assertEquals(2, p0.getTotalPages());
        assertEquals("SV0001", p0.getContent().get(0).getStudentCode());

        // page=1 → last of the 3.
        Page<StudentResultResponse> p1 = service().results(ASSIGNMENT_ID, OWNER, null, false, 1, 2);
        assertEquals(1, p1.getContent().size());
        assertEquals("SV0003", p1.getContent().get(0).getStudentCode());
    }

    @Test
    void submissions_paginatesTheWholeClassSubmissionList() {
        UUID sv2 = UUID.fromString("4f1c1e1c-0000-4000-8000-000000000007");
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rostered(STUDENT, "SV0001", "A"),
                        rostered(sv2, "SV0002", "B")));
        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, null, 0, 2))
                .thenReturn(new PageImpl<>(List.of(
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(STUDENT).build(),
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(sv2).build()),
                        PageRequest.of(0, 2), 3));
        // Review: 2026-12-07, user report — the total must be the upstream one (every
        // matching row), not the fetched page's row count: the lecturer's page 0 used to
        // report meta.total=20 / pages=1 and hid pagination entirely.
        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, null, 0, 10))
                .thenReturn(new PageImpl<>(List.of(
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(STUDENT).build(),
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(sv2).build(),
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(sv2).build()),
                        PageRequest.of(0, 10), 3));

        Page<SubmissionResponse> p0 = service().submissions(ASSIGNMENT_ID, OWNER, null, 0, 2);
        assertEquals(2, p0.getContent().size());
        assertEquals(3, p0.getTotalElements());
        assertEquals(2, p0.getTotalPages());
        // Single-student filter narrows upstream (server-side), so the total is exact.
        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, sv2, 0, 10))
                .thenReturn(new PageImpl<>(List.of(
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(sv2).build(),
                        SubmissionResponse.builder().assignmentId(ASSIGNMENT_ID).studentId(sv2).build()),
                        PageRequest.of(0, 10), 2));
        Page<SubmissionResponse> sv2Page = service().submissions(ASSIGNMENT_ID, OWNER, "SV0002", 0, 10);
        assertEquals(2, sv2Page.getContent().size());
        assertEquals(2, sv2Page.getTotalElements());
    }

    // Review: 2026-12-07, user report — the grading view showed raw user ids because
    // roster binding keys on student_user_id, which stays NULL for accounts imported
    // from CSV that never browsed (linkStudent runs only on the student's own reads).
    // submission-service now stamps the submitter's email/name from the gateway JWT
    // headers; course-service falls back to the roster's own email binding, then keeps
    // the declared name when not even the email matches.
    @Test
    void submissions_fallsBackToRosterEmailAndStoredName() {
        ownerExistsOnMyClass();
        when(classStudentRepository.findAllByClassId(CLASS_ID))
                .thenReturn(List.of(rosteredWithEmail("SV0001", "Nguyen Van A", "sv0001@ptit.edu.vn")));
        SubmissionResponse byEmail = SubmissionResponse.builder()
                .id(UUID.randomUUID())
                .assignmentId(ASSIGNMENT_ID)
                .studentId(UUID.randomUUID())
                .status("UPLOADED")
                .studentEmail("SV0001@ptit.edu.vn") // case-insensitive against the roster
                .build();
        SubmissionResponse byNameOnly = SubmissionResponse.builder()
                .id(UUID.randomUUID())
                .assignmentId(ASSIGNMENT_ID)
                .studentId(UUID.randomUUID())
                .status("UPLOADED")
                .studentEmail("stranger@ptit.edu.vn")
                .studentName("Pham Thi B")
                .build();

        when(submissionInternalClient.listByAssignment(ASSIGNMENT_ID, null, null, null))
                .thenReturn(new PageImpl<>(List.of(byEmail, byNameOnly)));

        List<SubmissionResponse> out = service().submissions(ASSIGNMENT_ID, OWNER, null, null, null).getContent();

        assertEquals("SV0001", out.get(0).getStudentCode());
        assertEquals("Nguyen Van A", out.get(0).getStudentName());
        // No roster row owns this email: keep the declared name, never guess a code.
        assertNull(out.get(1).getStudentCode());
        assertEquals("Pham Thi B", out.get(1).getStudentName());
    }
}
