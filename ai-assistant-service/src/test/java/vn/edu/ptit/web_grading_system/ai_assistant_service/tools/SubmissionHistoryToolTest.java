package vn.edu.ptit.web_grading_system.ai_assistant_service.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SubmissionHistoryToolTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode sub(String id, String at, boolean latest, String file) throws Exception {
        return mapper.readTree("{\"id\":\"" + id + "\",\"assignmentId\":\"a\",\"createdAt\":\"" + at + "\",\"latest\":" + latest
                + ",\"zipFileName\":\"" + file + "\",\"status\":\"DONE\",\"studentCode\":\"B1\"}");
    }

    private JsonNode rows(double score, String... failed) throws Exception {
        StringBuilder steps = new StringBuilder("[{\"stepName\":\"Tạo sách\",\"passed\":true,\"skipped\":false}");
        for (String f : failed) steps.append(",{\"stepName\":\"").append(f).append("\",\"passed\":false,\"skipped\":false}");
        steps.append("]");
        return mapper.readTree("[{\"scope\":\"FULL\",\"score\":" + score + ",\"maxScore\":10.0,\"status\":\"DONE\",\"steps\":" + steps + "}]");
    }

    @Test
    void latestIsTheNewestAttemptNotTheBestOne() throws Exception {
        List<JsonNode> subs = List.of(sub("s1", "2026-12-01T00:00:00Z", false, "a.zip"),
                sub("s2", "2026-12-02T00:00:00Z", true, "b.zip"));
        Map<String, JsonNode> res = Map.of("s1", rows(10), "s2", rows(8.89, "Đăng ký người dùng"));

        JsonNode out = SubmissionHistoryTool.summarize(subs, res, true, mapper);

        assertEquals(2, out.path("summary").path("totalSubmissions").asInt());
        assertEquals(1, out.path("summary").path("fullMarksCount").asInt());
        assertEquals(10.0, out.path("summary").path("bestScore").asDouble());
        assertEquals("b.zip", out.path("summary").path("latestSubmission").path("fileName").asText());
        assertEquals(8.89, out.path("summary").path("latestSubmission").path("score").asDouble());
        assertEquals(1, out.path("summary").path("latestSubmission").path("stepsPassed").asInt());
        assertEquals(2, out.path("summary").path("latestSubmission").path("stepsTotal").asInt());
        assertEquals("b.zip", out.path("attempts").get(0).path("fileName").asText());
        assertEquals("Đăng ký người dùng", out.path("attempts").get(0).path("failedSteps").get(0).asText());
    }

    @Test
    void ungradedAttemptIsCountedButNotScored() throws Exception {
        JsonNode out = SubmissionHistoryTool.summarize(List.of(sub("s1", "2026-12-01T00:00:00Z", true, "a.zip")),
                Map.of(), false, mapper);
        assertEquals(1, out.path("summary").path("totalSubmissions").asInt());
        assertEquals(0, out.path("summary").path("gradedSubmissions").asInt());
        assertTrue(out.path("attempts").get(0).path("score").isNull());
        assertFalse(out.path("attempts").get(0).has("failedSteps"));
    }

    @Test
    void lecturerVariantFiltersToTheRequestedStudentAndRequiresIt() throws Exception {
        RestClient.Builder courseB = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer course = MockRestServiceServer.bindTo(courseB).build();
        RestClient.Builder resultB = RestClient.builder().baseUrl("http://result.local");
        MockRestServiceServer result = MockRestServiceServer.bindTo(resultB).build();
        UUID a = UUID.randomUUID();
        course.expect(requestTo("http://course.local/api/v1/assignments/" + a + "/submissions?page=0&size=100"))
                .andExpect(header("X-User-Roles", "ROLE_LECTURER"))
                .andRespond(withSuccess("{\"data\":{\"meta\":{\"pages\":1},\"result\":["
                        + "{\"id\":\"s1\",\"assignmentId\":\"" + a + "\",\"studentCode\":\"B1\",\"createdAt\":\"2026-12-01\",\"latest\":true},"
                        + "{\"id\":\"s2\",\"assignmentId\":\"" + a + "\",\"studentCode\":\"B2\",\"createdAt\":\"2026-12-02\",\"latest\":true}]}}",
                        MediaType.APPLICATION_JSON));
        result.expect(requestTo("http://result.local/api/v1/internal/results/submission/s1"))
                .andRespond(withSuccess("[{\"scope\":\"FULL\",\"score\":5,\"maxScore\":10,\"status\":\"DONE\",\"steps\":[]}]", MediaType.APPLICATION_JSON));
        SubmissionHistoryTool tool = new SubmissionHistoryTool("ROLE_LECTURER", courseB.build(), resultB.build(), mapper);
        AgentContext ctx = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"), UUID.randomUUID(), UUID.randomUUID(), "secret");

        assertFalse(tool.execute(mapper.readTree("{\"assignmentId\":\"" + a + "\"}"), ctx).isSuccess());
        ToolResult r = tool.execute(mapper.readTree("{\"assignmentId\":\"" + a + "\",\"studentCode\":\"b1\"}"), ctx);

        assertTrue(r.isSuccess(), r.getMessage());
        JsonNode data = (JsonNode) r.getData();
        assertEquals(1, data.path("summary").path("totalSubmissions").asInt());
        assertEquals(5.0, data.path("summary").path("latestSubmission").path("score").asDouble());
        course.verify();
        result.verify();
    }

    @Test
    void lecturerCanNameTheStudentAndAnUnmatchedStudentIsFlagged() throws Exception {
        JsonNode item = mapper.readTree("{\"studentCode\":\"B22DCCN001\",\"studentEmail\":\"b1@ptit.edu.vn\",\"studentName\":\"Nguyễn Văn  An\"}");
        assertTrue(SubmissionHistoryTool.matchesStudent(item, "nguyen van an"));
        assertTrue(SubmissionHistoryTool.matchesStudent(item, "Nguyễn Văn An"));
        assertTrue(SubmissionHistoryTool.matchesStudent(item, "b22dccn001"));
        assertFalse(SubmissionHistoryTool.matchesStudent(item, "Nguyen Van Anh"));
        assertFalse(SubmissionHistoryTool.matchesStudent(item, ""));

        RestClient.Builder courseB = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer course = MockRestServiceServer.bindTo(courseB).build();
        UUID a = UUID.randomUUID();
        course.expect(requestTo("http://course.local/api/v1/assignments/" + a + "/submissions?page=0&size=100"))
                .andRespond(withSuccess("{\"data\":{\"meta\":{\"pages\":1},\"result\":["
                        + "{\"id\":\"s1\",\"assignmentId\":\"" + a + "\",\"studentCode\":\"B1\",\"studentName\":\"Tran Thi B\"}]}}",
                        MediaType.APPLICATION_JSON));
        SubmissionHistoryTool tool = new SubmissionHistoryTool("ROLE_LECTURER", courseB.build(), RestClient.create("http://x"), mapper);
        AgentContext ctx = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"), UUID.randomUUID(), UUID.randomUUID(), "secret");

        ToolResult r = tool.execute(mapper.readTree("{\"assignmentId\":\"" + a + "\",\"studentCode\":\"Nguyen Van An\"}"), ctx);

        assertTrue(r.isSuccess(), r.getMessage());
        JsonNode data = (JsonNode) r.getData();
        assertEquals(0, data.path("summary").path("totalSubmissions").asInt());
        assertTrue(data.path("studentMatch").asText().contains("listClassStudents"));
        course.verify();
    }

    @Test
    void studentCannotCallLecturerVariant() throws Exception {
        SubmissionHistoryTool tool = new SubmissionHistoryTool("ROLE_LECTURER", RestClient.create("http://x"), RestClient.create("http://x"), mapper);
        AgentContext ctx = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_STUDENT"), null, null, null);
        assertEquals("FORBIDDEN", tool.execute(mapper.readTree("{\"assignmentId\":\"" + UUID.randomUUID() + "\",\"studentCode\":\"B1\"}"), ctx).getCode());
        assertEquals("getMySubmissionHistory", new SubmissionHistoryTool("ROLE_STUDENT", RestClient.create("http://x"), RestClient.create("http://x"), mapper).getName());
    }
}
