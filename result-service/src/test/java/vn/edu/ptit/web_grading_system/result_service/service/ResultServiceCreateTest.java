package vn.edu.ptit.web_grading_system.result_service.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import vn.edu.ptit.web_grading_system.result_service.dto.request.CreateResultRequest;
import vn.edu.ptit.web_grading_system.result_service.entity.Result;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultScope;
import vn.edu.ptit.web_grading_system.result_service.entity.ResultStatus;
import vn.edu.ptit.web_grading_system.result_service.entity.StepResult;
import vn.edu.ptit.web_grading_system.result_service.repository.ResultRepository;
import vn.edu.ptit.web_grading_system.result_service.repository.StepResultRepository;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultServiceCreateTest {

    private record Fixture(ResultService service, ResultRepository results,
                           StepResultRepository steps) {
    }

    private Fixture fixture() {
        ResultRepository results = Mockito.mock(ResultRepository.class);
        StepResultRepository steps = Mockito.mock(StepResultRepository.class);
        vn.edu.ptit.web_grading_system.result_service.client.CourseServicePlansClient plans =
                Mockito.mock(vn.edu.ptit.web_grading_system.result_service.client.CourseServicePlansClient.class);
        Mockito.when(results.save(Mockito.any())).thenAnswer(inv -> {
            Result r = inv.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });
        return new Fixture(new ResultService(results, steps, plans), results, steps);
    }

    private CreateResultRequest request(UUID planId) {
        return CreateResultRequest.builder()
                .submissionId(UUID.randomUUID())
                .assignmentId(UUID.randomUUID())
                .studentId(UUID.randomUUID())
                .planId(planId)
                .planWeight(2)
                .score(new BigDecimal("7.50"))
                .status("DONE")
                .summaryLog("Passed 3/4 steps")
                .stepResults(List.of(CreateResultRequest.StepResultItem.builder()
                        .planId(planId)
                        .stepId(UUID.randomUUID())
                        .stepOrder(0)
                        .stepName("s0")
                        .stepType("HTTP_REQUEST")
                        .passed(true)
                        .weight(1)
                        .score(new BigDecimal("1.00"))
                        .build()))
                .build();
    }

    @Test
    void createResult_demotesPreviousLatestAndSavesSteps() {
        Fixture f = fixture();
        UUID planId = UUID.randomUUID();
        Result previous = Result.builder().latest(true).build();
        Mockito.when(f.results().findByStudentIdAndAssignmentIdAndPlanIdAndLatestTrue(
                        Mockito.any(), Mockito.any(), Mockito.eq(planId)))
                .thenReturn(List.of(previous));

        UUID id = f.service().createResult(request(planId));

        assertTrue(previous.getLatest() == null || !previous.getLatest());
        Mockito.verify(f.results()).saveAllAndFlush(Mockito.eq(List.of(previous)));
        ArgumentCaptor<Result> saved = ArgumentCaptor.forClass(Result.class);
        Mockito.verify(f.results()).save(saved.capture());
        assertEquals(ResultStatus.DONE, saved.getValue().getStatus());
        assertEquals(new BigDecimal("10.00"), saved.getValue().getMaxScore());
        assertTrue(saved.getValue().getLatest());
        assertFalse(id == null);
        Mockito.verify(f.steps(), Mockito.times(1)).save(Mockito.any(StepResult.class));

        // A null planId is a FULL run: stamps FULL scope and demotes every
        // latest row of the assignment, not just the null-plan scope.
        UUID fullId = f.service().createResult(request(null));
        Mockito.verify(f.results()).findByStudentIdAndAssignmentIdAndLatestTrue(
                Mockito.any(), Mockito.any());
        saved = ArgumentCaptor.forClass(Result.class);
        Mockito.verify(f.results(), Mockito.times(2)).save(saved.capture());
        assertEquals(ResultScope.FULL, saved.getValue().getScope());
        assertFalse(fullId == null);
    }

    @Test
    void createResult_planRun_scopesPlanAndDemotesSamePlanOnly() {
        Fixture f = fixture();
        UUID planA = UUID.randomUUID();
        UUID id = f.service().createResult(request(planA));

        ArgumentCaptor<Result> saved = ArgumentCaptor.forClass(Result.class);
        Mockito.verify(f.results()).save(saved.capture());
        assertEquals(ResultScope.PLAN, saved.getValue().getScope());
        // Same-plan demotion only — the assignment-wide lookup is never used,
        // so a sibling plan's latest row survives.
        Mockito.verify(f.results(), Mockito.never()).findByStudentIdAndAssignmentIdAndLatestTrue(
                Mockito.any(), Mockito.any());
        assertFalse(id == null);
    }

    @Test
    void createResult_fullRun_demotesMixedScopes() {
        Fixture f = fixture();
        Result perPlan = Result.builder().latest(true).build();
        Result overall = Result.builder().latest(true).build();
        Mockito.when(f.results().findByStudentIdAndAssignmentIdAndLatestTrue(
                        Mockito.any(), Mockito.any()))
                .thenReturn(List.of(perPlan, overall));

        f.service().createResult(request(null));

        // The 2026-10-10 regression: a stale per-plan 0 survived next to the
        // new overall 10 and the average halved the score. Both go false.
        assertFalse(perPlan.getLatest());
        assertFalse(overall.getLatest());
        Mockito.verify(f.results()).saveAllAndFlush(Mockito.eq(List.of(perPlan, overall)));
    }

    @Test
    void createResult_demotionFlushesBeforeInsert() {
        // Regression for the live-found 409: without an explicit flush Hibernate
        // issues the new latest=true INSERT before the demote UPDATEs in the
        // same transaction, violating idx_results_latest on every same-scope
        // regrade. Mocks cannot reproduce flush ordering — this test pins the
        // call order; the DB proof is the manual double-POST in the fix report.
        Fixture f = fixture();
        UUID planId = UUID.randomUUID();
        Result previous = Result.builder().latest(true).build();
        Mockito.when(f.results().findByStudentIdAndAssignmentIdAndPlanIdAndLatestTrue(
                        Mockito.any(), Mockito.any(), Mockito.eq(planId)))
                .thenReturn(List.of(previous));

        f.service().createResult(request(planId));

        InOrder order = Mockito.inOrder(f.results());
        order.verify(f.results()).saveAllAndFlush(Mockito.eq(List.of(previous)));
        order.verify(f.results()).save(Mockito.any(Result.class));
    }

    @Test
    void createResult_persistsSkippedFlag() {
        Fixture f = fixture();
        CreateResultRequest req = request(UUID.randomUUID());
        req.getStepResults().get(0).setSkipped(true);

        f.service().createResult(req);

        ArgumentCaptor<StepResult> savedStep = ArgumentCaptor.forClass(StepResult.class);
        Mockito.verify(f.steps()).save(savedStep.capture());
        assertTrue(savedStep.getValue().getSkipped());
    }

    @Test
    void createResult_persistsEvidenceFields() {
        Fixture f = fixture();
        CreateResultRequest req = request(UUID.randomUUID());
        CreateResultRequest.StepResultItem item = req.getStepResults().get(0);
        item.setAssertionDetails("[{\"kind\":\"status\",\"passed\":true}]");
        item.setExtractedVars("{\"bookId\":\"42\"}");
        item.setRequestUrl("http://localhost:8080/api/books");
        item.setRequestBody("{\"title\":\"t\"}");
        item.setResponseStatus(201);

        f.service().createResult(req);

        ArgumentCaptor<StepResult> savedStep = ArgumentCaptor.forClass(StepResult.class);
        Mockito.verify(f.steps()).save(savedStep.capture());
        assertEquals("[{\"kind\":\"status\",\"passed\":true}]",
                savedStep.getValue().getAssertionDetails());
        assertEquals("{\"bookId\":\"42\"}", savedStep.getValue().getExtractedVars());
        assertEquals("http://localhost:8080/api/books", savedStep.getValue().getRequestUrl());
        assertEquals("{\"title\":\"t\"}", savedStep.getValue().getRequestBody());
        assertEquals(201, savedStep.getValue().getResponseStatus());
    }

    /**
     * Review: 2026-12-08 — a re-grade of the same submission must overwrite its row.
     * Six rows for one (submission, plan) made the student page total the row scores
     * (9.00 x 6 = 54.00/60.00); the submission id is the identity of a report.
     */
    @Test
    void createResult_sameSubmissionRegrade_replacesRowAndSteps() {
        Fixture f = fixture();
        UUID submissionId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        Result existing = Result.builder()
                .submissionId(submissionId)
                .scope(ResultScope.PLAN)
                .planId(planId)
                .score(new BigDecimal("3.00"))
                .maxScore(new BigDecimal("10.00"))
                .status(ResultStatus.DONE)
                .latest(true)
                .build();
        existing.setId(UUID.randomUUID());
        Mockito.when(f.results().findBySubmissionIdOrderByCreatedAtAsc(submissionId))
                .thenReturn(List.of(existing));

        CreateResultRequest req = request(planId);
        req.setSubmissionId(submissionId);
        UUID returnedId = f.service().createResult(req);

        assertEquals(existing.getId(), returnedId,
                "the row of this submission is rewritten, not duplicated");
        ArgumentCaptor<Result> saved = ArgumentCaptor.forClass(Result.class);
        Mockito.verify(f.results()).save(saved.capture());
        assertEquals(new BigDecimal("7.50"), saved.getValue().getScore());
        assertTrue(saved.getValue().getLatest());
        // Old evidence describes another run (own ids/port), so it is cleared first.
        Mockito.verify(f.steps()).deleteByResultId(existing.getId());
        Mockito.verify(f.steps(), Mockito.times(1)).save(Mockito.any(StepResult.class));
    }

    /** Duplicates already in the table collapse back to one on the next report. */
    @Test
    void createResult_existingDuplicatesOfSameRun_retired() {
        Fixture f = fixture();
        UUID submissionId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        Result oldest = Result.builder().submissionId(submissionId).scope(ResultScope.PLAN)
                .planId(planId).score(new BigDecimal("1.00")).status(ResultStatus.DONE)
                .latest(false).build();
        oldest.setId(UUID.randomUUID());
        Result older = Result.builder().submissionId(submissionId).scope(ResultScope.PLAN)
                .planId(planId).score(new BigDecimal("2.00")).status(ResultStatus.DONE)
                .latest(true).build();
        older.setId(UUID.randomUUID());
        Result newest = Result.builder().submissionId(submissionId).scope(ResultScope.PLAN)
                .planId(planId).score(new BigDecimal("3.00")).status(ResultStatus.DONE)
                .latest(false).build();
        newest.setId(UUID.randomUUID());
        Mockito.when(f.results().findBySubmissionIdOrderByCreatedAtAsc(submissionId))
                .thenReturn(List.of(oldest, older, newest));

        CreateResultRequest req = request(planId);
        req.setSubmissionId(submissionId);
        UUID returnedId = f.service().createResult(req);

        assertEquals(newest.getId(), returnedId);
        assertFalse(oldest.getDeletedAt() == null, "older duplicate retired");
        assertFalse(older.getDeletedAt() == null, "older duplicate retired");
        assertTrue(newest.getDeletedAt() == null, "the newest row survives");
    }

    @Test
    void createResult_missingIds_rejected() {
        Fixture f = fixture();
        CreateResultRequest bad = request(UUID.randomUUID());
        bad.setSubmissionId(null);
        assertThrows(IllegalArgumentException.class, () -> f.service().createResult(bad));
        Mockito.verify(f.results(), Mockito.never()).save(Mockito.any());
    }

    @Test
    void createResult_unknownStatus_rejected() {
        Fixture f = fixture();
        CreateResultRequest bad = request(UUID.randomUUID());
        bad.setStatus("NOPE");
        assertThrows(IllegalArgumentException.class, () -> f.service().createResult(bad));
    }
}
