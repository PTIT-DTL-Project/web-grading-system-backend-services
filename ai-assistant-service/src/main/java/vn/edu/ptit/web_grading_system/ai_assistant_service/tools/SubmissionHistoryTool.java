package vn.edu.ptit.web_grading_system.ai_assistant_service.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Every attempt of one student at one assignment, each with its own score, plus the totals the
 * model used to compute by hand. Two failures in the chat evaluation (2026-12-13) led here:
 * <ul>
 *   <li>Counting or listing over many attempts needed one result call per submission; with 30
 *       attempts the agent hit its per-turn tool budget after 10-22 and answered on a partial
 *       read.</li>
 *   <li>The lecturer results view only carries the attempt that counts for the grade (best per
 *       plan), so "the latest attempt's score" was read off a 10/10 row flagged latest=false.</li>
 * </ul>
 * The fan-out to result-service happens here, server-side, so the model needs one call.
 *
 * <p>Scoping: the student variant lists through submission-service with the caller's id and reads
 * results through the public route, which re-checks ownership. The lecturer variant lists through
 * course-service, which only answers for assignments the caller owns, and only then reads the
 * identity-free internal result route for submissions that list returned.
 */
public class SubmissionHistoryTool implements AgentTool {
    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 5;
    private static final ExecutorService POOL = Executors.newVirtualThreadPerTaskExecutor();

    private final String name;
    private final String role;
    private final RestClient listClient;
    private final RestClient resultClient;
    private final ObjectMapper mapper;

    public SubmissionHistoryTool(String role, RestClient listClient, RestClient resultClient, ObjectMapper mapper) {
        this.role = role;
        this.name = isStudent() ? "getMySubmissionHistory" : "getStudentSubmissionHistory";
        this.listClient = listClient;
        this.resultClient = resultClient;
        this.mapper = mapper;
    }

    private boolean isStudent() { return "ROLE_STUDENT".equals(role); }

    @Override public String getName() { return name; }

    @Override
    public String getDescription() {
        String who = isStudent() ? "của chính mình" : "của một sinh viên (theo mã sinh viên hoặc email) trong bài tập mình phụ trách";
        return "Lịch sử tất cả các lần nộp " + who + " cho một bài tập, mỗi lần kèm tên file, thời điểm nộp, điểm, "
                + "và lần nào là lần nộp gần nhất (latest=true), cùng số liệu tổng hợp: tổng số lần nộp, số lần đạt điểm tối đa, "
                + "điểm cao nhất, điểm lần gần nhất, số bước đạt trên tổng số bước. Dùng cho câu hỏi đếm, liệt kê, so sánh nhiều lần nộp hoặc hỏi điểm lần gần nhất. "
                + "includeSteps=true để kèm tên các bước đạt, trượt, bỏ qua của từng lần.";
    }

    @Override
    public ToolDefinition getDefinition() {
        return new ToolDefinition(name, getDescription(), "1.0", isStudent() ? "student" : "lecturer",
                "read", "result", EffectType.READ, Set.of(role), Duration.ofSeconds(30), 24000);
    }

