package vn.edu.ptit.web_grading_system.course_service.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.edu.ptit.web_grading_system.course_service.dto.response.AssignmentResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.response.StudentPlanResponse;
import vn.edu.ptit.web_grading_system.course_service.dto.response.StudentStepResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.AssignmentPurpose;
import vn.edu.ptit.web_grading_system.course_service.entity.ClassStudent;
import vn.edu.ptit.web_grading_system.course_service.entity.StepType;
import vn.edu.ptit.web_grading_system.course_service.entity.TestPlan;
import vn.edu.ptit.web_grading_system.course_service.entity.TestStep;
import vn.edu.ptit.web_grading_system.course_service.exception.ResourceNotFoundException;
import vn.edu.ptit.web_grading_system.course_service.mapper.AssignmentMapper;
import vn.edu.ptit.web_grading_system.course_service.repository.AssignmentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.ClassStudentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.CourseClassRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestPlanRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestStepRepository;

import java.util.List;
import java.util.UUID;

/**
 * Student-facing read path. Students see only published assignments of classes they
 * are enrolled in (class_students.student_user_id). Steps are sanitized: grading
 * plumbing (DELAY/EXTRACT) is dropped and credential/expected fields
 * (connection, extract, expected) are stripped from config before returning.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StudentAssignmentService {

    private final AssignmentRepository assignmentRepository;
    private final ClassStudentRepository classStudentRepository;
    private final TestPlanRepository testPlanRepository;
    private final TestStepRepository testStepRepository;
    private final AssignmentMapper assignmentMapper;
    private final ObjectMapper objectMapper;
    private final StudentIdentityService studentIdentityService;
    private final CourseClassRepository courseClassRepository;

    private List<UUID> enrolledClassIds(UUID studentId) {
        return classStudentRepository.findAllByStudentUserId(studentId).stream()
                .map(ClassStudent::getClassId)
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<AssignmentResponse> listAssignments(UUID studentId, String email, UUID classId,
                                                    AssignmentPurpose purpose, String topic,
                                                    String search, Pageable pageable) {
        studentIdentityService.linkStudent(studentId, email);
        AssignmentPurpose effective = purpose != null ? purpose : AssignmentPurpose.GRADED;
        String t = StringUtils.hasText(topic) ? topic.trim() : null;

        // Review: 2026-10-26, practice-exercises feature
        // Practice assignments are class-independent: visible to every student, no enrollment
        // required (class_id is NULL). Skip the enrolled-class lookup entirely.
        if (effective == AssignmentPurpose.PRACTICE) {
            return assignmentRepository.findPublishedPractice(t, search, pageable)
                    .map(assignmentMapper::toResponse);
        }

        List<UUID> classIds = enrolledClassIds(studentId);
        if (classIds.isEmpty()) {
            return Page.empty(pageable);
        }
        Page<AssignmentResponse> page = assignmentRepository
                .findPublishedForStudent(classIds, classId, t, search, pageable)
                .map(assignmentMapper::toResponse);
        AssignmentClassNames.fill(courseClassRepository, page.getContent());
        return page;
    }

    public List<String> listTopics() {
        return assignmentRepository.findDistinctPublishedTopics(AssignmentPurpose.PRACTICE);
    }

    @Transactional(readOnly = true)
    public AssignmentResponse getAssignment(UUID studentId, String email, UUID assignmentId) {
        studentIdentityService.linkStudent(studentId, email);
        requireVisible(studentId, assignmentId);
        AssignmentResponse response = assignmentMapper.toResponse(assignmentRepository.getReferenceById(assignmentId));
        AssignmentClassNames.fill(courseClassRepository, java.util.Arrays.asList(response));
        return response;
    }

    @Transactional(readOnly = true)
    public List<StudentPlanResponse> listPlans(UUID studentId, String email, UUID assignmentId) {
        studentIdentityService.linkStudent(studentId, email);
        requireVisible(studentId, assignmentId);
        List<TestPlan> plans = testPlanRepository
                .findAllByAssignmentIdOrderBySequenceOrderAsc(assignmentId);
        List<TestStep> steps = testStepRepository
                .findAllByPlanIdInOrderByStepOrderAsc(plans.stream().map(TestPlan::getId).toList());
        return plans.stream()
                .map(plan -> StudentPlanResponse.builder()
                        .id(plan.getId())
                        .name(plan.getName())
                        .description(plan.getDescription())
                        .sequenceOrder(plan.getSequenceOrder())
                        .weight(plan.getWeight())
                        .steps(steps.stream()
                                .filter(s -> s.getPlanId().equals(plan.getId()))
                                .filter(s -> s.getStepType() != StepType.DELAY
                                        && s.getStepType() != StepType.EXTRACT)
                                .map(this::toSanitizedStep)
                                .toList())
                        .build())
                .toList();
    }

    private StudentStepResponse toSanitizedStep(TestStep step) {
        // No `required` on purpose: it drives executor cascade-skip behaviour, and
        // students (and the AI assistant tools that forward this JSON to the model)
        // read it as "this question is mandatory". Review: 2026-11-12.
        return StudentStepResponse.builder()
                .id(step.getId())
                .stepOrder(step.getStepOrder())
                .name(step.getName())
                .description(step.getDescription())
                .type(step.getStepType().name())
                .config(sanitizeConfig(step))
                .weight(step.getWeight())
                .timeoutMs(step.getTimeoutMs())
                .build();
    }

    private JsonNode sanitizeConfig(TestStep step) {
        // Review: 2026-12-08, user report — students saw the lecturer's verification
        // SQL (DB_QUERY.query). The SQL itself is implementation detail of the
        // grading; the structural expectations stay visible so students know what
        // schema/data their app must have: DB_QUERY keeps `expected` (row_count,
        // columns), DB_SCHEMA_CHECK keeps `checks`. `connection` (credentials,
        // endpoint) is always stripped. expected_status stays on HTTP steps on
        // purpose (2026-12-08, user decision): it is part of the API contract the
        // student must implement.
        JsonNode node = parse(step.getConfig());
        if (node == null || !node.isObject()) {
            return node;
        }
        ObjectNode copy = (ObjectNode) node.deepCopy();
        copy.remove("connection");
        switch (step.getStepType()) {
            // SQL là cách giảng viên cài đặt bước, không phải yêu cầu với sinh viên:
            // DB_QUERY chạy 1 câu verify, DB_MIGRATION chạy mảng statements[] DDL/DML.
            case DB_QUERY -> copy.remove("query");
            case DB_MIGRATION -> copy.remove("statements");
            // Review: 2026-11-06 — student-facing endpoints must never expose
            // assertion details (json_path, field_equals, contains, etc.) because
            // they reveal the grading answers. `expected` on HTTP steps is the
            // grader's answer key and stays hidden as well.
            case HTTP_REQUEST -> copy.remove(List.of("extract", "expected",
                    "assertions"));
            default -> copy.remove(List.of("extract", "expected", "assertions"));
        }
        return copy;
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("Stored step config failed to parse: {}", e.toString());
            return null;
        }
    }

    private Assignment requireVisible(UUID studentId, UUID assignmentId) {
        Assignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assignment not found: " + assignmentId));
        if (!Boolean.TRUE.equals(assignment.getPublished())) {
            throw new ResourceNotFoundException("Assignment not found: " + assignmentId);
        }
        // Review: 2026-10-26, practice-exercises feature
        // Practice assignments are class-independent: visible to every student regardless of
        // enrollment (class_id is NULL). No enrolled-class check needed.
        if (assignment.getPurpose() == AssignmentPurpose.PRACTICE) {
            return assignment;
        }
        if (!enrolledClassIds(studentId).contains(assignment.getClassId())) {
            throw new ResourceNotFoundException("Assignment not found: " + assignmentId);
        }
        return assignment;
    }
}
