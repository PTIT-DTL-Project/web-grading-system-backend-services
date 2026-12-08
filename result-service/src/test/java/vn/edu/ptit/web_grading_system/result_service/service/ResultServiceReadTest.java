package vn.edu.ptit.web_grading_system.result_service.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import vn.edu.ptit.web_grading_system.result_service.client.CourseServicePlansClient;
import vn.edu.ptit.web_grading_system.result_service.dto.response.AssignmentResultGroupResponse;
import vn.edu.ptit.web_grading_system.result_service.dto.response.ResultResponse;
import vn.edu.ptit.web_grading_system.result_service.entity.Result;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultScope;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultStatus;
import vn.edu.ptit.web_grading_system.result_service.entity.StepResult;
import vn.edu.ptit.web_grading_system.result_service.entity.StepType;
import vn.edu.ptit.web_grading_system.result_service.repository.ResultRepository;
import vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultServiceReadTest {

    private ResultService service(ResultRepository results, StepResultRepository steps) {
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.any())).thenReturn(List.of());
        return new ResultService(results, steps, plans);
    }

    @Test
    void getBySubmissionId_returnsResultsWithSteps() {
        UUID submissionId = UUID.randomUUID();
        UUID resultId = UUID.randomUUID();
        Result result = Result.builder()
                .submissionId(submissionId)
                .assignmentId(UUID.randomUUID())
                .studentId(UUID.randomUUID())
                .score(new BigDecimal("7.50"))
                .maxScore(new BigDecimal("10.00"))
                .status(ResultStatus.DONE)
                .summaryLog("Passed 3/4 steps")
                .latest(true)
                .build();
        result.setId(resultId);
        StepResult step = StepResult.builder()
                .resultId(resultId)
                .stepOrder(0)
                .stepName("create book")
                .stepType(StepType.HTTP_REQUEST)
                .passed(true)
                .build();
        step.setId(UUID.randomUUID());
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findBySubmissionIdOrderByCreatedAtAsc(submissionId)).thenReturn(List.of(result));
        Mockito.when(steps.findByResultId(resultId)).thenReturn(List.of(step));

        List<ResultResponse> responses = service(results, steps).getBySubmissionId(submissionId);

        assertEquals(1, responses.size());
        ResultResponse response = responses.get(0);
        assertEquals(resultId, response.getId());
        assertEquals("DONE", response.getStatus());
        assertEquals(new BigDecimal("7.50"), response.getScore());
        assertEquals(1, response.getSteps().size());
        assertEquals("create book", response.getSteps().get(0).getStepName());
        assertEquals("HTTP_REQUEST", response.getSteps().get(0).getStepType());
    }

    @Test
    void getBySubmissionId_ungraded_returnsEmpty() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        UUID submissionId = UUID.randomUUID();
        Mockito.when(results.findBySubmissionIdOrderByCreatedAtAsc(submissionId)).thenReturn(List.of());

        List<ResultResponse> responses =
                service(results, steps).getBySubmissionId(submissionId);

        assertTrue(responses.isEmpty());
        Mockito.verify(steps, Mockito.never()).findByResultId(Mockito.any());
    }

    // --- getByAssignment (course-service's lecturer grading view) -------------

    /** One latest PLAN-scope result row of an assignment; caller assigns the id so steps can key off it. */
    private static Result planRow(UUID resultId, UUID studentId, int planWeight, String score) {
        return planRow(resultId, studentId, UUID.randomUUID(), planWeight, score, true);
    }

    /** One PLAN-scope row with an explicit plan id and latest flag (resubmission cases). */
    private static Result planRow(UUID resultId, UUID studentId, UUID planId, int planWeight,
            String score, boolean latest) {
        Result result = Result.builder()
                .submissionId(UUID.randomUUID())
                .assignmentId(ASSIGNMENT)
                .studentId(studentId)
                .planId(planId)
                .scope(ResultScope.PLAN)
                .planWeight(planWeight)
                .score(new BigDecimal(score))
                .maxScore(new BigDecimal("10.00"))
                .status(ResultStatus.DONE)
                .latest(latest)
                .build();
        result.setId(resultId);
        return result;
    }

    private static final UUID ASSIGNMENT = UUID.fromString("11111111-0000-4000-8000-0000000000a1");
    private static final UUID STUDENT_A = UUID.fromString("11111111-0000-4000-8000-0000000000a2");
    private static final UUID STUDENT_B = UUID.fromString("11111111-0000-4000-8000-0000000000a3");

    @Test
    void getByAssignment_groupsEachStudentAndAppliesTheSharedWeightedFormula() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of(
                planRow(UUID.randomUUID(), STUDENT_A, 1, "8.00"),
                planRow(UUID.randomUUID(), STUDENT_A, 3, "6.00"),
                planRow(UUID.randomUUID(), STUDENT_B, 1, "10.00")));

        List<AssignmentResultGroupResponse> groups =
                service(results, steps).getByAssignment(ASSIGNMENT, null, false);

        assertEquals(2, groups.size());
        AssignmentResultGroupResponse groupA = groups.get(0);
        assertEquals(STUDENT_A, groupA.getStudentUserId());
        assertEquals(2, groupA.getResults().size());
        // (8/10×10 × 1 + 6/10×10 × 3) / (1 + 3) = 26 / 4 = 6.50 — the same formula
        // weightedScoreByPlan uses, scoped to this assignment; the transcript applies
        // the same formula across all class assignments, so the two figures agree only
        // when the class has exactly one assignment.
        assertEquals(new BigDecimal("6.50"), groupA.getExerciseScore());

        AssignmentResultGroupResponse groupB = groups.get(1);
        assertEquals(STUDENT_B, groupB.getStudentUserId());
        assertEquals(new BigDecimal("10.00"), groupB.getExerciseScore());
        assertEquals(1, groupB.getResults().size());
    }

    @Test
    void getByAssignment_filteredToOneStudentReturnsOnlyThatStudentsRows() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of(
                planRow(UUID.randomUUID(), STUDENT_A, 1, "8.00"),
                planRow(UUID.randomUUID(), STUDENT_B, 1, "10.00")));

        List<AssignmentResultGroupResponse> groups =
                service(results, steps).getByAssignment(ASSIGNMENT, STUDENT_B, false);

        assertEquals(1, groups.size());
        assertEquals(STUDENT_B, groups.get(0).getStudentUserId());
    }

    @Test
    void getByAssignment_withoutStepsStillLoadsThemForScoringOnly() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT))
                .thenReturn(List.of(planRow(UUID.randomUUID(), STUDENT_A, 1, "8.00")));

        List<AssignmentResultGroupResponse> groups =
                service(results, steps).getByAssignment(ASSIGNMENT, null, false);

        // Max-per-plan scoring needs step rows (FULL-run decomposition), so the
        // class-wide read is rows + ONE batched steps query; the display payload
        // still carries no steps. Null, not empty, so the caller can tell
        // "not loaded" from "none".
        Mockito.verify(steps, Mockito.times(1)).findByResultIdIn(Mockito.any());
        Mockito.verify(steps, Mockito.never()).findByResultId(Mockito.any());
        assertNull(groups.get(0).getResults().get(0).getSteps());
    }

    @Test
    void getByAssignment_withStepsBatchesThemIntoOneQuery() {
        UUID resultId = UUID.randomUUID();
        Result row = planRow(resultId, STUDENT_A, 1, "8.00");
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of(row));
        StepResult step = StepResult.builder()
                .resultId(resultId)
                .stepOrder(0)
                .stepName("create book")
                .stepType(StepType.HTTP_REQUEST)
                .passed(true)
                .build();
        step.setId(UUID.randomUUID());
        Mockito.when(steps.findByResultIdIn(List.of(resultId))).thenReturn(List.of(step));

        List<AssignmentResultGroupResponse> groups =
                service(results, steps).getByAssignment(ASSIGNMENT, null, true);

        assertEquals(1, groups.get(0).getResults().get(0).getSteps().size());
        assertEquals("create book", groups.get(0).getResults().get(0).getSteps().get(0).getStepName());
        Mockito.verify(steps, Mockito.never()).findByResultId(Mockito.any());
    }

    /**
     * Regression (report 2026-10-17): a student who scored 10 then resubmitted a failing zip
     * for 5 read "score 10 / detail 5". The view must carry the attempt the score is made of,
     * not the newest one.
     */
    @Test
    void getByAssignment_showsTheGradedAttemptNotTheLatestResubmission() {
        UUID planId = UUID.randomUUID();
        UUID gradedId = UUID.randomUUID();
        Result graded = planRow(gradedId, STUDENT_A, planId, 1, "10.00", false);
        Result resubmission = planRow(UUID.randomUUID(), STUDENT_A, planId, 1, "5.00", true);
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT))
                .thenReturn(List.of(graded, resubmission));

        AssignmentResultGroupResponse group =
                service(results, steps).getByAssignment(ASSIGNMENT, null, false).get(0);

        assertEquals(new BigDecimal("10.00"), group.getExerciseScore());
        assertEquals(1, group.getResults().size());
        assertEquals(gradedId, group.getResults().get(0).getId());
    }

    /** A stepless failed FULL run is unscorable, so the detail must still show that attempt. */
    @Test
    void getByAssignment_fallsBackToTheLatestRowWhenNothingIsScorable() {
        UUID resultId = UUID.randomUUID();
        Result failed = Result.builder()
                .submissionId(UUID.randomUUID())
                .assignmentId(ASSIGNMENT)
                .studentId(STUDENT_A)
                .scope(ResultScope.FULL)
                .status(ResultStatus.FAILED)
                .latest(true)
                .build();
        failed.setId(resultId);
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of(failed));

        AssignmentResultGroupResponse group =
                service(results, steps).getByAssignment(ASSIGNMENT, null, false).get(0);

        assertNull(group.getExerciseScore());
        assertEquals(1, group.getResults().size());
        assertEquals(resultId, group.getResults().get(0).getId());
    }

    /**
     * Regression (business change 2026-10-31): 5 plans with unequal weights,
     * 4 submitted (8/6/10/7), plan 3 unsubmitted (weight 3).
     * Expected: (8×2 + 6×1 + 0×3 + 10×1 + 7×2) / (2+1+3+1+2) = 46/9 = 5.11.
     */
    @Test
    void getByAssignment_unsubmittedPlanScoresZeroWithWeight() {
        UUID plan1 = UUID.randomUUID();
        UUID plan2 = UUID.randomUUID();
        UUID plan3 = UUID.randomUUID(); // unsubmitted, weight 3
        UUID plan4 = UUID.randomUUID();
        UUID plan5 = UUID.randomUUID();

        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.any())).thenReturn(List.of());
        Mockito.when(plans.plans(Mockito.eq(ASSIGNMENT))).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(plan1, 2),
                new CourseServicePlansClient.PlanWeight(plan2, 1),
                new CourseServicePlansClient.PlanWeight(plan3, 3),
                new CourseServicePlansClient.PlanWeight(plan4, 1),
                new CourseServicePlansClient.PlanWeight(plan5, 2)
        ));

        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of(
                planRow(UUID.randomUUID(), STUDENT_A, plan1, 2, "8.00", true),
                planRow(UUID.randomUUID(), STUDENT_A, plan2, 1, "6.00", true),
                planRow(UUID.randomUUID(), STUDENT_A, plan4, 1, "10.00", true),
                planRow(UUID.randomUUID(), STUDENT_A, plan5, 2, "7.00", true)
        ));

        List<AssignmentResultGroupResponse> groups =
                new ResultService(results, steps, plans).getByAssignment(ASSIGNMENT, null, false);

        assertEquals(1, groups.size());
        assertEquals(new BigDecimal("5.11"), groups.get(0).getExerciseScore());
    }

    @Test
    void getByAssignment_ungradedAssignmentReturnsEmptyWithoutAnyQuery() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        Mockito.when(results.findByAssignmentId(ASSIGNMENT)).thenReturn(List.of());

        assertTrue(service(results, steps).getByAssignment(ASSIGNMENT, null, true).isEmpty());

        Mockito.verify(steps, Mockito.never()).findByResultIdIn(Mockito.any());
    }
}