    @Override
    public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>(List.of("assignmentId"));
        properties.put("assignmentId", Map.of("type", "string", "description", "UUID bài tập"));
        if (!isStudent()) {
            properties.put("studentCode", Map.of("type", "string", "description", "Mã sinh viên, email hoặc họ tên đầy đủ của sinh viên"));
            required.add("studentCode");
        }
        properties.put("includeSteps", Map.of("type", "boolean", "description", "Kèm tên bước đạt, trượt, bỏ qua của từng lần nộp"));
        try {
            String schema = mapper.writeValueAsString(Map.of("type", "object", "properties", properties,
                    "required", required, "additionalProperties", false));
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                    .name(name).description(getDescription()).inputSchema(schema).build();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    @Override public Set<String> resolvedIdentifiers() { return Set.of("submissionId"); }

    @Override
    public Set<String> lookupPrerequisites() {
        return isStudent() ? Set.of("assignmentId") : Set.of("assignmentId", "studentCode");
    }

    @Override
    public ToolResult execute(JsonNode args, AgentContext context) {
        if (context.userId() == null || context.roles() == null || !context.roles().contains(role)) {
            return ToolResult.error("FORBIDDEN", "Không có quyền gọi " + name, false);
        }
        UUID assignmentId;
        try { assignmentId = UUID.fromString(args.path("assignmentId").asText()); }
        catch (IllegalArgumentException e) { return ToolResult.error("INVALID_UUID", "assignmentId không hợp lệ", false); }
        String student = args.path("studentCode").asText("").trim();
        if (!isStudent() && student.isBlank()) {
            return ToolResult.error("INVALID_ARGUMENTS", "Thiếu studentCode (mã sinh viên, email hoặc họ tên)", false);
        }
        boolean includeSteps = args.path("includeSteps").asBoolean(false);
        try {
            List<JsonNode> submissions = listSubmissions(assignmentId, student, context);
            if (!isStudent()) {
                java.util.Set<String> codes = new java.util.TreeSet<>();
                for (JsonNode s : submissions) codes.add(s.path("studentCode").asText(""));
                if (codes.size() > 1) {
                    return ToolResult.error("AMBIGUOUS_STUDENT", "Có nhiều sinh viên khớp '" + student + "': "
                            + String.join(", ", codes) + ". Hãy gọi lại với mã sinh viên.", false);
                }
            }
            Map<String, JsonNode> results = fetchResults(submissions, context);
            ObjectNode out = summarize(submissions, results, includeSteps, mapper);
            if (!isStudent() && submissions.isEmpty()) {
                // Không khớp ai không có nghĩa là sinh viên chưa nộp: có thể tên hoặc mã truyền vào bị sai.
                out.put("studentMatch", "Không có bài nộp nào khớp '" + student + "' (so theo mã sinh viên, email "
                        + "hoặc họ tên). Trước khi kết luận sinh viên chưa nộp, hãy tra mã sinh viên bằng "
                        + "listClassStudents rồi gọi lại với mã đó.");
            }
            return ToolResult.ok(out);
        } catch (org.springframework.web.client.HttpClientErrorException e) {
            return ToolResult.error("DOMAIN_REJECTED", "API từ chối (" + e.getStatusCode() + ")", false);
        } catch (org.springframework.web.client.ResourceAccessException e) {
            return ToolResult.error("DOMAIN_API_UNAVAILABLE", "Không kết nối được API để tra cứu", true);
        } catch (Exception e) {
            return ToolResult.error("DOMAIN_API_ERROR", "Không lấy được lịch sử nộp bài: " + e.getMessage(), true);
        }
    }

    private List<JsonNode> listSubmissions(UUID assignmentId, String student, AgentContext context) throws Exception {
        List<JsonNode> all = new ArrayList<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            final int p = page;
            String raw = withHeaders(listClient.get().uri(builder -> isStudent()
                    ? builder.path("/api/v1/submissions").queryParam("assignmentId", assignmentId)
                            .queryParam("page", p).queryParam("size", PAGE_SIZE).build()
                    : builder.path("/api/v1/assignments/{id}/submissions")
                            .queryParam("page", p).queryParam("size", PAGE_SIZE).build(assignmentId)), context)
                    .retrieve().body(String.class);
            JsonNode data = mapper.readTree(raw == null ? "{}" : raw);
            if (data.has("data")) data = data.path("data");
            JsonNode items = data.has("result") ? data.path("result") : data.path("content");
            if (!items.isArray() || items.isEmpty()) break;
            for (JsonNode item : items) {
                if (!assignmentId.toString().equals(item.path("assignmentId").asText(assignmentId.toString()))) continue;
                if (!isStudent() && !matchesStudent(item, student)) continue;
                all.add(item);
            }
            int pages = data.path("meta").path("pages").asInt(data.path("totalPages").asInt(1));
            if (page + 1 >= pages) break;
        }
        return all;
    }

    static boolean matchesStudent(JsonNode item, String student) {
        return student.equalsIgnoreCase(item.path("studentCode").asText(""))
                || student.equalsIgnoreCase(item.path("studentEmail").asText(""))
                || (!normalizeName(student).isEmpty()
                    && normalizeName(student).equals(normalizeName(item.path("studentName").asText(""))));
    }

