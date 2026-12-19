package vn.edu.ptit.web_grading_system.course_service.service;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.AssignmentExistsResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreatePlanRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreateStepRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.UpdatePlanRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.UpdateStepRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.response.PlanResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.GradingStrategy;
import vn.edu.ptit.web_grading_system.course_service.entity.StepType;
import vn.edu.ptit.web_grading_system.course_service.entity.TestPlan;
import vn.edu.ptit.web_grading_system.course_service.exception.BadRequestException;
import vn.edu.ptit.web_grading_system.course_service.exception.ResourceNotFoundException;
import vn.edu.ptit.web_grading_system.course_service.repository.AssignmentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestPlanRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestStepRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestPlanServiceTest {

    private static final UUID OWNER = UUID.fromString("2d93941a-4221-458b-a03d-43bd6315d02e");
    private static final UUID ASSIGNMENT_ID = UUID.randomUUID();
    private static final UUID PLAN_ID = UUID.randomUUID();

    private final AssignmentRepository assignmentRepo = Mockito.mock(AssignmentRepository.class);
    private final AssignmentService assignmentService = Mockito.mock(AssignmentService.class);
    private final TestPlanRepository planRepo = Mockito.mock(TestPlanRepository.class);
    private final TestStepRepository stepRepo = Mockito.mock(TestStepRepository.class);
    private final TestPlanService service =
            new TestPlanService(assignmentRepo, assignmentService, planRepo, stepRepo, new ObjectMapper());

    private void stubOwnedAssignment() {
        Assignment full = Assignment.builder().gradingStrategy(GradingStrategy.STUDENT_DOCKER_COMPOSE).build();
        Mockito.when(assignmentRepo.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER))
                .thenReturn(Optional.of(full));
        Mockito.when(assignmentRepo.findById(ASSIGNMENT_ID))
                .thenReturn(Optional.of(full));
    }

    private TestPlan plan(int seq) {
        return TestPlan.builder().id(PLAN_ID).name("CRUD Book API").sequenceOrder(seq).build();
    }

    @Test
    void createPlan_trimsName_andDefaultsWeight() {
        stubOwnedAssignment();
        Mockito.when(planRepo.existsByAssignmentIdAndSequenceOrder(ASSIGNMENT_ID, 1)).thenReturn(false);
        Mockito.when(planRepo.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));

        CreatePlanRequest req = new CreatePlanRequest();
        req.setName("  CRUD Book API  ");
        req.setSequenceOrder(1);

        PlanResponse res = service.createPlan(ASSIGNMENT_ID, OWNER, req);
        assertEquals("CRUD Book API", res.getName());
        assertEquals(1, res.getWeight());
        assertTrue(res.getSteps().isEmpty());
    }

    @Test
    void createPlan_duplicateSequenceOrder_throwsDescriptive400() {
        stubOwnedAssignment();
        Mockito.when(planRepo.existsByAssignmentIdAndSequenceOrder(ASSIGNMENT_ID, 1)).thenReturn(true);

        CreatePlanRequest req = new CreatePlanRequest();
        req.setName("dup");
        req.setSequenceOrder(1);

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> service.createPlan(ASSIGNMENT_ID, OWNER, req));
        assertEquals("A plan with sequence_order 1 already exists in this assignment", e.getMessage());
    }

    @Test
    void plansOfOtherOwners_areInvisible404() {
        Mockito.when(assignmentRepo.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER))
                .thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.listPlans(ASSIGNMENT_ID, OWNER));
    }

    @Test
    void updatePlan_sequenceConflict_throws400() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID))
                .thenReturn(Optional.of(plan(1)));
        Mockito.when(planRepo.existsByAssignmentIdAndSequenceOrder(ASSIGNMENT_ID, 2)).thenReturn(true);

        UpdatePlanRequest req = new UpdatePlanRequest();
        req.setName("renamed");
        req.setSequenceOrder(2);

        assertThrows(BadRequestException.class,
                () -> service.updatePlan(ASSIGNMENT_ID, OWNER, PLAN_ID, req));
    }

    @Test
    void createStep_stepOrderConflict_namesTheConflict() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID))
                .thenReturn(Optional.of(plan(1)));
        Mockito.when(stepRepo.existsByPlanIdAndStepOrder(PLAN_ID, 3)).thenReturn(true);
        Mockito.when(stepRepo.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));

        var json = new ObjectMapper().createObjectNode();
        json.put("method", "GET");
        json.put("path", "/api/v1/books");
        CreateStepRequest req = new CreateStepRequest();
        req.setStepOrder(3);
        req.setName("dup");
        req.setStepType(StepType.HTTP_REQUEST);
        req.setConfig(json);

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> service.createStep(ASSIGNMENT_ID, OWNER, PLAN_ID, req));
        assertTrue(e.getMessage().contains("step_order 3 already exists"));
    }

    @Test
    void createStep_invalidConfig_propagatesValidationMessage() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID)).thenReturn(Optional.of(plan(1)));

        var json = new ObjectMapper().createObjectNode();
        json.put("method", "TELEPORT");
        json.put("path", "/x");
        CreateStepRequest req = new CreateStepRequest();
        req.setStepOrder(9);
        req.setName("bad");
        req.setStepType(StepType.HTTP_REQUEST);
        req.setConfig(json);

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> service.createStep(ASSIGNMENT_ID, OWNER, PLAN_ID, req));
        assertTrue(e.getMessage().contains("unknown method 'TELEPORT'"));
    }

    @Test
    void updateStep_changingTypeWithoutConfig_throws400() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID)).thenReturn(Optional.of(plan(1)));
        Mockito.when(stepRepo.findByIdAndPlanId(Mockito.any(), Mockito.eq(PLAN_ID)))
                .thenReturn(Optional.of(vn.edu.ptit.web_grading_system.course_service.entity.TestStep.builder()
                        .planId(PLAN_ID).stepOrder(1).name("s")
                        .stepType(StepType.HTTP_REQUEST)
                        .config("{\"method\":\"GET\",\"path\":\"/x\"}")
                        .build()));

        UpdateStepRequest req = new UpdateStepRequest();
        req.setName("s");
        req.setStepType(StepType.DB_QUERY); // type changed but no config provided

        BadRequestException e = assertThrows(BadRequestException.class,
                () -> service.updateStep(ASSIGNMENT_ID, OWNER, PLAN_ID,
                        UUID.randomUUID(), req));
        assertTrue(e.getMessage().contains("config is required when changing stepType"));
    }

    @Test
    void stepsAreScopedToTheirPlan_crossPlanStep_is404() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID)).thenReturn(Optional.of(plan(1)));
        Mockito.when(stepRepo.findByIdAndPlanId(UUID.randomUUID(), PLAN_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.deleteStep(ASSIGNMENT_ID, OWNER, PLAN_ID, UUID.randomUUID()));
    }

    @Test
    void internal_exists_reflectsPublishedFlag() {
        stubOwnedAssignment();
        // internalGradingConfig reads via findById; the published check is separate
        Mockito.when(assignmentRepo.existsByIdAndPublished(ASSIGNMENT_ID, true)).thenReturn(true);
        AssignmentExistsResponse res = service.internalExists(ASSIGNMENT_ID);
        assertTrue(res.exists());
    }

    @Test
    void createStep_carriesDescriptionIntoResponse() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID)).thenReturn(Optional.of(plan(1)));
        Mockito.when(stepRepo.existsByPlanIdAndStepOrder(PLAN_ID, 1)).thenReturn(false);
        Mockito.when(stepRepo.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));

        var json = new ObjectMapper().createObjectNode();
        json.put("method", "GET");
        json.put("path", "/x");
        CreateStepRequest req = new CreateStepRequest();
        req.setStepOrder(1);
        req.setName("s");
        req.setStepType(StepType.HTTP_REQUEST);
        req.setConfig(json);
        req.setDescription("Remember to expose port 8080");

        var stepRes = service.createStep(ASSIGNMENT_ID, OWNER, PLAN_ID, req);
        assertEquals("Remember to expose port 8080", stepRes.getDescription());
    }

    @Test
    void updateStep_nullDescription_keepsExisting() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findByIdAndAssignmentId(PLAN_ID, ASSIGNMENT_ID)).thenReturn(Optional.of(plan(1)));
        Mockito.when(stepRepo.findByIdAndPlanId(Mockito.any(), Mockito.eq(PLAN_ID)))
                .thenReturn(Optional.of(vn.edu.ptit.web_grading_system.course_service.entity.TestStep.builder()
                        .planId(PLAN_ID).stepOrder(1).name("s").description("old note")
                        .stepType(StepType.HTTP_REQUEST)
                        .config("{\"method\":\"GET\",\"path\":\"/x\"}")
                        .build()));
        Mockito.when(stepRepo.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));

        UpdateStepRequest req = new UpdateStepRequest();
        req.setName("s");
        req.setDescription(null); // lecturer leaves note unchanged

        var stepRes = service.updateStep(ASSIGNMENT_ID, OWNER, PLAN_ID, UUID.randomUUID(), req);
        assertEquals("old note", stepRes.getDescription());
    }

    private static vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionRequest question(
            String name, int order, String path, int... stepOrders) {
        CreatePlanRequest plan = new CreatePlanRequest();
        plan.setName(name);
        plan.setSequenceOrder(order);
        var question = new vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionRequest();
        question.setPlan(plan);
        question.setSteps(java.util.Arrays.stream(stepOrders).mapToObj(stepOrder -> {
            CreateStepRequest step = new CreateStepRequest();
            step.setStepOrder(stepOrder);
            step.setName("bước " + stepOrder);
            step.setStepType(StepType.HTTP_REQUEST);
            step.setConfig(new ObjectMapper().readTree("{\"method\":\"GET\",\"path\":\"" + path + "\"}"));
            return step;
        }).toList());
        return question;
    }

    private List<PlanResponse> createAll(
            vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionRequest... questions) {
        var request = new vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionsRequest();
        request.setQuestions(List.of(questions));
        return service.createQuestions(ASSIGNMENT_ID, OWNER, request);
    }

    @Test
    void createQuestions_savesEveryQuestionWithItsOwnSteps() {
        stubOwnedAssignment();
        Mockito.when(planRepo.saveAll(Mockito.any())).thenAnswer(inv -> {
            List<TestPlan> plans = inv.getArgument(0);
            plans.forEach(plan -> plan.setId(UUID.randomUUID()));
            return plans;
        });

        List<PlanResponse> created = createAll(question("Q1", 1, "/a", 2, 1), question("Q2", 2, "/b", 1));

        assertEquals(List.of("Q1", "Q2"), created.stream().map(PlanResponse::getName).toList());
        assertEquals(List.of(1, 2), created.get(0).getSteps().stream().map(s -> s.getStepOrder()).toList());
        org.mockito.ArgumentCaptor<List<vn.edu.ptit.web_grading_system.course_service.entity.TestStep>> saved =
                org.mockito.ArgumentCaptor.captor();
        Mockito.verify(stepRepo).saveAll(saved.capture());
        assertEquals(List.of(created.get(0).getId(), created.get(0).getId(), created.get(1).getId()),
                saved.getValue().stream().map(s -> s.getPlanId()).toList());
    }

    @Test
    void createQuestions_oneBadQuestion_savesNothingAndNamesIt() {
        stubOwnedAssignment();
        Mockito.when(planRepo.findAllByAssignmentIdOrderBySequenceOrderAsc(ASSIGNMENT_ID)).thenReturn(List.of(plan(1)));

        for (var bad : List.of(
                question("Q bad", 1, "/taken", 1),          // order used by an existing question
                question("Q bad", 2, "/repeated", 1),       // order used by the first question below
                question("Q bad", 3, "/steps", 1, 1),       // repeated step order
                question("Q bad", 3, "", 1))) {             // invalid step config
            BadRequestException e = assertThrows(BadRequestException.class,
                    () -> createAll(question("Q ok", 2, "/ok", 1), bad));
            assertTrue(e.getMessage().contains("Q bad"), e.getMessage());
        }
        Mockito.verify(planRepo, Mockito.never()).saveAll(Mockito.any());
        Mockito.verify(stepRepo, Mockito.never()).saveAll(Mockito.any());
    }

    @Test
    void createQuestions_ofAnotherOwner_isInvisible404() {
        Mockito.when(assignmentRepo.findByIdAndOwnerId(ASSIGNMENT_ID, OWNER)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> createAll(question("Q1", 1, "/a", 1)));
    }

    @Test
    void internalPlanWeights_groupsByAssignment_keepsEmpty_omitsUnknown() {
        UUID withPlans = UUID.randomUUID();
        UUID withoutPlans = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        UUID planA = UUID.randomUUID();
        UUID planB = UUID.randomUUID();
        Mockito.when(assignmentRepo.findAllById(List.of(withPlans, withoutPlans, unknown))).thenReturn(List.of(
                Assignment.builder().id(withPlans).build(), Assignment.builder().id(withoutPlans).build()));
        Mockito.when(planRepo.findAllByAssignmentIdIn(java.util.Set.of(withPlans, withoutPlans))).thenReturn(List.of(
                TestPlan.builder().id(planA).assignmentId(withPlans).weight(3).build(),
                TestPlan.builder().id(planB).assignmentId(withPlans).weight(1).build()));

        var out = service.internalPlanWeights(List.of(withPlans, withoutPlans, unknown));

        assertEquals(java.util.Set.of(withPlans, withoutPlans), out.keySet());
        assertEquals(List.of(
                new vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalPlanWeightDto(planA, 3),
                new vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalPlanWeightDto(planB, 1)),
                out.get(withPlans));
        assertTrue(out.get(withoutPlans).isEmpty());
        assertTrue(service.internalPlanWeights(List.of()).isEmpty());
    }
}