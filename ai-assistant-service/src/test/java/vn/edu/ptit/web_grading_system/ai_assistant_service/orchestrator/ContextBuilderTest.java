package vn.edu.ptit.web_grading_system.ai_assistant_service.orchestrator;

import org.junit.jupiter.api.Test;
import vn.edu.ptit.web_grading_system.ai_assistant_service.domain.task.Task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ContextBuilderTest {

    @Test
    void testBuildPromptContainsRoleAndRules() {
        ContextBuilder builder = new ContextBuilder();

        String prompt = builder.buildSystemPrompt("ROLE_STUDENT", null);
        assertTrue(prompt.contains("WGS"), "Prompt should mention WGS");
        assertTrue(prompt.contains("ROLE_STUDENT"), "Prompt should mention role");
        assertTrue(prompt.contains("đồng ý trong chat"));
        assertTrue(prompt.contains("chỉ hỏi người dùng đồng ý trong chat sau khi tool ghi trả về yêu cầu chờ xác nhận"));
        assertTrue(!prompt.contains("QUY TẮC SOẠN BÀI"));
        assertTrue(!prompt.contains("bấm xác nhận trên giao diện"));
    }

    @Test
    void testBuildPromptWithTask() {
        ContextBuilder builder = new ContextBuilder();
        Task task = Task.builder()
                .stateJson("{\"step\":\"SELECT_ASSIGNMENT\"}")
                .build();

        String prompt = builder.buildSystemPrompt("ROLE_LECTURER", task);
        assertTrue(prompt.contains("ROLE_LECTURER"));
        assertTrue(prompt.contains("SELECT_ASSIGNMENT"));
    }

    @Test
    void testTokenEstimator() {
        TokenEstimator estimator = new TokenEstimator();
        assertEquals(0, estimator.estimateTokens(""));
        assertEquals(0, estimator.estimateTokens(null));
        assertTrue(estimator.estimateTokens("Hello world") > 0);
    }

    @Test
    void formatsDynamicToolCatalogForLecturerRole() {
        vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolRegistry registry =
                org.mockito.Mockito.mock(vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolRegistry.class);
        vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool createPlan =
                org.mockito.Mockito.mock(vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool.class);
        org.mockito.Mockito.when(createPlan.getName()).thenReturn("createTestQuestion");
        org.mockito.Mockito.when(createPlan.getDescription()).thenReturn("Tạo câu kiểm tra kèm bước chấm.");
        org.mockito.Mockito.when(createPlan.getDefinition()).thenReturn(
                new vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolDefinition(
                        "createTestQuestion", "Tạo câu kiểm tra kèm bước chấm.", "1.0", "lecturer", "write", "domain",
                        vn.edu.ptit.web_grading_system.ai_assistant_service.tools.EffectType.DOMAIN_WRITE,
                        java.util.Set.of("ROLE_LECTURER"), java.time.Duration.ofSeconds(5), 1000));

        vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool listAssign =
                org.mockito.Mockito.mock(vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool.class);
        org.mockito.Mockito.when(listAssign.getName()).thenReturn("listVisibleAssignments");
        org.mockito.Mockito.when(listAssign.getDescription()).thenReturn("Liệt kê bài tập trong lớp.");
        org.mockito.Mockito.when(listAssign.getDefinition()).thenReturn(
                new vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolDefinition(
                        "listVisibleAssignments", "Liệt kê bài tập trong lớp.", "1.0", "course", "read", "course",
                        vn.edu.ptit.web_grading_system.ai_assistant_service.tools.EffectType.READ,
                        java.util.Set.of("ROLE_LECTURER"), java.time.Duration.ofSeconds(5), 1000));

        org.mockito.Mockito.when(registry.getToolsForRoles(java.util.Set.of("ROLE_LECTURER")))
                .thenReturn(java.util.List.of(createPlan, listAssign));

        ContextBuilder builder = new ContextBuilder(registry);
        String catalog = builder.formatToolCatalog(java.util.Set.of("ROLE_LECTURER"));

        assertTrue(catalog.contains("Tạo câu kiểm tra kèm bước chấm"));
        assertTrue(catalog.contains("Liệt kê bài tập trong lớp"));
        assertTrue(!catalog.contains("createTestQuestion"));
        assertTrue(!catalog.contains("listVisibleAssignments"));
        assertTrue(catalog.contains("Kiểm thử & Bước chấm"));
        assertTrue(catalog.contains("Quản lý Bài tập"));

        String prompt = builder.buildSystemPrompt("ROLE_LECTURER", null);
        assertTrue(prompt.contains("NĂNG LỰC KHẢ DỤNG CHO VAI TRÒ"));
        assertTrue(prompt.contains("Tạo câu kiểm tra kèm bước chấm"));
        assertTrue(!prompt.contains("createTestQuestion"));
        assertTrue(prompt.contains("search_tools"));
        assertTrue(prompt.contains("tự diễn đạt"));
        assertTrue(prompt.contains("không liệt kê tên công cụ"));
    }

    @Test
    void promptNamesClassesInsteadOfIdsAndKeepsQuestionsIndependent() {
        String lecturer = new ContextBuilder().buildSystemPrompt("ROLE_LECTURER", null);
        assertTrue(lecturer.contains("KHÔNG hiển thị UUID"));
        assertTrue(lecturer.contains("className, classSemester"));
        assertTrue(lecturer.contains("Mỗi câu phải tự chạy độc lập"));
        assertTrue(lecturer.contains("${bookId}"));
        assertTrue(new ContextBuilder().buildSystemPrompt("ROLE_STUDENT", null).contains("KHÔNG hiển thị UUID"));
    }

    @Test
    void handlesNullRegistryGracefully() {
        ContextBuilder builder = new ContextBuilder();
        assertEquals("", builder.formatToolCatalog(java.util.Set.of("ROLE_LECTURER")));
        String prompt = builder.buildSystemPrompt("ROLE_LECTURER", null);
        org.junit.jupiter.api.Assertions.assertNotNull(prompt);
        assertTrue(prompt.contains("ROLE_LECTURER"));
    }

    @Test
    void lecturerPromptExplainsAuthoringRulesWithoutInventingAssignmentData() {
        String prompt = new ContextBuilder().buildSystemPrompt("ROLE_LECTURER", null);
        for (String rule : java.util.List.of("PRACTICE", "GRADED", "topic", "classId", "plan", "stepOrder",
                "query_params", "db_service", "db_port", "PRIMARY_KEY", "table_name", "row_count", "COUNT(*)")) {
            assertTrue(prompt.contains(rule), rule);
        }
        assertTrue(prompt.contains("không tự bịa"));
        assertTrue(prompt.contains("đồng ý trong chat"));
        assertTrue(prompt.contains("/classes/"));
        assertTrue(prompt.contains("Không tự đặt GET / hay status 200"));
    }

    @Test
    void studentPromptDoesNotExposeLecturerAuthoringRules() {
        String prompt = new ContextBuilder().buildSystemPrompt("ROLE_STUDENT", null);
        assertTrue(prompt.contains("test case ẩn"));
        assertTrue(prompt.contains("/student/assignments"));
        assertTrue(!prompt.contains("db_service"));
        assertTrue(!prompt.contains("PRACTICE không gắn classId"));
    }

    @Test
    void systemPromptContainsSequentialWriteRule() {
        ContextBuilder builder = new ContextBuilder();
        String prompt = builder.buildSystemPrompt("ROLE_LECTURER", null);
        assertTrue(prompt.contains("mỗi lượt chỉ gọi tối đa 1 công cụ ghi")
                || prompt.contains("mỗi lượt phản hồi chỉ được gọi tối đa 1"));
    }
}