    /** So họ tên không phân biệt hoa thường, dấu và khoảng trắng thừa ("Nguyễn Văn An" khớp "Nguyen Van An"). */
    static String normalizeName(String name) {
        String n = java.text.Normalizer.normalize(name == null ? "" : name, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replace('đ', 'd').replace('Đ', 'D');
        return n.toLowerCase(java.util.Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private Map<String, JsonNode> fetchResults(List<JsonNode> submissions, AgentContext context) throws Exception {
        Map<String, Future<JsonNode>> futures = new LinkedHashMap<>();
        Semaphore gate = new Semaphore(8);
        for (JsonNode s : submissions) {
            String id = s.path("id").asText();
            futures.put(id, POOL.submit(() -> {
                gate.acquire();
                try {
                    String raw = withHeaders(resultClient.get().uri(isStudent()
                            ? "/api/v1/results/{id}" : "/api/v1/internal/results/submission/{id}", id), context)
                            .retrieve().body(String.class);
                    JsonNode node = mapper.readTree(raw == null ? "[]" : raw);
                    return node.has("data") ? node.path("data") : node;
                } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
                    return mapper.createArrayNode();
                } finally {
                    gate.release();
                }
            }));
        }
        Map<String, JsonNode> out = new HashMap<>();
        for (var e : futures.entrySet()) {
            try { out.put(e.getKey(), e.getValue().get(20, TimeUnit.SECONDS)); }
            catch (ExecutionException ex) {
                if (ex.getCause() instanceof Exception cause) throw cause;
                throw ex;
            }
        }
        return out;
    }

    private RestClient.RequestHeadersSpec<?> withHeaders(RestClient.RequestHeadersSpec<?> spec, AgentContext context) {
        return spec.header("X-User-Id", context.userId().toString())
                .header("X-User-Roles", role)
                .header("X-User-Email", context.email() == null ? "" : context.email())
                .header("X-Gateway-Secret", context.gatewaySecret() == null ? "" : context.gatewaySecret());
    }

    /** Pure: builds the per-attempt list (newest first) and the totals. Package-visible for tests. */
    static ObjectNode summarize(List<JsonNode> submissions, Map<String, JsonNode> results,
                                boolean includeSteps, ObjectMapper mapper) {
        List<JsonNode> ordered = new ArrayList<>(submissions);
        ordered.sort(Comparator.comparing((JsonNode s) -> s.path("createdAt").asText("")).reversed());
        ArrayNode attempts = mapper.createArrayNode();
        int graded = 0, fullMarks = 0;
        BigDecimal best = null;
        ObjectNode latest = null;
        int index = ordered.size();
        for (JsonNode s : ordered) {
            ObjectNode a = mapper.createObjectNode();
            a.put("attempt", index--);
            a.put("submissionId", s.path("id").asText());
            a.put("fileName", s.path("zipFileName").asText(s.path("fileName").asText("")));
            a.put("submittedAt", s.path("createdAt").asText(""));
            a.put("latest", s.path("latest").asBoolean(false));
            if (s.hasNonNull("planId")) a.put("planId", s.path("planId").asText());
            JsonNode rows = results.getOrDefault(s.path("id").asText(), mapper.createArrayNode());
            JsonNode row = pickRow(rows);
            if (row == null) {
                a.put("gradingStatus", s.path("status").asText("PENDING"));
                a.putNull("score");
            } else {
                a.put("gradingStatus", row.path("status").asText(""));
                if (row.hasNonNull("score")) {
                    BigDecimal score = row.path("score").decimalValue();
                    a.put("score", score);
                    if (row.hasNonNull("maxScore")) {
                        BigDecimal max = row.path("maxScore").decimalValue();
                        a.put("maxScore", max);
                        boolean isFull = max.signum() > 0 && score.compareTo(max) >= 0;
                        a.put("fullMarks", isFull);
                        if (isFull) fullMarks++;
                    }
                    graded++;
                    if (best == null || score.compareTo(best) > 0) best = score;
                } else {
                    a.putNull("score");
                }
                if (row.path("steps").isArray() && row.path("steps").isEmpty()) {
                    a.put("note", "không có bước nào được chấm");
                }
                if (row.path("steps").isArray() && !row.path("steps").isEmpty()) {
                    int passedCount = 0;
                    for (JsonNode step : row.path("steps")) {
                        if (step.path("passed").asBoolean(false) && !step.path("skipped").asBoolean(false)) passedCount++;
                    }
                    a.put("stepsPassed", passedCount);
                    a.put("stepsTotal", row.path("steps").size());
                }
                if (includeSteps) addSteps(a, row, mapper);
            }
            if (latest == null && a.path("latest").asBoolean()) latest = a;
            attempts.add(a);
        }
        if (latest == null && !attempts.isEmpty()) latest = (ObjectNode) attempts.get(0);

        ObjectNode summary = mapper.createObjectNode();
        summary.put("totalSubmissions", ordered.size());
        summary.put("gradedSubmissions", graded);
        summary.put("fullMarksCount", fullMarks);
        if (best != null) summary.put("bestScore", best); else summary.putNull("bestScore");
        if (latest != null) {
            ObjectNode l = summary.putObject("latestSubmission");
            for (String k : List.of("attempt", "submissionId", "fileName", "submittedAt", "gradingStatus", "score", "maxScore", "stepsPassed", "stepsTotal")) {
                if (latest.has(k)) l.set(k, latest.get(k));
            }
        }
        ObjectNode out = mapper.createObjectNode();
        out.set("summary", summary);
        out.set("attempts", attempts);
        out.put("note", "attempts xếp mới nhất trước; latest=true là lần nộp gần nhất. Điểm tính vào bài tập là điểm cao nhất, không phải điểm lần gần nhất.");
        return out;
    }

    /** One row per attempt: the whole-assignment (FULL) row if present, else the single plan row. */
    private static JsonNode pickRow(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.isEmpty()) return null;
        for (JsonNode r : rows) if ("FULL".equals(r.path("scope").asText())) return r;
        return rows.get(0);
    }

    private static void addSteps(ObjectNode a, JsonNode row, ObjectMapper mapper) {
        ArrayNode passed = mapper.createArrayNode(), failed = mapper.createArrayNode(), skipped = mapper.createArrayNode();
        for (JsonNode step : row.path("steps")) {
            String n = step.path("stepName").asText("");
            if (step.path("skipped").asBoolean(false)) skipped.add(n);
            else if (step.path("passed").asBoolean(false)) passed.add(n);
            else failed.add(n);
        }
        a.set("passedSteps", passed);
        a.set("failedSteps", failed);
        a.set("skippedSteps", skipped);
    }
}
