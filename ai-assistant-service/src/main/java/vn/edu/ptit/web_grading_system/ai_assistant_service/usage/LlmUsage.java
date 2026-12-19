package vn.edu.ptit.web_grading_system.ai_assistant_service.usage;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Token usage accumulated over one unit of work (one agent run or one explanation).
 *
 * <p>Thread-safe: provider responses of a streamed call are observed on HTTP client threads,
 * not on the thread that opened the scope.
 */
public class LlmUsage {

    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong promptTokens = new AtomicLong();
    private final AtomicLong completionTokens = new AtomicLong();
    private final AtomicLong cacheHitTokens = new AtomicLong();
    private final AtomicLong callsWithoutUsage = new AtomicLong();
    private final AtomicLong providerLatencyMs = new AtomicLong();
    private final Set<String> models = java.util.Collections.synchronizedSet(new LinkedHashSet<>());

    /**
     * Records one provider round-trip.
     *
     * @param prompt     prompt tokens reported by the provider, null when the response had no usage
     * @param completion completion tokens reported by the provider
     * @param cacheHit   prompt tokens served from the provider's context cache, null if unknown
     * @param model      model id the provider answered with
     * @param latencyMs  wall time of the round-trip
     */
    public void record(Integer prompt, Integer completion, Long cacheHit, String model, long latencyMs) {
        calls.incrementAndGet();
        providerLatencyMs.addAndGet(Math.max(0, latencyMs));
        if (model != null && !model.isBlank()) models.add(model);
        if (prompt == null && completion == null) {
            callsWithoutUsage.incrementAndGet();
            return;
        }
        promptTokens.addAndGet(prompt == null ? 0 : prompt);
        completionTokens.addAndGet(completion == null ? 0 : completion);
        cacheHitTokens.addAndGet(cacheHit == null ? 0 : cacheHit);
    }

    public long calls() { return calls.get(); }
    public long promptTokens() { return promptTokens.get(); }
    public long completionTokens() { return completionTokens.get(); }
    public long cacheHitTokens() { return cacheHitTokens.get(); }
    public long totalTokens() { return promptTokens.get() + completionTokens.get(); }
    public long callsWithoutUsage() { return callsWithoutUsage.get(); }

    /** The first model seen, or null when no call was made. */
    public String primaryModel() {
        synchronized (models) {
            return models.isEmpty() ? null : models.iterator().next();
        }
    }

    /** Snapshot written to {@code ai_run.usage_json}; keys are read by the evaluation harness. */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("llmCalls", calls());
        map.put("promptTokens", promptTokens());
        map.put("completionTokens", completionTokens());
        map.put("cacheHitTokens", cacheHitTokens());
        map.put("totalTokens", totalTokens());
        map.put("callsWithoutUsage", callsWithoutUsage());
        map.put("providerLatencyMs", providerLatencyMs.get());
        synchronized (models) {
            map.put("models", java.util.List.copyOf(models));
        }
        return map;
    }
}
