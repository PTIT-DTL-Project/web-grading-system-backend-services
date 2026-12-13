package vn.edu.ptit.web_grading_system.ai_assistant_service.tools.common;

import org.junit.jupiter.api.Test;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.CourseServiceClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.ClassSummaryDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.client.dto.PageDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentContext;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolResult;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.lecturer.ListClassStudentsTool;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Sĩ số lớp được đếm sẵn, để trợ lý không phải tự đếm danh sách sinh viên của từng lớp. */
class ClassStudentCountTest {

    private static PageDto<Object> studentsPage(long total, List<Object> rows) {
        return PageDto.<Object>builder()
                .data(PageDto.PageData.<Object>builder()
                        .meta(PageDto.Meta.builder().page(0).pageSize(rows.size()).pages((int) total).total(total).build())
                        .result(rows).build())
                .build();
    }

    private static AgentContext lecturer() {
        return new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"), UUID.randomUUID(), UUID.randomUUID(), "secret");
    }

    @Test
    void lecturerClassListCarriesStudentCountOfEachClass() {
        CourseServiceClient client = mock(CourseServiceClient.class);
        ClassSummaryDto a = ClassSummaryDto.builder().id(UUID.randomUUID()).name("Test").build();
        ClassSummaryDto b = ClassSummaryDto.builder().id(UUID.randomUUID()).name("Test 4").build();
        when(client.listLecturerClasses(anyString(), eq("ROLE_LECTURER"), isNull(), eq(0), eq(20), anyString()))
                .thenReturn(new PageDto<>(List.of(a, b), 1, 2, 20, 0));
        when(client.listClassStudents(eq(a.getId()), anyString(), eq("ROLE_LECTURER"), eq(0), eq(1), anyString()))
                .thenReturn(studentsPage(6, List.of(Map.of("studentCode", "B22DCCN001"))));
        when(client.listClassStudents(eq(b.getId()), anyString(), eq("ROLE_LECTURER"), eq(0), eq(1), anyString()))
                .thenThrow(new RuntimeException("timeout"));

        ToolResult result = new ListMyClassesTool(client).execute(null, lecturer());

        assertTrue(result.isSuccess());
        List<?> items = (List<?>) ((Map<?, ?>) result.getData()).get("items");
        assertEquals(6L, ((Map<?, ?>) items.get(0)).get("studentCount"));
        assertEquals("Test", ((Map<?, ?>) items.get(0)).get("name"));
        // Lỗi ở một lớp không làm hỏng cả danh sách; lớp đó chỉ thiếu sĩ số.
        assertFalse(((Map<?, ?>) items.get(1)).containsKey("studentCount"));
        assertEquals("Test 4", ((Map<?, ?>) items.get(1)).get("name"));
    }

    @Test
    void studentClassListDoesNotLookUpRosters() {
        CourseServiceClient client = mock(CourseServiceClient.class);
        ClassSummaryDto a = ClassSummaryDto.builder().id(UUID.randomUUID()).name("Test").build();
        when(client.listStudentClasses(any(), any(), isNull(), anyInt(), anyInt(), any()))
                .thenReturn(new PageDto<>(List.of(a), 1, 1, 20, 0));
        AgentContext student = new AgentContext(UUID.randomUUID(), "sv@ptit.edu.vn", Set.of("ROLE_STUDENT"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");

        ToolResult result = new ListMyClassesTool(client).execute(null, student);

        assertTrue(result.isSuccess());
        verify(client, never()).listClassStudents(any(), any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void classStudentsResultCarriesClassIdAndTotal() {
        CourseServiceClient client = mock(CourseServiceClient.class);
        UUID classId = UUID.randomUUID();
        when(client.listClassStudents(eq(classId), anyString(), eq("ROLE_LECTURER"), eq(0), eq(50), anyString()))
                .thenReturn(studentsPage(5, List.of(Map.of("studentCode", "B22DCCN001"), Map.of("studentCode", "B22DCCN002"))));

        ToolResult result = new ListClassStudentsTool(client).execute(
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("classId", classId.toString()),
                lecturer());

        assertTrue(result.isSuccess());
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertEquals(classId.toString(), data.get("classId"));
        assertEquals(5L, data.get("totalStudents"));
        assertEquals(2, ((List<?>) data.get("students")).size());
    }
}
