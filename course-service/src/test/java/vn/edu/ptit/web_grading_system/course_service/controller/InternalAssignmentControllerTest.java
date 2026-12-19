package vn.edu.ptit.web_grading_system.course_service.controller;

import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import vn.edu.ptit.web_grading_system.course_service.client.ExecutorInternalClient;
import vn.edu.ptit.web_grading_system.course_service.dto.internal.InternalPlanWeightDto;
import vn.edu.ptit.web_grading_system.course_service.service.TestPlanService;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalAssignmentControllerTest {

    /** Path and JSON shape that result-service's CourseServicePlansClient.planWeights relies on. */
    @Test
    void planWeights_takesIdArray_returnsWeightsKeyedByAssignment() throws Exception {
        UUID assignment = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        TestPlanService service = Mockito.mock(TestPlanService.class);
        Mockito.when(service.internalPlanWeights(List.of(assignment)))
                .thenReturn(Map.of(assignment, List.of(new InternalPlanWeightDto(plan, 3))));
        var mvc = MockMvcBuilders.standaloneSetup(new InternalAssignmentController(
                service, Mockito.mock(ExecutorInternalClient.class), Tracer.NOOP)).build();

        mvc.perform(post("/api/v1/internal/assignments/plan-weights")
                        .contentType(MediaType.APPLICATION_JSON).content("[\"" + assignment + "\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['" + assignment + "'][0].id").value(plan.toString()))
                .andExpect(jsonPath("$['" + assignment + "'][0].weight").value(3));
    }
}
