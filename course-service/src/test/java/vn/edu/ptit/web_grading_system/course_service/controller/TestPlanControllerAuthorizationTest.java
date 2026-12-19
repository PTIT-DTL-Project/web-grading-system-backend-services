package vn.edu.ptit.web_grading_system.course_service.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import vn.edu.ptit.web_grading_system.course_service.config.GatewayTrustProperties;
import vn.edu.ptit.web_grading_system.course_service.config.SecurityConfig;
import vn.edu.ptit.web_grading_system.course_service.security.HeaderAuthenticationFilter;
import vn.edu.ptit.web_grading_system.course_service.service.HttpLogService;
import vn.edu.ptit.web_grading_system.course_service.service.TestPlanService;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Role matrix for {@link TestPlanController} (Review: 2026-09-30, Pullfrog review
 * feat/DAT-8): the grading test plans and steps define the rubric, so a student must not
 * read or edit them. Trust-header setup and the chain-only MockMvc rationale are spelled
 * out in {@link ClassAuthorizationTest}.
 */
@WebMvcTest(controllers = TestPlanController.class)
@Import({SecurityConfig.class, HeaderAuthenticationFilter.class})
@EnableConfigurationProperties(GatewayTrustProperties.class)
@TestPropertySource(properties = "gateway.security.secret=" + TestPlanControllerAuthorizationTest.SECRET)
class TestPlanControllerAuthorizationTest {

    static final String SECRET = "test-gateway-secret";

    private static final UUID OWNER = UUID.fromString("2d93941a-4221-458b-a03d-43bd6315d02e");
    private static final UUID ASSIGNMENT_ID = UUID.fromString("6f3d6d6e-0000-4000-8000-000000000003");
    private static final UUID PLAN_ID = UUID.fromString("6f3d6d6e-0000-4000-8000-000000000004");

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    private MockMvc mockMvc;

    @MockitoBean
    private TestPlanService testPlanService;

    @MockitoBean
    private HttpLogService httpLogService;

    @BeforeEach
    void buildMockMvc() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .addFilters(securityFilterChain)
                .build();
    }

    /** Trust headers as the gateway would stamp them for a caller holding {@code roles}. */
    private static MockHttpServletRequestBuilder asCaller(MockHttpServletRequestBuilder request, String roles) {
        MockHttpServletRequestBuilder stamped = request
                .header("X-User-Id", OWNER)
                .header("X-Gateway-Secret", SECRET);
        return roles != null ? stamped.header("X-User-Roles", roles) : stamped;
    }

    // --- read ------------------------------------------------------------------

    @Test
    void lecturerMayListTestPlans() throws Exception {
        mockMvc.perform(asCaller(get("/api/v1/assignments/{id}/plans", ASSIGNMENT_ID), "LECTURER"))
                .andExpect(status().isOk());
    }

    @Test
    void studentMayNotListTestPlans() throws Exception {
        mockMvc.perform(asCaller(get("/api/v1/assignments/{id}/plans", ASSIGNMENT_ID), "STUDENT"))
                .andExpect(status().isForbidden());
    }

    @Test
    void studentMayNotListTheStepsOfAPlan() throws Exception {
        mockMvc.perform(asCaller(
                        get("/api/v1/assignments/{id}/plans/{planId}/steps", ASSIGNMENT_ID, PLAN_ID), "STUDENT"))
                .andExpect(status().isForbidden());
    }

    @Test
    void callerWithNoRolesMayNotListTestPlans() throws Exception {
        // Fail closed: absent X-User-Roles must mean no role, never "unrestricted".
        mockMvc.perform(asCaller(get("/api/v1/assignments/{id}/plans", ASSIGNMENT_ID), null))
                .andExpect(status().isForbidden());
    }

    // --- write -----------------------------------------------------------------

    @Test
    void studentMayNotCreateQuestionWithSteps() throws Exception {
        mockMvc.perform(asCaller(post("/api/v1/assignments/{id}/plans/with-steps", ASSIGNMENT_ID)
                        .contentType("application/json")
                        .content("{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":0},\"steps\":[{\"name\":\"check\",\"stepOrder\":0,\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/\"}}]}"),
                        "STUDENT"))
                .andExpect(status().isForbidden());
    }

    private static final String ONE_QUESTION = "{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":0},\"steps\":[{\"name\":\"check\",\"stepOrder\":0,\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/\"}}]}";

    private MockHttpServletRequestBuilder createQuestions(String questions) {
        return post("/api/v1/assignments/{id}/plans/batch-with-steps", ASSIGNMENT_ID)
                .contentType("application/json").content("{\"questions\":[" + questions + "]}");
    }

    @Test
    void onlyLecturerMayCreateSeveralQuestions() throws Exception {
        mockMvc.perform(asCaller(createQuestions(ONE_QUESTION), "STUDENT")).andExpect(status().isForbidden());
        mockMvc.perform(asCaller(createQuestions(ONE_QUESTION), "LECTURER")).andExpect(status().isCreated());
    }

    @Test
    void severalQuestionsMustBeOneToTenCompleteQuestions() throws Exception {
        mockMvc.perform(asCaller(createQuestions(""), "LECTURER")).andExpect(status().isBadRequest());
        mockMvc.perform(asCaller(createQuestions("null"), "LECTURER")).andExpect(status().isBadRequest());
        mockMvc.perform(asCaller(createQuestions("{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":0},\"steps\":[]}"), "LECTURER"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asCaller(createQuestions(String.join(",", java.util.Collections.nCopies(11, ONE_QUESTION))), "LECTURER"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void studentMayNotDeleteATestPlan() throws Exception {
        mockMvc.perform(asCaller(
                        delete("/api/v1/assignments/{id}/plans/{planId}", ASSIGNMENT_ID, PLAN_ID), "STUDENT"))
                .andExpect(status().isForbidden());
    }

    @Test
    void lecturerMayDeleteATestPlan() throws Exception {
        mockMvc.perform(asCaller(
                        delete("/api/v1/assignments/{id}/plans/{planId}", ASSIGNMENT_ID, PLAN_ID), "LECTURER"))
                .andExpect(status().isOk());
    }
}
