package vn.edu.ptit.web_grading_system.ai_assistant_service.orchestrator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnsupportedRequestNoteTest {

    @Test
    void warnsWhenAssignmentRequestAsksForDeadline() {
        String note = AgentRuntime.unsupportedRequestNote("createAssignment",
                "Tạo bài tập 'A' cho lớp Test, hạn nộp 7 ngày nữa.");
        assertTrue(note.contains("chưa hỗ trợ đặt hạn nộp"));
        assertTrue(AgentRuntime.unsupportedRequestNote("updateAssignment", "đổi Deadline sang thứ Sáu").contains("hạn nộp"));
    }

    @Test
    void silentWhenNotAskedOrOtherTool() {
        assertEquals("", AgentRuntime.unsupportedRequestNote("createAssignment", "Tạo bài tập 'A' cho lớp Test"));
        assertEquals("", AgentRuntime.unsupportedRequestNote("createTestPlan", "hạn nộp 7 ngày"));
        assertEquals("", AgentRuntime.unsupportedRequestNote("createAssignment", null));
    }
}
