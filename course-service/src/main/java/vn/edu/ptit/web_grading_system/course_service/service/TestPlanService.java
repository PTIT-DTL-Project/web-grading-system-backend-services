package vn.edu.ptit.web_grading_system.course_service.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.AssignmentExistsResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.AssignmentGradingConfigDto;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.AssignmentOwnerResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalPlanDto;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalPlanWeightDto;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalStepDto;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreatePlanRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreateStepRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.CreateQuestionsRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.UpdatePlanRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.request.UpdateStepRequest;
import vn.edu.ptit.web_grading_system.course_service.dto.response.PlanResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.response.StepResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.TestPlan;
import vn.edu.ptit.web_grading_system.course_service.entity.TestStep;
import vn.edu.ptit.web_grading_system.course_service.exception.BadRequestException;
import vn.edu.ptit.web_grading_system.course_service.exception.ResourceNotFoundException;
import vn.edu.ptit.web_grading_system.course_service.repository.AssignmentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestPlanRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestStepRepository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TestPlanService {

    private final AssignmentRepository assignmentRepository;
    private final AssignmentService assignmentService;
    private final TestPlanRepository testPlanRepository;
    private final TestStepRepository testStepRepository;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    // ---------- ownership / scoped lookups ----------

    private Assignment requireOwnedAssignment(UUID assignmentId, UUID ownerId) {
        return assignmentRepository.findByIdAndOwnerId(assignmentId, ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found: " + assignmentId));
    }

    private TestPlan requirePlan(UUID planId, UUID assignmentId) {
        return testPlanRepository.findByIdAndAssignmentId(planId, assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Plan not found: " + planId));
    }

    private TestStep requireStep(UUID stepId, UUID planId) {
        return testStepRepository.findByIdAndPlanId(stepId, planId)
                .orElseThrow(() -> new ResourceNotFoundException("Step not found: " + stepId));
    }

    // ---------- plans (lecturer) ----------

    @Transactional
    public PlanResponse createQuestion(UUID assignmentId, UUID ownerId, CreateQuestionRequest request) {
        PlanResponse created = createPlan(assignmentId, ownerId, request.getPlan());
        for (CreateStepRequest step : request.getSteps()) {
            createStep(assignmentId, ownerId, created.getId(), step);
        }
        return listPlans(assignmentId, ownerId).stream()
                .filter(plan -> plan.getId().equals(created.getId()))
                .findFirst().orElseThrow();
    }

    /**
     * Creates several questions with their steps, all or nothing. Everything is checked before the
     * first write and the rows are inserted in bulk: going through {@link #createStep} costs about
     * four round trips per step, which at ~160 ms each would overrun the AI assistant's 10 s limit
     * for a batch of four questions. Review: 2026-12-20.
     */
    @Transactional
    public List<PlanResponse> createQuestions(UUID assignmentId, UUID ownerId, CreateQuestionsRequest request) {
        requireOwnedAssignment(assignmentId, ownerId);
        Set<Integer> usedOrders = new HashSet<>();
        for (TestPlan existing : testPlanRepository.findAllByAssignmentIdOrderBySequenceOrderAsc(assignmentId)) {
            usedOrders.add(existing.getSequenceOrder());
        }
        List<TestPlan> plans = new ArrayList<>();
        List<List<TestStep>> stepsByPlan = new ArrayList<>();
        for (CreateQuestionRequest question : request.getQuestions()) {
            CreatePlanRequest plan = question.getPlan();
            String name = plan.getName().trim();
            if (!usedOrders.add(plan.getSequenceOrder())) {
                throw new BadRequestException("Question '" + name + "': sequence_order "
                        + plan.getSequenceOrder() + " is already used in this assignment");
            }
            Set<Integer> stepOrders = new HashSet<>();
            List<TestStep> steps = new ArrayList<>();
            for (CreateStepRequest step : question.getSteps()) {
                if (!stepOrders.add(step.getStepOrder())) {
                    throw new BadRequestException("Question '" + name + "': step_order "
                            + step.getStepOrder() + " is used more than once");
                }
                try {
                    steps.add(newStep(step));
                } catch (BadRequestException e) {
                    throw new BadRequestException("Question '" + name + "', step '"
                            + step.getName().trim() + "': " + e.getMessage());
                }
            }
            plans.add(newPlan(assignmentId, plan));
            stepsByPlan.add(steps);
        }

        List<TestPlan> savedPlans = testPlanRepository.saveAll(plans);
        for (int i = 0; i < savedPlans.size(); i++) {
            UUID planId = savedPlans.get(i).getId();
            stepsByPlan.get(i).forEach(step -> step.setPlanId(planId));
        }
        testStepRepository.saveAll(stepsByPlan.stream().flatMap(List::stream).toList());
        log.info("Test plans created in one batch: count={}, assignment={}", savedPlans.size(), assignmentId);

        List<PlanResponse> created = new ArrayList<>();
        for (int i = 0; i < savedPlans.size(); i++) {
            List<TestStep> ordered = stepsByPlan.get(i).stream()
                    .sorted(java.util.Comparator.comparing(TestStep::getStepOrder)).toList();
            created.add(toPlanResponse(savedPlans.get(i), ordered));
        }
        return created;
    }

    private TestPlan newPlan(UUID assignmentId, CreatePlanRequest request) {
        return TestPlan.builder()
                .assignmentId(assignmentId)
                .name(request.getName().trim())
                .description(request.getDescription())
                .sequenceOrder(request.getSequenceOrder())
                .weight(request.getWeight() != null ? request.getWeight() : 1)
                .build();
    }

    /** Validates the step config; the caller sets the plan id. */
    private TestStep newStep(CreateStepRequest request) {
        String configJson;
        try {
            configJson = StepConfigValidator.validateAndSerialize(
                    request.getStepType(), request.getConfig());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        return TestStep.builder()
                .stepOrder(request.getStepOrder())
                .name(request.getName().trim())
                .description(request.getDescription())
                .stepType(request.getStepType())
                .config(configJson)
                .expectedResult(serializeIfPresent(request.getExpectedResult()))
                .weight(request.getWeight() != null ? request.getWeight() : 1)
                .timeoutMs(request.getTimeoutMs())
                .required(request.getRequired() != null ? request.getRequired() : true)
                .build();
    }

    @Transactional
    public PlanResponse createPlan(UUID assignmentId, UUID ownerId, CreatePlanRequest request) {
        requireOwnedAssignment(assignmentId, ownerId);
        String name = request.getName().trim();
        if (testPlanRepository.existsByAssignmentIdAndSequenceOrder(assignmentId, request.getSequenceOrder())) {
            throw new BadRequestException(
                    "A plan with sequence_order " + request.getSequenceOrder() + " already exists in this assignment");
        }
        TestPlan plan = testPlanRepository.save(newPlan(assignmentId, request));
        log.info("Test plan created: id={}, name={}, assignment={}", plan.getId(), name, assignmentId);
        return toPlanResponse(plan, List.of());
    }

    public List<PlanResponse> listPlans(UUID assignmentId, UUID ownerId) {
        requireOwnedAssignment(assignmentId, ownerId);
        List<TestPlan> plans = testPlanRepository.findAllByAssignmentIdOrderBySequenceOrderAsc(assignmentId);
        if (plans.isEmpty()) {
            return List.of();
        }
        List<TestStep> allSteps = testStepRepository
                .findAllByPlanIdInOrderByStepOrderAsc(plans.stream().map(TestPlan::getId).toList());
        return plans.stream()
                .map(plan -> toPlanResponse(plan,
                        allSteps.stream().filter(s -> s.getPlanId().equals(plan.getId())).toList()))
                .toList();
    }

    @Transactional
    public PlanResponse updatePlan(UUID assignmentId, UUID ownerId, UUID planId, UpdatePlanRequest request) {
        requireOwnedAssignment(assignmentId, ownerId);
        TestPlan plan = requirePlan(planId, assignmentId);
        if (request.getSequenceOrder() != null
                && !request.getSequenceOrder().equals(plan.getSequenceOrder())
                && testPlanRepository.existsByAssignmentIdAndSequenceOrder(assignmentId, request.getSequenceOrder())) {
            throw new BadRequestException(
                    "A plan with sequence_order " + request.getSequenceOrder() + " already exists in this assignment");
        }
        plan.setName(request.getName().trim());
        if (request.getDescription() != null) {
            plan.setDescription(request.getDescription());
        }
        if (request.getSequenceOrder() != null) {
            plan.setSequenceOrder(request.getSequenceOrder());
        }
        if (request.getWeight() != null) {
            plan.setWeight(request.getWeight());
        }
        log.info("Test plan updated: id={}, name={}", planId, plan.getName());
        return toPlanResponse(plan, testStepRepository.findAllByPlanIdOrderByStepOrderAsc(planId));
    }

    @Transactional
    public void deletePlan(UUID assignmentId, UUID ownerId, UUID planId) {
        requireOwnedAssignment(assignmentId, ownerId);
        TestPlan plan = requirePlan(planId, assignmentId);
        OffsetDateTime now = OffsetDateTime.now();
        for (TestStep step : testStepRepository.findAllByPlanIdOrderByStepOrderAsc(planId)) {
            step.setDeletedAt(now);
        }
        testStepRepository.saveAll(testStepRepository.findAllByPlanIdOrderByStepOrderAsc(planId));
        plan.setDeletedAt(now);
        testPlanRepository.save(plan);
        log.info("Test plan soft-deleted with its steps: id={}, assignment={}", planId, assignmentId);
    }

    // ---------- steps (lecturer) ----------

    @Transactional
    public StepResponse createStep(UUID assignmentId, UUID ownerId, UUID planId, CreateStepRequest request) {
        requireOwnedAssignment(assignmentId, ownerId);
        TestPlan plan = requirePlan(planId, assignmentId);
        TestStep draft = newStep(request);
        draft.setPlanId(planId);

        Integer order = request.getStepOrder();
        if (testStepRepository.existsByPlanIdAndStepOrder(planId, order)) {
            throw new BadRequestException(
                    "step_order " + order + " already exists in plan '" + plan.getName() + "'");
        }
        TestStep step = testStepRepository.save(draft);
        log.info("Test step created: id={}, type={}, order={}, plan={}",
                step.getId(), step.getStepType(), order, planId);
        return toStepResponse(step);
    }

    @Transactional
    public StepResponse updateStep(UUID assignmentId, UUID ownerId, UUID planId, UUID stepId,
                                   UpdateStepRequest request) {
        requireOwnedAssignment(assignmentId, ownerId);
        requirePlan(planId, assignmentId);
        TestStep step = requireStep(stepId, planId);

        boolean typeChanged = request.getStepType() != null
                && request.getStepType() != step.getStepType();
        if (typeChanged && request.getConfig() == null) {
            throw new BadRequestException(
                    "config is required when changing stepType to " + request.getStepType());
        }
        var effectiveType = typeChanged ? request.getStepType() : step.getStepType();
        String configJson;
        try {
            JsonNode effectiveConfig = request.getConfig() != null
                    ? request.getConfig()
                    : objectMapper.readTree(step.getConfig());
            configJson = StepConfigValidator.validateAndSerialize(effectiveType, effectiveConfig);
        } catch (BadRequestException e) {
            throw e;
        } catch (Exception e) {
            throw new BadRequestException(
                    "Invalid step config: " + rootMessage(e));
        }

        if (request.getStepOrder() != null && !request.getStepOrder().equals(step.getStepOrder())) {
            Integer order = request.getStepOrder();
            if (testStepRepository.existsByPlanIdAndStepOrder(planId, order)) {
                throw new BadRequestException(
                        "step_order " + order + " already exists in this plan — free the slot first "
                                + "(update the other step's order, then retry)");
            }
            step.setStepOrder(order);
        }

        step.setName(request.getName().trim());
        if (request.getDescription() != null) {
            step.setDescription(request.getDescription());
        }
        if (typeChanged) {
            step.setStepType(effectiveType);
        }
        step.setConfig(configJson);
        if (request.getExpectedResult() != null) {
            step.setExpectedResult(serializeIfPresent(request.getExpectedResult()));
        }
        if (request.getWeight() != null) {
            step.setWeight(request.getWeight());
        }
        if (request.getTimeoutMs() != null) {
            step.setTimeoutMs(request.getTimeoutMs());
        }
        if (request.getRequired() != null) {
            step.setRequired(request.getRequired());
        }
        log.info("Test step updated: id={}, order={}, type={}", stepId, step.getStepOrder(), step.getStepType());
        return toStepResponse(step);
    }

    @Transactional
    public void deleteStep(UUID assignmentId, UUID ownerId, UUID planId, UUID stepId) {
        requireOwnedAssignment(assignmentId, ownerId);
        requirePlan(planId, assignmentId);
        TestStep step = requireStep(stepId, planId);
        step.setDeletedAt(OffsetDateTime.now());
        testStepRepository.save(step);
        log.info("Test step soft-deleted: id={}, plan={}", stepId, planId);
    }

    // ---------- internal (executor / submission) ----------

    public AssignmentGradingConfigDto internalGradingConfig(UUID assignmentId) {
        Assignment a = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found: " + assignmentId));
        return AssignmentGradingConfigDto.builder()
                .id(a.getId())
                .classId(a.getClassId())
                .gradingStrategy(a.getGradingStrategy().name())
                .dockerComposeTemplate(a.getDockerComposeTemplate())
                .dockerComposePort(a.getDockerComposePort())
                .startupTimeoutMs(a.getStartupTimeoutMs())
                .executionTimeoutMs(a.getExecutionTimeoutMs())
                .maxMemoryMb(a.getMaxMemoryMb())
                .maxCpu(a.getMaxCpu())
                .build();
    }

    public List<InternalPlanDto> internalPlans(UUID assignmentId) {
        assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found: " + assignmentId));
        List<TestPlan> plans = testPlanRepository.findAllByAssignmentIdOrderBySequenceOrderAsc(assignmentId);
        if (plans.isEmpty()) {
            return List.of();
        }
        List<TestStep> steps = testStepRepository
                .findAllByPlanIdInOrderByStepOrderAsc(plans.stream().map(TestPlan::getId).toList());
        return plans.stream()
                .map(plan -> {
                    List<InternalStepDto> stepDtos = steps.stream()
                            .filter(s -> s.getPlanId().equals(plan.getId()))
                            .map(s -> InternalStepDto.builder()
                                    .id(s.getId())
                                    .stepOrder(s.getStepOrder())
                                    .name(s.getName())
                                    .stepType(s.getStepType().name())
                                    .config(s.getConfig())
                                    .expectedResult(s.getExpectedResult())
                                    .weight(s.getWeight())
                                    .timeoutMs(s.getTimeoutMs())
                                    .required(s.getRequired())
                                    .build())
                            .toList();
                    return InternalPlanDto.builder()
                            .id(plan.getId())
                            .name(plan.getName())
                            .sequenceOrder(plan.getSequenceOrder())
                            .weight(plan.getWeight())
                            .steps(stepDtos)
                            .build();
                })
                .toList();
    }

    /**
     * Plan weights of many assignments in two queries, for result-service's class
     * transcript: one {@link #internalPlans} call per assignment took ~1 s each on stg and
     * pushed the transcript past its callers' timeouts. An existing assignment without plans
     * maps to an empty list; an unknown one is left out. Review: 2026-12-20.
     */
    public Map<UUID, List<InternalPlanWeightDto>> internalPlanWeights(List<UUID> assignmentIds) {
        Map<UUID, List<InternalPlanWeightDto>> out = new LinkedHashMap<>();
        if (assignmentIds == null || assignmentIds.isEmpty()) {
            return out;
        }
        for (Assignment assignment : assignmentRepository.findAllById(assignmentIds)) {
            out.put(assignment.getId(), new ArrayList<>());
        }
        if (out.isEmpty()) {
            return out;
        }
        for (TestPlan plan : testPlanRepository.findAllByAssignmentIdIn(out.keySet())) {
            out.get(plan.getAssignmentId()).add(new InternalPlanWeightDto(plan.getId(), plan.getWeight()));
        }
        return out;
    }

    public AssignmentExistsResponse internalExists(UUID assignmentId) {
        boolean exists = assignmentRepository.existsByIdAndPublished(assignmentId, true);
        return new AssignmentExistsResponse(exists);
    }

    public AssignmentOwnerResponse internalAssignmentOwner(UUID assignmentId) {
        Assignment a = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found: " + assignmentId));
        return new AssignmentOwnerResponse(a.getOwnerId());
    }

    // ---------- helpers ----------

    private String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null ? cur.getMessage() : cur.toString();
    }

    private String serializeIfPresent(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to serialize JSON field: " + e.getMessage());
        }
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("Stored config/expected JSON failed to parse: {}", e.toString());
            return null;
        }
    }

    private StepResponse toStepResponse(TestStep step) {
        return StepResponse.builder()
                .id(step.getId())
                .stepOrder(step.getStepOrder())
                .name(step.getName())
                .description(step.getDescription())
                .type(step.getStepType().name())
                .config(parse(step.getConfig()))
                .expectedResult(parse(step.getExpectedResult()))
                .weight(step.getWeight())
                .timeoutMs(step.getTimeoutMs())
                .required(step.getRequired())
                .build();
    }

    private PlanResponse toPlanResponse(TestPlan plan, List<TestStep> steps) {
        return PlanResponse.builder()
                .id(plan.getId())
                .name(plan.getName())
                .description(plan.getDescription())
                .sequenceOrder(plan.getSequenceOrder())
                .weight(plan.getWeight())
                .steps(steps.stream().map(this::toStepResponse).toList())
                .build();
    }
}
