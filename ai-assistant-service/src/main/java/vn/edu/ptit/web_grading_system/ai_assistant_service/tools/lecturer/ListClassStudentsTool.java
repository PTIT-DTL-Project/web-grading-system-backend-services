package vn.edu.ptit.web_grading_system.ai_assistant_service.tools.lecturer;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.CourseServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.PageDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.*;

import java.util.function.Supplier;

import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Component
public class ListClassStudentsTool implements AgentTool {
    private final CourseServiceClient courseServiceClient;
    private Tracer tracer;

    public ListClassStudentsTool(CourseServiceClient courseServiceClient, Tracer tracer) {
        this.courseServiceClient = courseServiceClient;
        this.tracer = tracer;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ListClassStudentsTool(CourseServiceClient courseServiceClient) {
        this.courseServiceClient = courseServiceClient;
        this.tracer = null;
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
        return "listClassStudents";
    }

    @Override
    public String getDescription() {
        return "Lấy danh sách sinh viên trong một lớp học do giảng viên phụ trách. Kết quả có classId và "
                + "totalStudents (sĩ số của lớp): dùng totalStudents thay vì tự đếm danh sách.";
    }

    @Override
    public ToolDefinition getDefinition() {
        return new ToolDefinition(
                "listClassStudents",
                getDescription(),
                "1.0",
                "lecturer",
                "read",
                "class_student",
                EffectType.READ,
                Set.of("ROLE_LECTURER"),
                Duration.ofSeconds(5),
                10000
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments, AgentContext context) {
        if (context.roles() == null || !context.roles().contains("ROLE_LECTURER")) {
            return ToolResult.error("FORBIDDEN", "Chỉ giảng viên mới có quyền sử dụng công cụ này", false);
        }

        if (arguments == null || !arguments.has("classId") || arguments.get("classId").isNull()) {
            return ToolResult.error("INVALID_ARGUMENTS", "Tham số 'classId' là bắt buộc", false);
        }

        try {
            UUID classId = UUID.fromString(arguments.get("classId").asText());
            int page = arguments.has("page") ? arguments.get("page").asInt(0) : 0;
            int size = arguments.has("size") ? arguments.get("size").asInt(50) : 50;

            PageDto<Object> result = traceFeign("client.course-service.listClassStudents",
                    () -> courseServiceClient.listClassStudents(
                            classId,
                            context.userId().toString(),
                            "ROLE_LECTURER",
                            page,
                            size,
                            context.gatewaySecret()
                    ));

            // Trả kèm mã lớp và sĩ số đếm sẵn: khi xem nhiều lớp, mô hình không phải tự đếm từng danh sách
            // và không ghép nhầm danh sách với lớp.
            java.util.List<Object> students = result != null ? result.getContent() : Collections.emptyList();
            java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("classId", classId.toString());
            out.put("totalStudents", result != null ? result.getTotalElements() : 0L);
            out.put("page", result != null ? result.getNumber() : page);
            out.put("totalPages", result != null ? result.getTotalPages() : 0);
            out.put("students", students);
            return ToolResult.ok(out);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("INVALID_UUID", "Mã lớp 'classId' không hợp lệ: " + e.getMessage(), false);
        } catch (Exception e) {
            log.error("Failed to list students in class for lecturer {}", context.userId(), e);
            return ToolResult.error("COURSE_SERVICE_ERROR", "Không thể lấy danh sách sinh viên: " + e.getMessage(), true);
        }
    }
}
