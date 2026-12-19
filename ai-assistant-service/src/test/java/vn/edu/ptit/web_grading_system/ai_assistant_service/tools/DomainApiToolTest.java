package vn.edu.ptit.web_grading_system.ai_assistant_service.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DomainApiToolTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final DomainApiTool createQuestion = new DomainApiTool(
            "createTestQuestion", "Tạo câu kiểm tra", "ROLE_LECTURER", "POST",
            "/api/v1/assignments/{assignmentId}/plans/with-steps",
            new String[]{"assignmentId"}, new String[]{}, true, null,
            RestClient.create("http://localhost:1"), mapper);

    private final DomainApiTool createStep = new DomainApiTool(
            "createTestStep", "Tạo bước chấm", "ROLE_LECTURER", "POST",
            "/api/v1/assignments/{assignmentId}/plans/{planId}/steps",
            new String[]{"assignmentId", "planId"}, new String[]{}, true, null,
            RestClient.create("http://localhost:1"), mapper);

    private final DomainApiTool createSteps = new DomainApiTool(
            "createTestSteps", "Tạo nhiều bước chấm", "ROLE_LECTURER", "POST",
            "/api/v1/assignments/{assignmentId}/plans/{planId}/steps",
            new String[]{"assignmentId", "planId"}, new String[]{}, true, null,
            RestClient.create("http://localhost:1"), mapper);

    private ToolResult validateStepThrough(DomainApiTool tool, String stepJson) throws Exception {
        String ids = "\"assignmentId\":\"" + UUID.randomUUID() + "\"";
        String json = (tool == createQuestion)
                ? "{" + ids + ",\"payload\":{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":1},\"steps\":[" + stepJson + "]}}"
                : (tool == createSteps
                        ? "{" + ids + ",\"planId\":\"" + UUID.randomUUID() + "\",\"payload\":{\"steps\":[" + stepJson + "]}}"
                        : "{" + ids + ",\"planId\":\"" + UUID.randomUUID() + "\",\"payload\":" + stepJson + "}");
        return tool.validateArguments(mapper.readTree(json));
    }

    @Test
    void stepSchemaDescribesHttpAndDbFeaturesForBothCreationRoutes() throws Exception {
        for (DomainApiTool tool : java.util.List.of(createQuestion, createStep, createSteps)) {
            var schema = mapper.readTree(tool.getToolDefinition().inputSchema());
            var payload = schema.path("properties").path("payload");
            var step = (tool == createQuestion || tool == createSteps)
                    ? payload.path("properties").path("steps").path("items") : payload;
            var config = step.path("properties").path("config");
            for (String key : java.util.List.of("method", "path", "assertions", "extract", "data",
                    "auto_inject_headers", "connection", "checks", "query", "statements")) {
                assertTrue(config.path("properties").has(key), key);
            }
            assertTrue(config.toString().contains("any_of"));
        }
    }

    /**
     * `required` belongs to the step, never to its config: course-service
     * PlanCorpusTest rejects config.required, and advertising it in the schema made the
     * model emit it. The step-level flag must stay but explain its cascade semantics.
     * Review: 2026-11-12, lecturer report that the agent read it as "question mandatory".
     */
    @Test
    void stepSchemaKeepsRequiredAtStepLevelOnly() throws Exception {
        for (DomainApiTool tool : java.util.List.of(createQuestion, createStep, createSteps)) {
            var schema = mapper.readTree(tool.getToolDefinition().inputSchema());
            var payload = schema.path("properties").path("payload");
            var step = (tool == createQuestion || tool == createSteps)
                    ? payload.path("properties").path("steps").path("items") : payload;
            assertFalse(step.path("properties").path("config").path("properties").has("required"),
                    tool.getName() + " still advertises config.required");
            String description = step.path("properties").path("required").path("description").asText();
            assertTrue(description.contains("SKIPPED"), tool.getName() + ": " + description);
            assertTrue(description.contains("KHÔNG"), tool.getName() + ": " + description);
        }
    }

    @Test
    void bothCreationRoutesRejectInvalidHttpAndDbConfig() throws Exception {
        String[] invalid = {
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"TELEPORT\",\"path\":\"/books\"}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"books\"}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/books\",\"expected_status\":600}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/books\",\"assertions\":[{\"kind\":\"any_of\",\"assertions\":[]}]}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"POST\",\"path\":\"/books\",\"data\":[" + "{} ,".repeat(10) + "{}]}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"DB_SCHEMA_CHECK\",\"config\":{\"checks\":[{\"kind\":\"PRIMARY_KEY\",\"column\":\"id\"}]}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"DB_QUERY\",\"config\":{\"query\":\"SELECT COUNT(*) FROM books\",\"expected\":{\"row_count\":0}}}",
                "{\"stepOrder\":1,\"name\":\"bad\",\"stepType\":\"DB_MIGRATION\",\"config\":{\"statements\":[]}}"
        };
        for (DomainApiTool tool : java.util.List.of(createQuestion, createStep)) {
            for (String step : invalid) {
                ToolResult result = validateStepThrough(tool, step);
                assertNotNull(result, tool.getName() + " accepted " + step);
                assertEquals("INVALID_ARGUMENTS", result.getCode());
            }
        }
    }

    @Test
    void bothCreationRoutesAcceptAdvancedHttpAndValidDbStep() throws Exception {
        String http = "{\"stepOrder\":1,\"name\":\"create\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"POST\",\"path\":\"/books\",\"data\":[{\"title\":\"A\"}],\"auto_inject_headers\":{\"Authorization\":\"Bearer ${token}\"},\"extract\":[{\"name\":\"id\",\"from\":\"response_body\",\"expression\":\"$.id\"}],\"assertions\":[{\"kind\":\"any_of\",\"assertions\":[{\"kind\":\"status\",\"equals\":201}]}]}}";
        String db = "{\"stepOrder\":2,\"name\":\"schema\",\"stepType\":\"DB_SCHEMA_CHECK\",\"config\":{\"connection\":{\"db_type\":\"postgres\",\"db_service\":\"db\",\"db_port\":5432},\"checks\":[{\"kind\":\"PRIMARY_KEY\",\"table_name\":\"books\",\"column\":\"id\"}]}}";
        for (DomainApiTool tool : java.util.List.of(createQuestion, createStep)) {
            assertNull(validateStepThrough(tool, http), tool.getName());
            assertNull(validateStepThrough(tool, db), tool.getName());
        }
    }

    @Test
    void questionRequiresPlanAndNonEmptyStepsBeforeRequest() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String payload : java.util.List.of(
                "{\"steps\":[{\"stepOrder\":1,\"name\":\"health\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/health\"}}]}",
                "{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":1},\"steps\":[]}")) {
            ToolResult result = createQuestion.validateArguments(mapper.readTree(
                    "{\"assignmentId\":\"" + id + "\",\"payload\":" + payload + "}"));
            assertNotNull(result);
            assertEquals("INVALID_ARGUMENTS", result.getCode());
        }
    }

    @Test
    void bothCreationRoutesRejectMissingStepIdentityOrBodyExpectation() throws Exception {
        String[] invalid = {
                "{\"name\":\"health\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/health\"}}",
                "{\"stepOrder\":1,\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/health\"}}",
                "{\"stepOrder\":1,\"name\":\"body\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/books\",\"assertions\":[{\"kind\":\"body_equals\"}]}}",
                "{\"stepOrder\":1,\"name\":\"shape\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/books\",\"assertions\":[{\"kind\":\"body_structure\"}]}}"
        };
        for (DomainApiTool tool : java.util.List.of(createQuestion, createStep)) {
            for (String step : invalid) {
                ToolResult result = validateStepThrough(tool, step);
                assertNotNull(result, tool.getName() + " accepted " + step);
                assertEquals("INVALID_ARGUMENTS", result.getCode());
            }
        }
    }

    @Test
    void studentCannotInvokeLecturerWriteOrSeeItInRoleFilteredRegistry() throws Exception {
        var student = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_STUDENT"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");
        var args = mapper.readTree("{\"assignmentId\":\"" + UUID.randomUUID() + "\",\"payload\":{}}");
        assertEquals("FORBIDDEN", createQuestion.execute(args, student).getCode());
        assertTrue(new ToolRegistry(java.util.List.of(createQuestion), mapper)
                .getToolsForRoles(student.roles()).isEmpty());
    }

    @Test
    void questionSchemaRequiresPlanAndStepsAndDirectCallbackCannotWrite() throws Exception {
        var schema = mapper.readTree(createQuestion.getToolDefinition().inputSchema());
        assertTrue(schema.path("properties").path("payload").path("required").toString().contains("steps"));
        String configDescription = schema.path("properties").path("payload").path("properties")
                .path("steps").path("items").path("properties").path("config")
                .path("description").asText();
        assertTrue(configDescription.contains("path"));
        assertTrue(configDescription.contains("query"));
        assertEquals("APPROVAL_REQUIRED", mapper.readTree(createQuestion.call("{}"))
                .path("code").asText());
        assertEquals("INVALID_ARGUMENTS", createQuestion.validateArguments(mapper.readTree("{}"))
                .getCode());
    }

    @Test
    void invalidStepConfigIsRejectedBeforeAskingForConsent() throws Exception {
        var args = mapper.readTree("{\"assignmentId\":\"" + UUID.randomUUID()
                + "\",\"payload\":{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":1},"
                + "\"steps\":[{\"name\":\"HTTP\",\"stepType\":\"HTTP_REQUEST\",\"stepOrder\":1,"
                + "\"config\":{\"method\":\"POST\",\"url\":\"/api/books\"}}]}}");

        ToolResult result = createQuestion.validateArguments(args);

        assertNotNull(result);
        assertEquals("INVALID_ARGUMENTS", result.getCode());
        assertTrue(result.getMessage().contains("path"));
    }

    @Test
    void studentPlanReadUsesScopedPublicRouteAndCallerHeaders() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        UUID studentId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        server.expect(requestTo("http://course.local/api/v1/student/assignments/" + assignmentId + "/plans"))
                .andExpect(method(org.springframework.http.HttpMethod.GET))
                .andExpect(header("X-User-Id", studentId.toString()))
                .andExpect(header("X-User-Roles", "ROLE_STUDENT"))
                .andRespond(withSuccess("[{\"id\":\"" + UUID.randomUUID() + "\",\"name\":\"Q1\"}]", MediaType.APPLICATION_JSON));
        DomainApiTool tool = new DomainApiTool("listMyTestPlans", "", "ROLE_STUDENT", "GET",
                "/api/v1/student/assignments/{assignmentId}/plans", new String[]{"assignmentId"},
                new String[]{}, false, null, builder.build(), mapper);
        var context = new AgentContext(studentId, "student@ptit.edu.vn", Set.of("ROLE_STUDENT"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");

        ToolResult result = tool.execute(mapper.readTree("{\"assignmentId\":\"" + assignmentId + "\"}"), context);

        assertTrue(result.isSuccess(), result.getMessage());
        server.verify();
    }

    @Test
    void writeRejectionPreservesSafeValidationMessageFromCourseService() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        UUID assignmentId = UUID.randomUUID();
        server.expect(requestTo("http://course.local/api/v1/internal/test-plans/validate"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andRespond(withSuccess("{\"valid\":true,\"errors\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId + "/plans/with-steps"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":400,\"message\":\"HTTP_REQUEST: missing or empty 'path'\"}"));
        DomainApiTool tool = new DomainApiTool("createTestQuestion", "Tạo câu kiểm tra", "ROLE_LECTURER",
                "POST", "/api/v1/assignments/{assignmentId}/plans/with-steps",
                new String[]{"assignmentId"}, new String[]{}, true, null, builder.build(), mapper);
        AgentContext context = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");

        ToolResult result = tool.execute(mapper.readTree("{\"assignmentId\":\"" + assignmentId
                + "\",\"payload\":{\"plan\":{\"name\":\"Q1\",\"sequenceOrder\":1},\"steps\":[{\"stepOrder\":1,\"name\":\"health\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/health\"}}]}}"), context);

        assertEquals("DOMAIN_REJECTED", result.getCode());
        assertTrue(result.getMessage().contains("HTTP_REQUEST: missing or empty 'path'"));
        server.verify();
    }

    @Test
    void createTestStepsExecutesMultipleCallsInLoop() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        UUID assignmentId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        server.expect(requestTo("http://course.local/api/v1/internal/test-plans/validate"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andRespond(withSuccess("{\"valid\":true,\"errors\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId + "/plans/" + planId + "/steps"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":\"" + UUID.randomUUID() + "\",\"stepOrder\":1,\"name\":\"S1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId + "/plans/" + planId + "/steps"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":\"" + UUID.randomUUID() + "\",\"stepOrder\":2,\"name\":\"S2\"}", MediaType.APPLICATION_JSON));

        DomainApiTool tool = new DomainApiTool("createTestSteps", "Tạo nhiều bước chấm", "ROLE_LECTURER",
                "POST", "/api/v1/assignments/{assignmentId}/plans/{planId}/steps",
                new String[]{"assignmentId", "planId"}, new String[]{}, true, null, builder.build(), mapper);
        AgentContext context = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");

        String payloadJson = "{\"assignmentId\":\"" + assignmentId + "\",\"planId\":\"" + planId + "\",\"payload\":{\"steps\":["
                + "{\"stepOrder\":1,\"name\":\"S1\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"/s1\"}},"
                + "{\"stepOrder\":2,\"name\":\"S2\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"POST\",\"path\":\"/s2\"}}"
                + "]}}";
        ToolResult result = tool.execute(mapper.readTree(payloadJson), context);

        assertTrue(result.isSuccess());
        assertTrue(result.getData() instanceof com.fasterxml.jackson.databind.node.ArrayNode);
        assertEquals(2, ((com.fasterxml.jackson.databind.node.ArrayNode) result.getData()).size());
        server.verify();
    }

    private static String question(String name, int order, String steps) {
        return "{\"plan\":{\"name\":\"" + name + "\",\"sequenceOrder\":" + order + ",\"weight\":2},\"steps\":[" + steps + "]}";
    }

    private static String httpStep(int order, String path) {
        return "{\"stepOrder\":" + order + ",\"name\":\"Gọi " + path + "\",\"stepType\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\",\"path\":\"" + path + "\",\"expected_status\":200}}";
    }

    private DomainApiTool questionsTool(RestClient client) {
        return new DomainApiTool("createTestQuestions", "Tạo nhiều câu", "ROLE_LECTURER", "POST",
                "/api/v1/assignments/{assignmentId}/plans/batch-with-steps",
                new String[]{"assignmentId"}, new String[]{}, true, null, client, mapper);
    }

    private com.fasterxml.jackson.databind.JsonNode questionsArgs(UUID assignmentId, String... questions) throws Exception {
        return mapper.readTree("{\"assignmentId\":\"" + assignmentId + "\",\"payload\":{\"questions\":["
                + String.join(",", questions) + "]}}");
    }

    @Test
    void createTestQuestionsValidatesEachQuestionThenWritesAllInOneCall() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        UUID assignmentId = UUID.randomUUID();
        for (String name : java.util.List.of("Q1", "Q2")) {
            server.expect(requestTo("http://course.local/api/v1/internal/test-plans/validate"))
                    .andExpect(jsonPath("$.plan.name").value(name))
                    .andRespond(withSuccess("{\"valid\":true,\"errors\":[]}", MediaType.APPLICATION_JSON));
        }
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId + "/plans/batch-with-steps"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(jsonPath("$.questions.length()").value(2))
                .andRespond(withSuccess("{\"data\":[{\"name\":\"Q1\"},{\"name\":\"Q2\"}]}", MediaType.APPLICATION_JSON));
        AgentContext context = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"),
                UUID.randomUUID(), UUID.randomUUID(), "secret");

        ToolResult result = questionsTool(builder.build()).execute(questionsArgs(assignmentId,
                question("Q1", 1, httpStep(1, "/a")), question("Q2", 2, httpStep(1, "/b"))), context);

        assertTrue(result.isSuccess(), result.getMessage());
        assertEquals(2, ((com.fasterxml.jackson.databind.JsonNode) result.getData()).size());
        server.verify();
    }

    @Test
    void createTestQuestionsRejectsBadBatchBeforeApprovalAndSaysWhere() throws Exception {
        DomainApiTool tool = questionsTool(RestClient.create("http://localhost:1"));
        UUID id = UUID.randomUUID();
        String ok = question("Q1", 1, httpStep(1, "/a"));
        assertNull(tool.validateArguments(questionsArgs(id, ok, question("Q2", 2, httpStep(1, "/b")))));
        assertEquals("INVALID_ARGUMENTS", tool.validateArguments(questionsArgs(id)).getCode());
        assertEquals("INVALID_ARGUMENTS", tool.validateArguments(questionsArgs(id,
                java.util.stream.IntStream.range(0, 11).mapToObj(i -> question("Q", i, httpStep(1, "/a")))
                        .toArray(String[]::new))).getCode());
        for (String bad : java.util.List.of(question("Q2", 1, httpStep(1, "/b")), question("Q2", 2, ""),
                question("Q2", 2, httpStep(1, "b")), question("Q2", 2, httpStep(1, "/b") + "," + httpStep(1, "/c")))) {
            ToolResult invalid = tool.validateArguments(questionsArgs(id, ok, bad));
            assertNotNull(invalid, bad);
            assertTrue(invalid.getMessage().contains("payload.questions[1]"), invalid.getMessage());
        }
    }

    @Test
    void createTestQuestionsPreviewShowsEveryQuestionAndStep() throws Exception {
        String preview = questionsTool(RestClient.create("http://localhost:1")).summarize(questionsArgs(UUID.randomUUID(),
                question("Thêm sách", 3, httpStep(1, "/books")),
                question("Xóa sách", 4, httpStep(1, "/books/1") + "," + httpStep(2, "/books/2"))));
        for (String part : java.util.List.of("2 câu kiểm tra", "Câu 3: Thêm sách", "Câu 4: Xóa sách", "Trọng số 2, 2 bước",
                "GET /books |", "GET /books/1", "GET /books/2", "đồng ý tạo cả **2 câu**")) {
            assertTrue(preview.contains(part), part + "\n" + preview);
        }
        assertFalse(preview.contains("gõ **tiếp**"));
    }

    @Test
    void updateAssignmentSendsOnlyChangesAndKeepsCurrentTitleAndTopic() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        UUID assignmentId = UUID.randomUUID();
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId))
                .andExpect(method(org.springframework.http.HttpMethod.GET))
                .andRespond(withSuccess("{\"data\":{\"title\":\"Bài cũ\",\"topic\":\"REST API\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://course.local/api/v1/assignments/" + assignmentId))
                .andExpect(method(org.springframework.http.HttpMethod.PUT))
                .andExpect(jsonPath("$.title").value("Bài cũ"))
                .andExpect(jsonPath("$.topic").value("REST API"))
                .andExpect(jsonPath("$.maxMemoryMb").value(512))
                .andRespond(withSuccess("{\"data\":{\"id\":\"" + assignmentId + "\"}}", MediaType.APPLICATION_JSON));
        DomainApiTool tool = new DomainApiTool("updateAssignment", "Sửa bài tập", "ROLE_LECTURER", "PUT",
                "/api/v1/assignments/{assignmentId}", new String[]{"assignmentId"}, new String[]{}, true, null, builder.build(), mapper);
        AgentContext context = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"), UUID.randomUUID(), UUID.randomUUID(), "secret");

        var schema = mapper.readTree(tool.getToolDefinition().inputSchema()).path("properties").path("payload");
        assertFalse(schema.has("required"));
        for (String k : java.util.List.of("topic", "executionTimeoutMs", "maxMemoryMb")) assertTrue(schema.path("properties").has(k), k);
        assertEquals("INVALID_ARGUMENTS", tool.validateArguments(mapper.readTree("{\"assignmentId\":\"" + assignmentId + "\",\"payload\":{}}")).getCode());

        ToolResult result = tool.execute(mapper.readTree("{\"assignmentId\":\"" + assignmentId + "\",\"payload\":{\"maxMemoryMb\":512}}"), context);
        assertTrue(result.isSuccess(), result.getMessage());
        server.verify();
    }

    private DomainApiTool scoreComponentsTool(RestClient client) {
        return new DomainApiTool("setScoreComponents", "Thay toàn bộ thành phần điểm", "ROLE_LECTURER", "PUT",
                "/api/v1/classes/{classId}/score-components", new String[]{"classId"}, new String[]{}, true, null,
                client, mapper);
    }

    private com.fasterxml.jackson.databind.JsonNode scoreComponents(String payload) throws Exception {
        return mapper.readTree("{\"classId\":\"3fb08dbb-c203-40e5-a67f-ada553962db0\",\"payload\":" + payload + "}");
    }

    private static String component(String type, String weight) {
        return "{\"type\":\"" + type + "\",\"weight\":" + weight + "}";
    }

    @Test
    void scoreComponentSchemaStatesWeightUnitAndTypes() throws Exception {
        var item = mapper.readTree(scoreComponentsTool(RestClient.create("http://localhost:1"))
                .getToolDefinition().inputSchema()).path("properties").path("payload").path("items").path("properties");
        assertEquals(0.001, item.path("weight").path("minimum").asDouble());
        assertEquals(1.0, item.path("weight").path("maximum").asDouble());
        assertTrue(item.path("weight").path("description").asText().contains("10% = 0.1"));
        assertEquals(4, item.path("type").path("enum").size());
    }

    @Test
    void scoreComponentsAreCheckedBeforeAskingForConsent() throws Exception {
        DomainApiTool tool = scoreComponentsTool(RestClient.create("http://localhost:1"));
        java.util.Map<String, String> invalid = java.util.Map.of(
                "[" + component("ATTENDANCE", "10") + "," + component("EXERCISE", "40") + "," + component("FINAL_EXAM", "50") + "]", "10% = 0.1",
                "[" + component("ATTENDANCE", "0.1") + "," + component("FINAL_EXAM", "0.5") + "]", "tổng",
                "[" + component("ATTENDANCE", "0.7") + "," + component("FINAL_EXAM", "0.3") + "]", "0.4",
                "[" + component("ATTENDANCE", "0.5") + "," + component("EXERCISE", "0.5") + "]", "FINAL_EXAM",
                "[" + component("EXERCISE", "0.25") + "," + component("EXERCISE", "0.25") + "," + component("FINAL_EXAM", "0.5") + "]", "trùng",
                "[" + component("MIDTERM", "0.5") + "," + component("FINAL_EXAM", "0.5") + "]", "MIDTERM",
                "[" + component("ATTENDANCE", "\"0.5\"") + "," + component("FINAL_EXAM", "0.5") + "]", "weight",
                "[]", "FINAL_EXAM");
        for (var entry : invalid.entrySet()) {
            ToolResult result = tool.validateArguments(scoreComponents(entry.getKey()));
            assertNotNull(result, "accepted " + entry.getKey());
            assertEquals("INVALID_ARGUMENTS", result.getCode());
            assertTrue(result.getMessage().contains(entry.getValue()), entry.getKey() + " -> " + result.getMessage());
        }
        assertNull(tool.validateArguments(scoreComponents("[" + component("ASSIGNMENT", "0.1") + ","
                + component("ATTENDANCE", "0.1") + "," + component("EXERCISE", "0.3") + "," + component("FINAL_EXAM", "0.5") + "]")));
    }

    @Test
    void scoreComponentPreviewShowsPercentInsteadOfJson() throws Exception {
        String preview = scoreComponentsTool(RestClient.create("http://localhost:1")).summarize(scoreComponents(
                "[" + component("ATTENDANCE", "0.125") + "," + component("EXERCISE", "0.275") + "," + component("FINAL_EXAM", "0.6") + "]"));
        assertNotNull(preview);
        assertTrue(preview.contains("| Điểm thi cuối kỳ (FINAL_EXAM) | 60% |"), preview);
        assertTrue(preview.contains("| 12.5% |"), preview);
        assertTrue(preview.contains("/classes/3fb08dbb-c203-40e5-a67f-ada553962db0"), preview);
        assertTrue(preview.contains("Bạn có đồng ý"), preview);
        assertFalse(preview.contains("{"), preview);
    }

    @Test
    void genericValidationFailureIncludesFieldDetail() throws Exception {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://course.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://course.local/api/v1/classes/3fb08dbb-c203-40e5-a67f-ada553962db0/score-components"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":400,\"message\":\"Validation failed\",\"error\":\"[0].weight: invalid\"}"));
        AgentContext context = new AgentContext(UUID.randomUUID(), "", Set.of("ROLE_LECTURER"), UUID.randomUUID(), UUID.randomUUID(), "secret");
        ToolResult result = scoreComponentsTool(builder.build()).execute(scoreComponents("["
                + component("ATTENDANCE", "0.5") + "," + component("FINAL_EXAM", "0.5") + "]"), context);
        assertEquals("DOMAIN_REJECTED", result.getCode());
        assertTrue(result.getMessage().contains("Validation failed ([0].weight: invalid)"), result.getMessage());
    }
}
