package vn.edu.ptit.web_grading_system.ai_assistant_service.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.DomainApiTool;
import java.time.Duration;

@Configuration
public class DomainToolConfiguration {
    private static final String L = "ROLE_LECTURER", S = "ROLE_STUDENT";
    private static final String[] NONE = {};
    private final RestClient course, submission, resultService;
    private final ObjectMapper mapper;

    public DomainToolConfiguration(@Value("${feign.course-service.url}") String courseUrl,
                                   @Value("${feign.submission-service.url:http://localhost:8082}") String submissionUrl,
                                   @Value("${feign.result-service.url:http://localhost:8084}") String resultServiceUrl,
                                   ObjectMapper mapper) {
        var transport = new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        transport.setReadTimeout(Duration.ofSeconds(10));
        this.course = RestClient.builder().baseUrl(courseUrl).requestFactory(transport).build();
        this.submission = RestClient.builder().baseUrl(submissionUrl).requestFactory(transport).build();
        this.resultService = RestClient.builder().baseUrl(resultServiceUrl).requestFactory(transport).build();
        this.mapper = mapper;
    }

    private AgentTool t(String name, String description, String role, String method, String path,
                        String[] ids, String[] query, boolean body, RestClient client) {
        return new DomainApiTool(name, description, role, method, path, ids, query, body, null, client, mapper);
    }
    private AgentTool plan(String name, String description, String role, String method, String path,
                           String[] ids, boolean body) {
        return t(name, description, role, method, path, ids, NONE, body, course);
    }

