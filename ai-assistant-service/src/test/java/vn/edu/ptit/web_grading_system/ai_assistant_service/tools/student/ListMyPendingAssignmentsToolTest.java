package vn.edu.ptit.web_grading_system.ai_assistant_service.tools.student;

import org.junit.jupiter.api.Test;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.CourseServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.ResultServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.SubmissionServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.ApiEnvelope;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.AssignmentSummaryDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.PageDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.ResultDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.SubmissionSummaryDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentContext;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ListMyPendingAssignmentsToolTest {

    private final UUID student = UUID.randomUUID();
    private final AgentContext ctx = new AgentContext(student, "sv@ptit.edu.vn", Set.of("ROLE_STUDENT"),
            UUID.randomUUID(), UUID.randomUUID(), "secret");

    private static AssignmentSummaryDto assignment(UUID id, String title) {
        return AssignmentSummaryDto.builder().id(id).title(title).published(true).build();
    }

    private static SubmissionSummaryDto submission(UUID id, UUID assignmentId, Instant at) {
        // score ở submission-service luôn rỗng; điểm thật nằm ở result-service.
        return SubmissionSummaryDto.builder().id(id).assignmentId(assignmentId).createdAt(at).score(null).build();
    }

    private static ApiEnvelope<List<ResultDto>> result(double score, double max) {
        return ApiEnvelope.<List<ResultDto>>builder().data(List.of(ResultDto.builder()
                .score(BigDecimal.valueOf(score)).maxScore(BigDecimal.valueOf(max)).latest(true).build())).build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void classifiesByLatestResultScoreFromResultService() {
        UUID passed = UUID.randomUUID(), failed = UUID.randomUUID(), grading = UUID.randomUUID(), fresh = UUID.randomUUID();
        UUID oldPassedSub = UUID.randomUUID(), latestFailedSub = UUID.randomUUID(), olderFailedSub = UUID.randomUUID();
        UUID gradingSub = UUID.randomUUID();
        Instant t0 = Instant.parse("2026-10-01T00:00:00Z");

        CourseServiceClient course = mock(CourseServiceClient.class);
        when(course.listStudentAssignments(anyString(), any(), isNull(), isNull(), anyInt(), anyInt(), any()))
                .thenReturn(PageDto.<AssignmentSummaryDto>builder().content(List.of(
                        assignment(passed, "Đã đạt"), assignment(failed, "Chưa đạt"),
                        assignment(grading, "Đang chấm"), assignment(fresh, "Chưa nộp"))).build());
        SubmissionServiceClient submissions = mock(SubmissionServiceClient.class);
        when(submissions.listMySubmissions(anyString(), anyInt(), anyInt(), any()))
                .thenReturn(PageDto.<SubmissionSummaryDto>builder().content(List.of(
                        submission(oldPassedSub, passed, t0),
                        submission(olderFailedSub, failed, t0),
                        submission(latestFailedSub, failed, t0.plusSeconds(60)),
                        submission(gradingSub, grading, t0))).build());
        ResultServiceClient results = mock(ResultServiceClient.class);
        when(results.getBySubmissionId(eq(oldPassedSub), anyString(), any())).thenReturn(result(10, 10));
        when(results.getBySubmissionId(eq(olderFailedSub), anyString(), any())).thenReturn(result(10, 10));
        when(results.getBySubmissionId(eq(latestFailedSub), anyString(), any())).thenReturn(result(5, 10));
        when(results.getBySubmissionId(eq(gradingSub), anyString(), any()))
                .thenReturn(ApiEnvelope.<List<ResultDto>>builder().data(List.of()).build());

        ListMyPendingAssignmentsTool tool = new ListMyPendingAssignmentsTool(course, submissions);
        tool.setResultServiceClient(results);
        ToolResult out = tool.execute(null, ctx);

        assertTrue(out.isSuccess());
        Map<String, Object> data = (Map<String, Object>) out.getData();
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        assertEquals(3, data.get("total"));
        assertEquals(1L, data.get("notSubmitted"));
        Map<UUID, String> statusById = new java.util.HashMap<>();
        items.forEach(i -> statusById.put((UUID) i.get("id"), (String) i.get("status")));
        assertEquals(Map.of(failed, "NOT_PASSED", grading, "GRADING", fresh, "NOT_SUBMITTED"), statusById,
                "bài đã đạt bị loại; bài chưa đạt xét theo lần nộp gần nhất (5/10), không theo lần cũ (10/10)");
    }
}
