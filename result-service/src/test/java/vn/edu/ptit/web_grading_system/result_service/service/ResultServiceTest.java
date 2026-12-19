package vn.edu.ptit.web_grading_system.result_service.service;

import org.junit.jupiter.api.Test;
import vn.edu.ptit.web_grading_system.result_service.client.CourseServicePlansClient;
import vn.edu.ptit.web_grading_system.result_service.entity.Result;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultScope;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultStatus;
import vn.edu.ptit.web_grading_system.result_service.repository.ResultRepository;
import vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResultServiceTest {

    private ResultService service(ResultRepository repo) {
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.any())).thenReturn(List.of());
        return new ResultService(repo, Mockito.mock(
                vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository.class),
                plans);
    }

    @Test
    void weightedScoreByPlan_weightsByPlanWeight() {
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        Mockito.when(repo.findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, assignment, planA, "8.00", "10.00", 1),
                        result(student, assignment, planB, "5.00", "10.00", 3)));

        // (8×1 + 5×3) / (1+3) = 23/4 = 5.75 — carried weights (no course plans stubbed).
        assertEquals(new BigDecimal("5.75"), service(repo)
                .weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_laterZeroKeepsEarlierTen() {
        UUID student = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        Mockito.when(repo.findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, assignment, plan, "10.00", "10.00", 1),
                        result(student, assignment, plan, "0.00", "10.00", 1)));

        // Max-per-plan: the resubmitted broken zip must not nuke the 10.
        assertEquals(new BigDecimal("10.00"), service(repo)
                .weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_zeroWhenNoResults() {
        UUID student = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        Mockito.when(repo.findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of());
        // No submission at all → every plan unsubmitted → 0.00, not null.
        assertEquals(BigDecimal.ZERO, service(repo)
                .weightedScoreByPlan(List.of(UUID.randomUUID()), student));
    }

    private Result failedPlanRow(UUID student, UUID assignment, UUID plan) {
        return Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .planId(plan)
                .scope(ResultScope.PLAN)
                .score(BigDecimal.ZERO.setScale(2))
                .maxScore(new BigDecimal("10.00"))
                .planWeight(1)
                .status(ResultStatus.FAILED)
                .build();
    }

    @Test
    void weightedScoreByPlan_failedAttemptDoesNotBeatBest() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, assignment, plan, "10.00", "10.00", 1),
                        failedPlanRow(student, assignment, plan)));

        // The failed attempt's stored 0 is a candidate but max keeps the 10.
        assertEquals(new BigDecimal("10.00"),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_failedOnlyPlanRowScoresZero() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(failedPlanRow(student, assignment, UUID.randomUUID())));

        // Today's transcript behavior preserved: a failed attempt still reads 0.00.
        assertEquals(BigDecimal.ZERO.setScale(2),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_steplessFullRowContributesNothing() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        Result failedFull = Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .scope(ResultScope.FULL)
                .score(BigDecimal.ZERO.setScale(2))
                .maxScore(new BigDecimal("10.00"))
                .planWeight(1)
                .status(ResultStatus.FAILED)
                .build();
        failedFull.setId(UUID.randomUUID());
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(failedFull));
        // Stub real plan list — with the fix, best is empty so we return null
        // even though course-service knows about plans.
        Mockito.when(f.plans().plans(assignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 1),
                new CourseServicePlansClient.PlanWeight(planB, 2)));

        // Executor's fail path posts no step items, so there is nothing to
        // decompose — reads missing, not 0.00 (acked 2026-10-10).
        assertNull(f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_unsubmittedPlanScoresZeroWhenBestNotEmpty() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID(); // unsubmitted
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, assignment, planA, "8.00", "10.00", 1)));
        Mockito.when(f.plans().plans(assignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 1),
                new CourseServicePlansClient.PlanWeight(planB, 3)));

        // Plan A: 8.00 × 1 = 8. Plan B: unsubmitted → 0 × 3 = 0. Total = 8 / 4 = 2.00.
        assertEquals(new BigDecimal("2.00"),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    private record ScoringFixture(ResultService service, ResultRepository repo,
            vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository steps,
            CourseServicePlansClient plans) {
    }

    private ScoringFixture scoringFixture() {
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository steps =
                Mockito.mock(vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository.class);
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.any())).thenReturn(List.of());
        return new ScoringFixture(new ResultService(repo, steps, plans), repo, steps, plans);
    }

    private static vn.edu.ptit.web_grading_system.result_service.entity.StepResult step(
            UUID resultId, UUID planId, boolean passed, boolean skipped, int weight) {
        vn.edu.ptit.web_grading_system.result_service.entity.StepResult s =
                vn.edu.ptit.web_grading_system.result_service.entity.StepResult.builder()
                        .resultId(resultId)
                        .planId(planId)
                        .stepOrder(0)
                        .stepName("s")
                        .stepType(vn.edu.ptit.web_grading_system.result_service.entity.StepType.HTTP_REQUEST)
                        .passed(passed)
                        .skipped(skipped)
                        .weight(weight)
                        .score(passed ? new BigDecimal(weight).setScale(2) : BigDecimal.ZERO.setScale(2))
                        .build();
        s.setId(UUID.randomUUID());
        return s;
    }

    @Test
    void weightedScoreByPlan_fullRunDecomposesPerPlan() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        Result full = Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .scope(ResultScope.FULL)
                .score(new BigDecimal("7.50"))
                .maxScore(new BigDecimal("10.00"))
                .planWeight(1)
                .status(ResultStatus.DONE)
                .build();
        full.setId(UUID.randomUUID());
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(full));
        Mockito.when(f.steps().findByResultIdIn(Mockito.any())).thenReturn(List.of(
                step(full.getId(), planA, true, false, 1),
                step(full.getId(), planA, true, false, 1),
                step(full.getId(), planB, true, false, 1),
                step(full.getId(), planB, false, false, 1)));
        Mockito.when(f.plans().plans(assignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 2),
                new CourseServicePlansClient.PlanWeight(planB, 1)));

        // Plan A 10.00, plan B 5.00, course weights 2:1 → (20+5)/3 = 8.33.
        // The row's own 7.50 never enters the average.
        assertEquals(new BigDecimal("8.33"),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_skippedCountsIntoDenominator() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        Result full = Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .scope(ResultScope.FULL)
                .score(BigDecimal.ZERO.setScale(2))
                .maxScore(new BigDecimal("10.00"))
                .planWeight(1)
                .status(ResultStatus.DONE)
                .build();
        full.setId(UUID.randomUUID());
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(full));
        Mockito.when(f.steps().findByResultIdIn(Mockito.any())).thenReturn(List.of(
                step(full.getId(), plan, true, false, 1),
                step(full.getId(), plan, false, false, 1),
                step(full.getId(), plan, false, true, 2)));

        // 1 pass + 1 fail + 1 skip over ran weight 4 (skip's weight 2 counts into ran) = 2.50,
        // never 10×1/2 = 5.00 — a skipped step still drags the plan score down.
        assertEquals(new BigDecimal("2.50"),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlan_courseWeightsWinOverCarried() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        ResultRepository repo = f.repo();
        Mockito.when(repo.findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        Result.builder().studentId(student).assignmentId(assignment)
                                .planId(planA).scope(ResultScope.PLAN)
                                .score(new BigDecimal("8.00")).maxScore(new BigDecimal("10.00"))
                                .planWeight(1).status(ResultStatus.DONE).build(),
                        Result.builder().studentId(student).assignmentId(assignment)
                                .planId(planB).scope(ResultScope.PLAN)
                                .score(new BigDecimal("6.00")).maxScore(new BigDecimal("10.00"))
                                .planWeight(3).status(ResultStatus.DONE).build()));
        Mockito.when(f.plans().plans(assignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 3),
                new CourseServicePlansClient.PlanWeight(planB, 1)));

        // Course weights 3:1 win over carried 1:3 → (24+6)/4 = 7.50.
        assertEquals(new BigDecimal("7.50"),
                f.service().weightedScoreByPlan(List.of(assignment), student));
    }

    @Test
    void weightedScoreByPlanBatch_studentWithoutSubmissionScoresZero() {
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        UUID studentWithSub = UUID.randomUUID();
        UUID studentWithoutSub = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.eq(assignment))).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 1),
                new CourseServicePlansClient.PlanWeight(planB, 2)
        ));
        Mockito.when(repo.findByAssignmentIdInAndStudentIdIn(
                Mockito.eq(List.of(assignment)), Mockito.anyList()))
                .thenReturn(List.of(
                        result(studentWithSub, assignment, planA, "8.00", "10.00", 1),
                        result(studentWithSub, assignment, planB, "8.00", "10.00", 2)
                ));
        Mockito.when(steps.findByResultIdIn(Mockito.anyList())).thenReturn(List.of());

        ResultService service = new ResultService(repo, steps, plans);
        Map<UUID, BigDecimal> out = service.weightedScoreByPlanBatch(
                List.of(assignment), List.of(studentWithSub, studentWithoutSub));

        assertEquals(new BigDecimal("8.00"), out.get(studentWithSub));
        assertEquals(BigDecimal.ZERO, out.get(studentWithoutSub));
    }

    @Test
    void weightedScoreByPlanBatch_failedSteplessFullRunStaysNull() {
        UUID assignment = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(Mockito.eq(assignment))).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA, 1),
                new CourseServicePlansClient.PlanWeight(planB, 2)
        ));
        Result failedFull = Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .scope(ResultScope.FULL)
                .score(BigDecimal.ZERO.setScale(2))
                .maxScore(new BigDecimal("10.00"))
                .planWeight(1)
                .status(ResultStatus.FAILED)
                .build();
        failedFull.setId(UUID.randomUUID());
        Mockito.when(repo.findByAssignmentIdInAndStudentIdIn(
                Mockito.eq(List.of(assignment)), Mockito.anyList()))
                .thenReturn(List.of(failedFull));
        Mockito.when(steps.findByResultIdIn(Mockito.anyList())).thenReturn(List.of());

        ResultService service = new ResultService(repo, steps, plans);
        Map<UUID, BigDecimal> out = service.weightedScoreByPlanBatch(
                List.of(assignment), List.of(student));

        assertNull(out.get(student));
    }

    @Test
    void weightedScoreByPlan_twoAssignmentsOnePartiallySubmitted() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID fullAssignment = UUID.randomUUID();
        UUID partialAssignment = UUID.randomUUID();
        UUID fullPlan = UUID.randomUUID();
        UUID partialPlanA = UUID.randomUUID();
        UUID partialPlanB = UUID.randomUUID(); // unsubmitted
        UUID partialPlanC = UUID.randomUUID(); // unsubmitted
        Mockito.when(f.plans().plans(fullAssignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(fullPlan, 1)));
        Mockito.when(f.plans().plans(partialAssignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(partialPlanA, 1),
                new CourseServicePlansClient.PlanWeight(partialPlanB, 1),
                new CourseServicePlansClient.PlanWeight(partialPlanC, 1)));
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, fullAssignment, fullPlan, "10.00", "10.00", 1),
                        result(student, partialAssignment, partialPlanA, "10.00", "10.00", 1)));

        // Trọng số câu chỉ có nghĩa TRONG một bài (Review: 2026-11-21, option A):
        // bài 1 = 10/10 = 10.00; bài 2 = (10 + 0 + 0)/3 = 3.3333; điểm bài tập của lớp
        // = trung bình cộng hai bài = 6.6667 → 6.67. Không phải 5.00 (gộp weight thô
        // của 4 câu ở hai bài khác nhau) cũng không phải 10.00 (chỉ tính phần đã nộp).
        assertEquals(new BigDecimal("6.67"),
                f.service().weightedScoreByPlan(List.of(fullAssignment, partialAssignment), student));
    }

    @Test
    void weightedScoreByPlanBatch_twoAssignmentsOnePartiallySubmitted() {
        UUID fullAssignment = UUID.randomUUID();
        UUID partialAssignment = UUID.randomUUID();
        UUID fullPlan = UUID.randomUUID();
        UUID partialPlanA = UUID.randomUUID();
        UUID partialPlanB = UUID.randomUUID(); // unsubmitted
        UUID student = UUID.randomUUID();
        UUID studentWithoutSubmission = UUID.randomUUID();
        ResultRepository repo = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        CourseServicePlansClient plans = Mockito.mock(CourseServicePlansClient.class);
        Mockito.when(plans.plans(fullAssignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(fullPlan, 1)));
        Mockito.when(plans.plans(partialAssignment)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(partialPlanA, 1),
                new CourseServicePlansClient.PlanWeight(partialPlanB, 1)));
        Mockito.when(repo.findByAssignmentIdInAndStudentIdIn(Mockito.anyList(), Mockito.anyList()))
                .thenReturn(List.of(
                        result(student, fullAssignment, fullPlan, "10.00", "10.00", 1),
                        result(student, partialAssignment, partialPlanA, "10.00", "10.00", 1)));
        Mockito.when(steps.findByResultIdIn(Mockito.anyList())).thenReturn(List.of());

        // Transcript đọc cùng công thức: bài 1 = 10.00, bài 2 = (10 + 0)/2 = 5.00
        // → điểm bài tập = (10.00 + 5.00)/2 = 7.50; sinh viên chưa nộp gì = 0.00.
        Map<UUID, BigDecimal> out = new ResultService(repo, steps, plans).weightedScoreByPlanBatch(
                List.of(fullAssignment, partialAssignment),
                List.of(student, studentWithoutSubmission));

        assertEquals(new BigDecimal("7.50"), out.get(student));
        assertEquals(BigDecimal.ZERO, out.get(studentWithoutSubmission));
    }

    @Test
    void weightedScoreByPlan_unavailablePlanWeightsDropUnsubmittedPlansKnownGap() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID fullAssignment = UUID.randomUUID();
        UUID partialAssignment = UUID.randomUUID();
        UUID fullPlan = UUID.randomUUID();
        UUID partialPlanA = UUID.randomUUID();
        Mockito.when(f.plans().plans(Mockito.any()))
                .thenThrow(new RuntimeException("course-service unreachable"));
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, fullAssignment, fullPlan, "10.00", "10.00", 1),
                        result(student, partialAssignment, partialPlanA, "10.00", "10.00", 1)));

        // KNOWN GAP (chưa xử lý): khi course-service không trả được danh sách câu,
        // các câu CHƯA nộp của bài 2 trở nên vô hình nên bài 2 đọc 10.00 thay vì 5.00,
        // kéo điểm bài tập của lớp lên 10.00 thay vì 7.50. Test này khoá hành vi HIỆN
        // TẠI; bản sửa fail-closed (trả null thay vì số sai) phải cập nhật nó một cách
        // có chủ đích. Review: 2026-11-21, option A giữ nguyên gap này.
        assertEquals(new BigDecimal("10.00"),
                f.service().weightedScoreByPlan(List.of(fullAssignment, partialAssignment), student));
    }

    @Test
    void weightedScoreByPlan_planWeightsStayInsideTheirAssignment() {
        // Số thật của một lớp thật (Review: 2026-11-21, option A):
        //   bài A: 4 câu, mỗi câu weight 100 → 10 / 10 / 9 / 0  ⇒ 7.25
        //   bài B: 1 câu, weight 10 → 10.00
        // Gộp weight thô của mọi câu (hành vi cũ) cho (1000+1000+900+0+100)/410 = 7.32,
        // tức bài B chỉ nặng 10/410. Đúng phải là (7.25 + 10.00)/2 = 8.63.
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID assignmentA = UUID.randomUUID();
        UUID assignmentB = UUID.randomUUID();
        UUID planA1 = UUID.randomUUID();
        UUID planA2 = UUID.randomUUID();
        UUID planA3 = UUID.randomUUID();
        UUID planA4 = UUID.randomUUID();
        UUID planB1 = UUID.randomUUID();
        Mockito.when(f.plans().plans(assignmentA)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planA1, 100),
                new CourseServicePlansClient.PlanWeight(planA2, 100),
                new CourseServicePlansClient.PlanWeight(planA3, 100),
                new CourseServicePlansClient.PlanWeight(planA4, 100)));
        Mockito.when(f.plans().plans(assignmentB)).thenReturn(List.of(
                new CourseServicePlansClient.PlanWeight(planB1, 10)));
        Mockito.when(f.repo().findByAssignmentIdInAndStudentId(Mockito.any(), Mockito.eq(student)))
                .thenReturn(List.of(
                        result(student, assignmentA, planA1, "10.00", "10.00", 100),
                        result(student, assignmentA, planA2, "10.00", "10.00", 100),
                        result(student, assignmentA, planA3, "9.00", "10.00", 100),
                        result(student, assignmentA, planA4, "0.00", "10.00", 100),
                        result(student, assignmentB, planB1, "10.00", "10.00", 10)));

        assertEquals(new BigDecimal("8.63"),
                f.service().weightedScoreByPlan(List.of(assignmentA, assignmentB), student));
    }

    /** Two assignments, one plan of each left unsubmitted: 10×1/(1+3)=2.50 and 8×2/(2+2)=4.00, so 3.25. */
    private record BatchCase(ScoringFixture f, UUID student, UUID a, UUID b,
            Map<UUID, List<CourseServicePlansClient.PlanWeight>> weights) {
        Map<UUID, BigDecimal> score() {
            return f.service().weightedScoreByPlanBatch(List.of(a, b), List.of(student));
        }
    }

    private BatchCase batchCase() {
        ScoringFixture f = scoringFixture();
        UUID student = UUID.randomUUID();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID a1 = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        Mockito.when(f.repo().findByAssignmentIdInAndStudentIdIn(Mockito.any(), Mockito.any()))
                .thenReturn(List.of(
                        result(student, a, a1, "10.00", "10.00", 1),
                        result(student, b, b1, "8.00", "10.00", 2)));
        return new BatchCase(f, student, a, b, Map.of(
                a, List.of(new CourseServicePlansClient.PlanWeight(a1, 1),
                        new CourseServicePlansClient.PlanWeight(UUID.randomUUID(), 3)),
                b, List.of(new CourseServicePlansClient.PlanWeight(b1, 2),
                        new CourseServicePlansClient.PlanWeight(UUID.randomUUID(), 2))));
    }

    @Test
    void planWeights_manyAssignments_useOneCall_thenTheCache() {
        BatchCase c = batchCase();
        Mockito.when(c.f().plans().planWeights(Mockito.any())).thenReturn(c.weights());

        assertEquals(Map.of(c.student(), new BigDecimal("3.25")), c.score());
        assertEquals(Map.of(c.student(), new BigDecimal("3.25")), c.score());
        Mockito.verify(c.f().plans(), Mockito.times(1)).planWeights(Mockito.any());
        Mockito.verify(c.f().plans(), Mockito.never()).plans(Mockito.any());
    }

    @Test
    void planWeights_batchFails_perAssignmentCallsGiveTheSameScore() {
        BatchCase c = batchCase();
        Mockito.when(c.f().plans().planWeights(Mockito.any())).thenThrow(new RuntimeException("405"));
        c.weights().forEach((id, plans) -> Mockito.when(c.f().plans().plans(id)).thenReturn(plans));

        assertEquals(Map.of(c.student(), new BigDecimal("3.25")), c.score());
    }

    @Test
    void planWeights_assignmentMissingFromBatch_isAskedOnItsOwn() {
        BatchCase c = batchCase();
        Mockito.when(c.f().plans().planWeights(Mockito.any())).thenReturn(Map.of(c.a(), c.weights().get(c.a())));
        Mockito.when(c.f().plans().plans(c.b())).thenReturn(c.weights().get(c.b()));

        assertEquals(Map.of(c.student(), new BigDecimal("3.25")), c.score());
        Mockito.verify(c.f().plans(), Mockito.never()).plans(c.a());
    }

    @Test
    void planWeights_singleAssignment_keepsTheOldCall() {
        BatchCase c = batchCase();
        Mockito.when(c.f().plans().plans(c.a())).thenReturn(c.weights().get(c.a()));

        c.f().service().weightedScoreByPlan(List.of(c.a()), c.student());
        Mockito.verify(c.f().plans(), Mockito.never()).planWeights(Mockito.any());
    }

    private Result result(UUID student, UUID assignment, UUID plan, String score, String maxScore,
            int planWeight) {
        return Result.builder()
                .studentId(student)
                .assignmentId(assignment)
                .planId(plan)
                .scope(ResultScope.PLAN)
                .score(new BigDecimal(score))
                .maxScore(new BigDecimal(maxScore))
                .planWeight(planWeight)
                .status(ResultStatus.DONE)
                .build();
    }
}