    @Bean AgentTool listTestPlans() { return plan("listTestPlans", "Liệt kê câu kiểm tra và bước chấm của bài tập mình quản lý.", L, "GET", "/api/v1/assignments/{assignmentId}/plans", new String[]{"assignmentId"}, false); }
    @Bean AgentTool getTestPlan() { return new DomainApiTool("getTestPlan", "Xem một câu kiểm tra thuộc bài tập mình quản lý.", L, "GET", "/api/v1/assignments/{assignmentId}/plans", new String[]{"assignmentId", "planId"}, NONE, false, "planId", course, mapper); }
    @Bean AgentTool listTestSteps() { return plan("listTestSteps", "Liệt kê bước chấm của một câu kiểm tra.", L, "GET", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps", new String[]{"assignmentId", "planId"}, false); }
    @Bean AgentTool createTestPlan() { return plan("createTestPlan", "Tạo một câu kiểm tra (plan) trong bài tập: name, sequenceOrder là thứ tự câu, weight là trọng số; cần duyệt.", L, "POST", "/api/v1/assignments/{assignmentId}/plans", new String[]{"assignmentId"}, true); }
    @Bean AgentTool createTestQuestion() { return plan("createTestQuestion", "Tạo một câu kiểm tra (plan) và các bước chấm (steps theo stepOrder) trong một transaction; payload gồm plan và steps; cần duyệt.", L, "POST", "/api/v1/assignments/{assignmentId}/plans/with-steps", new String[]{"assignmentId"}, true); }
    @Bean AgentTool createTestQuestions() { return plan("createTestQuestions", "Tạo NHIỀU câu kiểm tra kèm bước chấm cho CÙNG một bài tập trong một lần duyệt; payload.questions là mảng {plan, steps}, tối đa 10 câu. Tất cả được lưu cùng nhau: một câu lỗi thì không câu nào được tạo; cần duyệt.", L, "POST", "/api/v1/assignments/{assignmentId}/plans/batch-with-steps", new String[]{"assignmentId"}, true); }
    @Bean AgentTool updateTestPlan() { return plan("updateTestPlan", "Sửa câu kiểm tra; payload phải có name; cần duyệt.", L, "PUT", "/api/v1/assignments/{assignmentId}/plans/{planId}", new String[]{"assignmentId", "planId"}, true); }
    @Bean AgentTool deleteTestPlan() { return plan("deleteTestPlan", "Xóa câu kiểm tra cùng các bước chấm; cần duyệt.", L, "DELETE", "/api/v1/assignments/{assignmentId}/plans/{planId}", new String[]{"assignmentId", "planId"}, false); }
    @Bean AgentTool createTestStep() { return plan("createTestStep", "Tạo bước chấm trong câu kiểm tra với stepOrder, name, stepType, config và weight; cấu hình HTTP/DB phải theo schema; cần duyệt.", L, "POST", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps", new String[]{"assignmentId", "planId"}, true); }
    @Bean AgentTool createTestSteps() { return plan("createTestSteps", "Tạo nhiều bước chấm (steps) cho một câu kiểm tra đã có bằng cách gọi tuần tự từng bước; payload gồm mảng các bước (steps); cần duyệt. Nếu bước sau lỗi, các bước trước đã tạo vẫn được lưu (best-effort, không rollback).", L, "POST", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps", new String[]{"assignmentId", "planId"}, true); }
    @Bean AgentTool updateTestStep() { return plan("updateTestStep", "Sửa bước chấm; payload phải có name; cần duyệt.", L, "PUT", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps/{stepId}", new String[]{"assignmentId", "planId", "stepId"}, true); }
    @Bean AgentTool deleteTestStep() { return plan("deleteTestStep", "Xóa bước chấm; cần duyệt.", L, "DELETE", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps/{stepId}", new String[]{"assignmentId", "planId", "stepId"}, false); }
    @Bean AgentTool getTestStepCapabilities() { return t("getTestStepCapabilities", "Lấy danh sách loại bước chấm và schema/capabilities từ course-service (single source of truth).", L, "GET", "/api/v1/internal/test-plans/capabilities", NONE, NONE, false, course); }
    @Bean AgentTool getStepConfigSchema() { return t("getStepConfigSchema", "Lấy JSON Schema cấu hình step theo loại (HTTP_REQUEST/DB_QUERY/DB_SCHEMA_CHECK/DB_MIGRATION).", L, "GET", "/api/v1/internal/assignments/{assignmentId}/config-schema", new String[]{"assignmentId"}, new String[]{"type"}, false, course); }

    @Bean AgentTool getAssignmentResults() { return t("getAssignmentResults", "Xem điểm được tính của từng sinh viên cho một bài tập (lần nộp tốt nhất của mỗi câu), có thể lọc studentCode và includeSteps. KHÔNG phải điểm lần nộp gần nhất: để xem từng lần nộp hoặc lần gần nhất của một sinh viên, dùng getStudentSubmissionHistory.", L, "GET", "/api/v1/assignments/{assignmentId}/results", new String[]{"assignmentId"}, new String[]{"studentCode", "includeSteps", "page", "size"}, false, course); }
    @Bean AgentTool getClassTranscript() { return plan("getClassTranscript", "Xem bảng điểm lớp mình quản lý.", L, "GET", "/api/v1/classes/{classId}/transcript", new String[]{"classId"}, false); }
    @Bean AgentTool getStudentScores() { return plan("getStudentScores", "Xem điểm một sinh viên trong lớp mình quản lý.", L, "GET", "/api/v1/classes/{classId}/students/{studentCode}/scores", new String[]{"classId", "studentCode"}, false); }
    @Bean AgentTool getScoreComponents() { return plan("getScoreComponents", "Xem thành phần điểm của lớp mình quản lý.", L, "GET", "/api/v1/classes/{classId}/score-components", new String[]{"classId"}, false); }
    @Bean AgentTool updateAssignment() { return plan("updateAssignment", "Sửa bài tập: tên, mô tả, chủ đề, thời gian khởi động, thời gian chạy tối đa (mili giây), giới hạn bộ nhớ (MB), CPU. payload chỉ cần các trường muốn đổi, các trường khác giữ nguyên; cần duyệt.", L, "PUT", "/api/v1/assignments/{assignmentId}", new String[]{"assignmentId"}, true); }
    @Bean AgentTool publishAssignment() { return plan("publishAssignment", "Xuất bản bài tập; cần duyệt.", L, "POST", "/api/v1/assignments/{assignmentId}/publish", new String[]{"assignmentId"}, false); }
    @Bean AgentTool archiveClass() { return plan("archiveClass", "Lưu trữ lớp mình quản lý; cần duyệt.", L, "PUT", "/api/v1/classes/{classId}/archive", new String[]{"classId"}, false); }
    @Bean AgentTool setScoreComponents() { return plan("setScoreComponents", "Thay toàn bộ thành phần điểm bằng payload là mảng {type, weight}; cần duyệt.", L, "PUT", "/api/v1/classes/{classId}/score-components", new String[]{"classId"}, true); }
    @Bean AgentTool setStudentScores() { return plan("setStudentScores", "Cập nhật điểm bằng payload là mảng {componentType, score}; cần duyệt.", L, "PUT", "/api/v1/classes/{classId}/students/{studentCode}/scores", new String[]{"classId", "studentCode"}, true); }

    @Bean AgentTool getMySubmissionHistory() { return new vn.edu.ptit.web_grading_system.ai_assistant_service.tools.SubmissionHistoryTool(S, submission, resultService, mapper); }
    @Bean AgentTool getStudentSubmissionHistory() { return new vn.edu.ptit.web_grading_system.ai_assistant_service.tools.SubmissionHistoryTool(L, course, resultService, mapper); }

    @Bean AgentTool listMyAssignments() { return t("listMyAssignments", "Liệt kê bài tập của chính mình (đã được giao hoặc bài luyện tập). Có thể lọc theo classId, topic, search.", S, "GET", "/api/v1/student/assignments", NONE, new String[]{"classId", "purpose", "topic", "search", "page", "size"}, false, course); }
    @Bean AgentTool getMyAssignment() { return plan("getMyAssignment", "Xem chi tiết một bài tập của mình.", S, "GET", "/api/v1/student/assignments/{assignmentId}", new String[]{"assignmentId"}, false); }
    @Bean AgentTool getMyAssignmentResults() { return t("getMyAssignmentResults", "Xem điểm cả bài của mình cho một bài tập (bao gồm các câu chưa nộp tính 0).", S, "GET", "/api/v1/results/student/assignment/{assignmentId}", new String[]{"assignmentId"}, NONE, false, resultService); }
    @Bean AgentTool listMySubmissions() { return t("listMySubmissions", "Liệt kê các bài nộp của chính mình, mới nhất trước. Lọc theo bài tập bằng assignmentId (UUID, lấy từ listMyAssignments). search chỉ khớp TÊN FILE ZIP, không khớp tên bài tập; danh sách rỗng khi search theo tên bài không có nghĩa là chưa nộp. Danh sách này không có điểm: để đếm, liệt kê hoặc so sánh điểm nhiều lần nộp, dùng getMySubmissionHistory.", S, "GET", "/api/v1/submissions", NONE, new String[]{"assignmentId", "page", "size", "search"}, false, submission); }
    @Bean AgentTool getMySubmissionResults() { return t("getMySubmissionResults", "Xem kết quả chi tiết của một bài nộp.", S, "GET", "/api/v1/results/{submissionId}", new String[]{"submissionId"}, NONE, false, resultService); }
    @Bean AgentTool listMyTestPlans() { return plan("listMyTestPlans", "Xem các câu kiểm tra công khai của bài tập được giao, không gồm đáp án ẩn.", S, "GET", "/api/v1/student/assignments/{assignmentId}/plans", new String[]{"assignmentId"}, false); }
    @Bean AgentTool getMyClassScores() { return plan("getMyClassScores", "Xem điểm của mình trong một lớp đã tham gia.", S, "GET", "/api/v1/student/classes/{classId}/my-scores", new String[]{"classId"}, false); }
    @Bean AgentTool getMyClass() { return plan("getMyClass", "Xem chi tiết một lớp mình đã tham gia.", S, "GET", "/api/v1/student/classes/{classId}", new String[]{"classId"}, false); }
    @Bean AgentTool getClassRoster() { return t("getClassRoster", "Xem danh sách sinh viên của lớp mình đã tham gia.", S, "GET", "/api/v1/student/classes/{classId}/students", new String[]{"classId"}, new String[]{"page", "size"}, false, course); }
}
