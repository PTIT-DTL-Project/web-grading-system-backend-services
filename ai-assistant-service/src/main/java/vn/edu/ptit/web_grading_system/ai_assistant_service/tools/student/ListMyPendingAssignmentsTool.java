package vn.edu.ptit.web_grading_system.ai_assistant_service.tools.student;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.CourseServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.ResultServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.SubmissionServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.ApiEnvelope;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.ResultDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.AssignmentSummaryDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.PageDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.SubmissionSummaryDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.*;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
@Component
public class ListMyPendingAssignmentsTool implements AgentTool {
    private final CourseServiceClient courseServiceClient;
    private final SubmissionServiceClient submissionServiceClient;
    private Tracer tracer;
    private ResultServiceClient resultServiceClient;
    /** Tỷ lệ điểm tối thiểu (điểm / điểm tối đa) để coi bài là đã hoàn thành đạt yêu cầu. */
    static final double PASS_RATIO = 0.8;

    public ListMyPendingAssignmentsTool(CourseServiceClient courseServiceClient, SubmissionServiceClient submissionServiceClient, Tracer tracer) {
        this.courseServiceClient = courseServiceClient;
        this.submissionServiceClient = submissionServiceClient;
        this.tracer = tracer;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ListMyPendingAssignmentsTool(CourseServiceClient courseServiceClient, SubmissionServiceClient submissionServiceClient) {
        this.courseServiceClient = courseServiceClient;
        this.submissionServiceClient = submissionServiceClient;
        this.tracer = null;
    }

    

    


            
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setResultServiceClient(ResultServiceClient resultServiceClient) {
        this.resultServiceClient = resultServiceClient;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTracer(Tracer tracer) {
        this.tracer = tracer;
    }

    // Review: 2026-11-09, PR #93 follow-up — wrap internal Feign calls in explicit spans
    // so service-to-service calls are visible in Tempo (not blank gaps).
    private <T> T traceFeign(String spanName, Supplier<T> call) {
        if (tracer == null) { return call.get(); }
        Span span = tracer.nextSpan().name(spanName).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            return call.get();
        } catch (Throwable ex) {
            if (span != null) { span.error(ex); }
            throw ex;
        } finally {
            if (span != null) { span.end(); }
        }
    }

    @Override
    public String getName() {
        return "listMyPendingAssignments";
    }

    @Override
    public String getDescription() {
        return "Lấy danh sách các bài tập mà sinh viên chưa nộp hoặc đã nộp nhưng chưa đạt (điểm lần nộp gần nhất "
                + "dưới 80%). Mỗi bài có status: NOT_SUBMITTED (chưa nộp), NOT_PASSED (đã nộp, chưa đạt, kèm điểm), "
                + "GRADING (đã nộp, chưa có điểm). Bài đã đạt không có trong danh sách. Dùng các trường đếm "
                + "total/notSubmitted thay vì tự đếm.";
    }

    @Override
    public ToolDefinition getDefinition() {
        return new ToolDefinition(
                "listMyPendingAssignments",
                getDescription(),
                "1.0",
                "student",
                "read",
                "assignment",
                EffectType.READ,
                Set.of("ROLE_STUDENT"),
                Duration.ofSeconds(15),
                10000
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, AgentContext context) {
        if (context.roles() == null || !context.roles().contains("ROLE_STUDENT")) {
            return ToolResult.error("FORBIDDEN", "Chỉ sinh viên mới có quyền sử dụng công cụ này", false);
        }

        try {
            PageDto<AssignmentSummaryDto> assPage = traceFeign("client.course-service.listStudentAssignments",
                    () -> courseServiceClient.listStudentAssignments(
                            context.userId().toString(),
                            context.email(),
                            null,
                            null,
                            0,
                            50,
                            context.gatewaySecret()
                    ));

            PageDto<SubmissionSummaryDto> subPage = traceFeign("client.submission-service.listMySubmissions",
                    () -> submissionServiceClient.listMySubmissions(
                            context.userId().toString(),
                            0,
                            100,
                            context.gatewaySecret()
                    ));

            // Điểm không nằm ở submission-service (trường score ở đó luôn rỗng) mà ở result-service, nên lấy
            // điểm của lần nộp gần nhất từng bài từ result-service.
            Map<UUID, SubmissionSummaryDto> latestByAssignment = new HashMap<>();
            if (subPage != null && subPage.getContent() != null) {
                for (SubmissionSummaryDto sub : subPage.getContent()) {
                    if (sub.getAssignmentId() == null) continue;
                    latestByAssignment.merge(sub.getAssignmentId(), sub, (a, b) -> createdAt(a).isAfter(createdAt(b)) ? a : b);
                }
            }

            List<Map<String, Object>> items = new ArrayList<>();
            if (assPage != null && assPage.getContent() != null) {
                for (AssignmentSummaryDto a : assPage.getContent()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", a.getId());
                    item.put("classId", a.getClassId());
                    item.put("title", a.getTitle());
                    item.put("deadline", a.getDeadline());
                    SubmissionSummaryDto latest = latestByAssignment.get(a.getId());
                    if (latest == null) {
                        item.put("status", "NOT_SUBMITTED");
                        items.add(item);
                        continue;
                    }
                    double[] score = latestScore(latest.getId(), context);
                    if (score == null) {
                        item.put("status", "GRADING");
                        item.put("latestSubmissionId", latest.getId());
                        items.add(item);
                    } else if (score[1] <= 0 || score[0] / score[1] < PASS_RATIO) {
                        item.put("status", "NOT_PASSED");
                        item.put("latestSubmissionId", latest.getId());
                        item.put("latestScore", score[0]);
                        item.put("maxScore", score[1]);
                        items.add(item);
                    }
                }
            }
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("total", items.size());
            pending.put("notSubmitted", items.stream().filter(i -> "NOT_SUBMITTED".equals(i.get("status"))).count());
            pending.put("items", items);
            return ToolResult.ok(pending);
        } catch (Exception e) {
            log.error("Failed to list pending assignments for student {}", context.userId(), e);
            return ToolResult.error("PENDING_ASSIGNMENTS_ERROR", "Không thể lấy bài tập chờ làm: " + e.getMessage(), true);
        }
    }

    private static Instant createdAt(SubmissionSummaryDto s) {
        return s.getCreatedAt() == null ? Instant.EPOCH : s.getCreatedAt();
    }

    /** {điểm, điểm tối đa} của bài nộp, cộng trên các dòng kết quả; null nếu chưa có điểm hoặc không đọc được. */
    private double[] latestScore(UUID submissionId, AgentContext context) {
        if (resultServiceClient == null) return null;
        try {
            ApiEnvelope<List<ResultDto>> envelope = traceFeign("client.result-service.getBySubmissionId",
                    () -> resultServiceClient.getBySubmissionId(submissionId, context.userId().toString(),
                            context.gatewaySecret()));
            List<ResultDto> rows = envelope == null || envelope.getData() == null ? List.of() : envelope.getData();
            double score = 0, max = 0;
            boolean any = false;
            for (ResultDto r : rows) {
                if (Boolean.FALSE.equals(r.getLatest()) || r.getScore() == null || r.getMaxScore() == null) continue;
                score += r.getScore().doubleValue();
                max += r.getMaxScore().doubleValue();
                any = true;
            }
            return any ? new double[]{score, max} : null;
        } catch (Exception e) {
            log.warn("Không đọc được điểm của bài nộp {}: {}", submissionId, e.getClass().getSimpleName());
            return null;
        }
    }
}
