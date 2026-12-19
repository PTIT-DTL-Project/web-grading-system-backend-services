package vn.edu.ptit.web_grading_system.ai_assistant_service.usage;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationView;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds the token usage of every chat-model call to the {@link LlmUsage} of the run or
 * explanation that made it.
 *
 * <p>Spring AI opens one {@link ChatModelObservationContext} per provider round-trip, including
 * each round of its internal tool loop, so counting at observation stop neither misses tool
 * rounds nor counts a response twice. The accumulator is resolved when the observation starts:
 * from the thread binding when there is one, otherwise from the nearest parent observation that
 * carries it (the internal tool loop runs on HTTP client threads).
 */
@Slf4j
@Component
public class LlmUsageObservationHandler implements ObservationHandler<Observation.Context> {

    static final String USAGE_KEY = LlmUsageObservationHandler.class.getName() + ".usage";
    private static final String STARTED_KEY = LlmUsageObservationHandler.class.getName() + ".started";
    /** DeepSeek reports context-cache hits in this extra usage field. */
    private static final Pattern DEEPSEEK_CACHE_HIT = Pattern.compile("prompt_cache_hit_tokens\\D{0,5}(\\d+)");

    @Override
    public boolean supportsContext(Observation.Context context) {
        // ChatClient and ChatModel observations: the ChatClient one is the parent of the first
        // model call, so it must carry the accumulator too.
        return context != null && context.getClass().getName().startsWith("org.springframework.ai.");
    }

    @Override
    public void onStart(Observation.Context context) {
        LlmUsage usage = LlmUsageScope.current();
        if (usage == null) usage = fromParents(context);
        if (usage != null) context.put(USAGE_KEY, usage);
        context.put(STARTED_KEY, System.nanoTime());
    }

    @Override
    public void onStop(Observation.Context context) {
        if (!(context instanceof ChatModelObservationContext modelContext)) return;
        LlmUsage usage = context.get(USAGE_KEY);
        if (usage == null) {
            log.debug("LLM call outside any usage scope; tokens not attributed");
            return;
        }
        Long started = context.get(STARTED_KEY);
        long latencyMs = started == null ? 0 : (System.nanoTime() - started) / 1_000_000;
        ChatResponse response = modelContext.getResponse();
        Usage reported = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        String model = response == null || response.getMetadata() == null ? null : response.getMetadata().getModel();
        if (reported == null || (isZero(reported.getPromptTokens()) && isZero(reported.getCompletionTokens()))) {
            usage.record(null, null, null, model, latencyMs);
            return;
        }
        usage.record(reported.getPromptTokens(), reported.getCompletionTokens(), cacheHit(reported), model, latencyMs);
    }

    private static LlmUsage fromParents(Observation.Context context) {
        ObservationView parent = context.getParentObservation();
        int depth = 0;
        while (parent != null && depth++ < 16) {
            Observation.ContextView view = parent.getContextView();
            Object found = view.get(USAGE_KEY);
            if (found instanceof LlmUsage usage) return usage;
            parent = view.getParentObservation();
        }
        return null;
    }

    static Long cacheHit(Usage usage) {
        if (usage.getCacheReadInputTokens() != null && usage.getCacheReadInputTokens() > 0) {
            return usage.getCacheReadInputTokens();
        }
        Object nativeUsage = usage.getNativeUsage();
        if (nativeUsage == null) return null;
        Matcher matcher = DEEPSEEK_CACHE_HIT.matcher(String.valueOf(nativeUsage));
        return matcher.find() ? Long.valueOf(matcher.group(1)) : usage.getCacheReadInputTokens();
    }

    private static boolean isZero(Integer value) {
        return value == null || value == 0;
    }
}
