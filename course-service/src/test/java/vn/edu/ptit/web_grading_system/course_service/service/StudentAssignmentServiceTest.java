package vn.edu.ptit.web_grading_system.course_service.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;
import vn.edu.ptit.web_grading_system.course_service.dto.response.StudentPlanResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.ClassStudent;
import vn.edu.ptit.web_grading_system.course_service.entity.StepType;
import vn.edu.ptit.web_grading_system.course_service.entity.TestPlan;
import vn.edu.ptit.web_grading_system.course_service.entity.TestStep;
import vn.edu.ptit.web_grading_system.course_service.exception.ResourceNotFoundException;
import vn.edu.ptit.web_grading_system.course_service.mapper.AssignmentMapper;
import vn.edu.ptit.web_grading_system.course_service.repository.AssignmentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.ClassStudentRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestPlanRepository;
import vn.edu.ptit.web_grading_system.course_service.repository.TestStepRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentAssignmentServiceTest {

    private final UUID STUDENT = UUID.randomUUID();
    private final String EMAIL = "student@ptit.edu.vn";
    private final UUID CLASS_ID = UUID.randomUUID();
    private final UUID ASSIGNMENT_ID = UUID.randomUUID();
    private final UUID PLAN_ID = UUID.randomUUID();

    private final AssignmentRepository assignmentRepo = Mockito.mock(AssignmentRepository.class);
    private final ClassStudentRepository classStudentRepo = Mockito.mock(ClassStudentRepository.class);
    private final TestPlanRepository planRepo = Mockito.mock(TestPlanRepository.class);
    private final TestStepRepository stepRepo = Mockito.mock(TestStepRepository.class);
    private final StudentAssignmentService service = new StudentAssignmentService(
            assignmentRepo, classStudentRepo,
            planRepo, stepRepo,
            Mockito.mock(AssignmentMapper.class),
            new ObjectMapper(),
            Mockito.mock(StudentIdentityService.class),
            Mockito.mock(vn.edu.ptit.web_grading_system.course_service.repository.CourseClassRepository.class));

    private void stubVisible() {
        Mockito.when(classStudentRepo.findAllByStudentUserId(STUDENT))
                .thenReturn(List.of(ClassStudent.builder().classId(CLASS_ID).build()));
        Mockito.when(assignmentRepo.findById(ASSIGNMENT_ID))
                .thenReturn(Optional.of(Assignment.builder()
                        .classId(CLASS_ID).published(true).build()));
    }

    @Test
    void listPlans_sanitizesStudentView() {
        stubVisible();
        Mockito.when(planRepo.findAllByAssignmentIdOrderBySequenceOrderAsc(ASSIGNMENT_ID))
                .thenReturn(List.of(TestPlan.builder().id(PLAN_ID).name("Basic").sequenceOrder(1).build()));
        TestStep http = TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(1).name("hit api")
                .description("Call the endpoint").stepType(StepType.HTTP_REQUEST)
                .config("{\"method\":\"GET\",\"path\":\"/x\",\"connection\":{\"password\":\"secret\"},\"extract\":[{\"name\":\"id\"}],\"assertions\":[{\"kind\":\"status\",\"equals\":201}]}")
                .build();
        TestStep delay = TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(2).name("wait")
                .stepType(StepType.DELAY).config("{\"duration_ms\":1000}").build();
        TestStep db = TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(3).name("check db")
                .stepType(StepType.DB_QUERY)
                .config("{\"query\":\"select 1\",\"connection\":{\"password\":\"x\"},\"expected\":{\"row_count\":1}}")
                .build();
        TestStep schema = TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(4).name("check schema")
                .stepType(StepType.DB_SCHEMA_CHECK)
                .config("{\"connection\":{\"password\":\"x\"},\"checks\":[{\"kind\":\"TABLE_EXISTS\",\"table_name\":\"students\"}]}")
                .build();
        Mockito.when(stepRepo.findAllByPlanIdInOrderByStepOrderAsc(List.of(PLAN_ID)))
                .thenReturn(List.of(http, delay, db, schema));

        List<StudentPlanResponse> plans = service.listPlans(STUDENT, EMAIL, ASSIGNMENT_ID);

        assertEquals(1, plans.size());
        assertEquals(3, plans.get(0).getSteps().size()); // DELAY dropped
        assertEquals("Call the endpoint", plans.get(0).getSteps().get(0).getDescription());
        var cfg = plans.get(0).getSteps().get(0).getConfig();
        assertNotNull(cfg);
        assertFalse(cfg.has("connection"), "credentials must be stripped");
        assertFalse(cfg.has("extract"), "extract must be stripped");
        assertFalse(cfg.has("expected"), "expected must be stripped");
        assertFalse(cfg.has("assertions"), "assertions must be stripped — grading answers must not leak to students");
        // Review: 2026-12-08 — the verification SQL is lecturer implementation detail;
        // the structural expectations stay so students know what to build.
        var dbStep = plans.get(0).getSteps().get(1);
        assertEquals("DB_QUERY", dbStep.getType());
        var dbCfg = dbStep.getConfig();
        assertNotNull(dbCfg);
        assertFalse(dbCfg.has("query"), "verification SQL must be hidden from students");
        assertFalse(dbCfg.has("connection"), "DB credentials must be stripped");
        assertTrue(dbCfg.has("expected"), "row_count/columns expectations stay visible");
        var schemaStep = plans.get(0).getSteps().get(2);
        assertEquals("DB_SCHEMA_CHECK", schemaStep.getType());
        var schemaCfg = schemaStep.getConfig();
        assertNotNull(schemaCfg);
        assertFalse(schemaCfg.has("connection"), "DB credentials must be stripped");
        assertTrue(schemaCfg.has("checks"), "schema expectations (tables, columns) stay visible");
        // Review: 2026-12-08 — DB_MIGRATION statements[] are lecturer-authored SQL:
        // hidden, same boundary as DB_QUERY.query.
        TestStep migration = TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(5).name("migrate")
                .stepType(StepType.DB_MIGRATION)
                .config("{\"connection\":{\"password\":\"x\"},\"statements\":[\"CREATE TABLE t(id int)\"]}")
                .build();
        Mockito.when(stepRepo.findAllByPlanIdInOrderByStepOrderAsc(List.of(PLAN_ID)))
                .thenReturn(List.of(http, delay, db, schema, migration));
        plans = service.listPlans(STUDENT, EMAIL, ASSIGNMENT_ID);
        var migStep = plans.get(0).getSteps().get(3);
        assertEquals("DB_MIGRATION", migStep.getType());
        var migCfg = migStep.getConfig();
        assertNotNull(migCfg);
        assertFalse(migCfg.has("statements"), "migration SQL must be hidden from students");
        assertFalse(migCfg.has("connection"), "DB credentials must be stripped");
    }

    /**
     * Both fields {@code StudentStepResponse} drops must stay absent from the wire payload:
     * `is_required` is executor cascade semantics (a failing required step SKIPs the rest) that
     * students and the AI assistant's plan tool read as "this question is mandatory", and
     * `expectedResult` is the grader's answer key. Review: 2026-11-12 (expectedResult per
     * Pullfrog review of PR #97).
     */
    @Test
    void listPlans_neverSerializesRequiredOrExpectedResult() throws Exception {
        stubVisible();
        Mockito.when(planRepo.findAllByAssignmentIdOrderBySequenceOrderAsc(ASSIGNMENT_ID))
                .thenReturn(List.of(TestPlan.builder().id(PLAN_ID).name("Basic").sequenceOrder(1).build()));
        Mockito.when(stepRepo.findAllByPlanIdInOrderByStepOrderAsc(List.of(PLAN_ID)))
                .thenReturn(List.of(TestStep.builder().id(UUID.randomUUID()).planId(PLAN_ID).stepOrder(1)
                        .name("hit api").stepType(StepType.HTTP_REQUEST)
                        .config("{\"method\":\"GET\",\"path\":\"/x\"}")
                        .expectedResult("{\"status\":201}")
                        .required(false).build()));

        String json = tools.jackson.databind.json.JsonMapper.builder().build()
                .writeValueAsString(service.listPlans(STUDENT, EMAIL, ASSIGNMENT_ID));

        assertFalse(json.contains("required"), json);
        assertFalse(json.contains("expectedResult"), json);
    }

    @Test
    void hiddenAssignment_is404() {
        Mockito.when(classStudentRepo.findAllByStudentUserId(STUDENT))
                .thenReturn(List.of(ClassStudent.builder().classId(CLASS_ID).build()));
        Mockito.when(assignmentRepo.findById(ASSIGNMENT_ID))
                .thenReturn(Optional.of(Assignment.builder().classId(CLASS_ID).published(false).build()));

        assertThrows(ResourceNotFoundException.class, () -> service.listPlans(STUDENT, EMAIL, ASSIGNMENT_ID));
    }

    @Test
    void notEnrolled_is404() {
        Mockito.when(classStudentRepo.findAllByStudentUserId(STUDENT))
                .thenReturn(List.of()); // student in no class

        assertThrows(ResourceNotFoundException.class, () -> service.listPlans(STUDENT, EMAIL, ASSIGNMENT_ID));
    }

}
