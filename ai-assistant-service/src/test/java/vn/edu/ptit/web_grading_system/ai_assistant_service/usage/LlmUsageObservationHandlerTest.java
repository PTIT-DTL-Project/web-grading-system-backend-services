package vn.edu.ptit.web_grading_system.ai_assistant_service.usage;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LlmUsageObservationHandlerTest {

    private final ObservationRegistry registry = registry();

    private static ObservationRegistry registry() {
        ObservationRegistry r = ObservationRegistry.create();
        r.observationConfig().observationHandler(new LlmUsageObservationHandler());
        return r;
    }

    private static ChatModelObservationContext modelCall() {
        return ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("openai").build();
    }

    private static ChatResponse response(int prompt, int completion, Object nativeUsage) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage("ok"))))
                .metadata(ChatResponseMetadata.builder().model("deepseek-flash")
                        .usage(new DefaultUsage(prompt, completion, prompt + completion, nativeUsage)).build())
                .build();
    }

    private void observe(ChatModelObservationContext context, ChatResponse response, Observation parent) {
        Observation observation = Observation.createNotStarted("gen_ai.client.operation", () -> context, registry);
        if (parent != null) observation.parentObservation(parent);
        observation.start();
        context.setResponse(response);
        observation.stop();
    }

    @Test
    void sumsEveryCallMadeInsideTheScope() {
        try (LlmUsageScope scope = LlmUsageScope.open()) {
            observe(modelCall(), response(100, 20, null), null);
            observe(modelCall(), response(50, 10, null), null);

            assertThat(scope.usage().calls()).isEqualTo(2);
            assertThat(scope.usage().promptTokens()).isEqualTo(150);
            assertThat(scope.usage().completionTokens()).isEqualTo(30);
            assertThat(scope.usage().primaryModel()).isEqualTo("deepseek-flash");
        }
    }

    @Test
    void attributesCallsOnOtherThreadsThroughTheParentObservation() throws Exception {
        try (LlmUsageScope scope = LlmUsageScope.open()) {
            ChatModelObservationContext first = modelCall();
            Observation parent = Observation.createNotStarted("gen_ai.client.operation", () -> first, registry).start();
            // Spring AI's internal tool loop issues the next round from an HTTP client thread.
            Thread toolRound = new Thread(() -> observe(modelCall(), response(70, 5, null), parent));
            toolRound.start();
            toolRound.join();
            first.setResponse(response(30, 3, null));
            parent.stop();

            assertThat(scope.usage().calls()).isEqualTo(2);
            assertThat(scope.usage().promptTokens()).isEqualTo(100);
        }
    }

    @Test
    void ignoresCallsOutsideAnyScope() {
        observe(modelCall(), response(100, 20, null), null);
        assertThat(LlmUsageScope.current()).isNull();
    }

    @Test
    void readsDeepSeekCacheHitsFromNativeUsage() {
        try (LlmUsageScope scope = LlmUsageScope.open()) {
            observe(modelCall(), response(1000, 10,
                    "CompletionUsage{additionalProperties={prompt_cache_hit_tokens=800, prompt_cache_miss_tokens=200}}"), null);
            assertThat(scope.usage().cacheHitTokens()).isEqualTo(800);
        }
    }

    @Test
    void nativeUsageWithoutCacheFieldsDoesNotThrow() {
        // Streaming DeepSeek responses carry native usage but no cache-read count.
        try (LlmUsageScope scope = LlmUsageScope.open()) {
            observe(modelCall(), response(880, 84, "CompletionUsage{promptTokens=880}"), null);
            assertThat(scope.usage().calls()).isEqualTo(1);
            assertThat(scope.usage().promptTokens()).isEqualTo(880);
            assertThat(scope.usage().cacheHitTokens()).isZero();
        }
    }

    @Test
    void countsResponsesWithoutUsageSeparately() {
        try (LlmUsageScope scope = LlmUsageScope.open()) {
            observe(modelCall(), response(0, 0, null), null);
            Map<String, Object> map = scope.usage().toMap();
            assertThat(map).containsEntry("llmCalls", 1L).containsEntry("callsWithoutUsage", 1L)
                    .containsEntry("totalTokens", 0L);
        }
    }
}
