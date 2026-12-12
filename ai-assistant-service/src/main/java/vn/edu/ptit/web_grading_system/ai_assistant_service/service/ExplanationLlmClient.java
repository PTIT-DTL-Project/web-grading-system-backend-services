package vn.edu.ptit.web_grading_system.ai_assistant_service.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import tools.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import vn.edu.ptit.web_grading_system.ai_assistant_service.config.AiExplanationModelProperties;

import java.util.List;
import java.util.regex.Pattern;

@Slf4j
@Component
public class ExplanationLlmClient {

    private static final Pattern THINK_PATTERN = Pattern.compile("(?s)<think>.*?</think>");

    private final String apiKey;
    /** Jackson 3 mapper for parsing the model's JSON locally (see generateEntity). */
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ChatModel chatModel;
    private final ChatClient chatClient;
    private final int maxCompletionTokens;
    /** Where calls go, for failure logs — never contains the API key. */
    private final String targetDescription;

    public ExplanationLlmClient(AiExplanationModelProperties props,
                               @Qualifier("explanationChatModel") ChatModel chatModel) {
        this.apiKey = props.apiKey();
        String baseUrl = props.baseUrl();
        String normalizedBaseUrl = baseUrl == null ? "" : (baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
        this.chatModel = chatModel;
        this.chatClient = ChatClient.create(chatModel);
        this.maxCompletionTokens = props.maxCompletionTokensOrDefault(4096);
        // Review: 2026-12-12, user report — the explanation calls kept failing and the
        // logs said nothing about WHERE they pointed; surface the effective endpoint
        // config once at startup. The API key is never printed — only configured/missing.
        this.targetDescription = "provider=" + props.provider()
                + ", baseUrl=" + normalizedBaseUrl + "/chat/completions"
                + ", model=" + props.modelName()
                + ", maxCompletionTokens=" + maxCompletionTokens;
        log.info("Explanation LLM target: {}", targetDescription);
        log.info("Explanation LLM api key: {}",
                isOfflineMode() ? "MISSING/dummy (offline mode, explanations disabled)" : "configured");
    }

    public boolean isOfflineMode() {
        return apiKey == null || apiKey.isBlank() || apiKey.startsWith("dummy") || apiKey.equals("your_api_key_here");
    }

    private String cleanRaw(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        s = THINK_PATTERN.matcher(s).replaceAll("").trim();
        if (s.startsWith("```json")) {
            s = s.substring(7);
        } else if (s.startsWith("```")) {
            s = s.substring(3);
        }
        if (s.endsWith("```")) {
            s = s.substring(0, s.length() - 3);
        }
        s = s.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            s = s.substring(start, end + 1);
        }
        return s;
    }

    public <T> T generateEntity(String systemPrompt, String userPrompt, Class<T> entityClass) {
        if (isOfflineMode()) {
            log.info("AI API key not configured for explanation — no real analysis possible, returning null");
            return null;
        }
        try {
            OpenAiChatModel.ResponseFormat jsonFormat =
                    OpenAiChatModel.ResponseFormat.builder()
                            .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                            .build();
            String raw = chatClient.prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .options(OpenAiChatOptions.builder()
                            .responseFormat(jsonFormat)
                            .maxCompletionTokens(maxCompletionTokens))
                    .call()
                    .content();
            if (raw == null || raw.isBlank()) {
                log.warn("LLM returned empty content for structured entity (explanation) — {}", targetDescription);
                return null;
            }
            String cleaned = cleanRaw(raw);
            log.warn("Explanation raw len={}, cleaned len={}, hasThink={}", raw.length(), cleaned == null ? null : cleaned.length(), raw.contains("<think>"));
            if (cleaned == null || cleaned.isBlank()) {
                return null;
            }
            // Review: 2026-12-12, user report — this used to make a SECOND LLM call
            // (.call().entity(...)) just to re-format JSON the model had already
            // produced; that round-trip came back empty ("No content to map due to
            // end-of-input") and failed the whole explanation. Parse the JSON locally
            // instead — deterministic, half the tokens, no second failure point.
            try {
                return objectMapper.readValue(cleaned, entityClass);
            } catch (Exception ex) {
                log.warn("Explanation entity parse failed locally (len={}): {} — {}",
                        cleaned.length(), ex.getMessage(), targetDescription);
                return null;
            }
        } catch (Exception e) {
            log.warn("LLM call failed for structured entity (explanation): {} — {}",
                    describeFailure(e), targetDescription);
            return null;
        }
    }

    /**
     * Review: 2026-12-12, user report — Spring AI 2.0.2 wraps provider errors in
     * generic messages ("Request failed" from OpenAIIoException is a network-level
     * failure: DNS/TLS/timeout/reset, NOT an HTTP status error), so the WARN alone
     * was undiagnosable. Walk the cause chain and surface class names + messages
     * (capped) so the real cause — connection refused, timeout, HTTP status, body —
     * lands in the log. The chain never contains the API key.
     */
    private static String describeFailure(Exception e) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = e;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            if (depth > 0) sb.append(" <- ");
            sb.append(cur.getClass().getSimpleName());
            String msg = cur.getMessage();
            if (msg != null && !msg.isBlank()) {
                sb.append('(').append(msg, 0, Math.min(msg.length(), 200)).append(')');
            }
            cur = cur.getCause() == cur ? null : cur.getCause();
        }
        return sb.toString();
    }

    public String generateStrictCompletion(String systemPrompt, String userPrompt) {
        if (isOfflineMode()) return null;
        try {
            ChatResponse response = chatModel.call(new Prompt(List.of(
                    new SystemMessage(systemPrompt), new UserMessage(userPrompt)),
                    OpenAiChatOptions.builder().maxCompletionTokens(maxCompletionTokens).build()));
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                throw new AiProviderException(new IllegalStateException("Empty summary response"));
            }
            String text = response.getResult().getOutput().getText();
            String cleaned = cleanRaw(text);
            log.warn("Explanation strict raw len={}, cleaned len={}, hasThink={}", text == null ? null : text.length(), cleaned == null ? null : cleaned.length(), text != null && text.contains("<think>"));
            return cleaned != null && !cleaned.isBlank() ? cleaned : text;
        } catch (AiProviderException e) {
            throw e;
        } catch (Exception e) {
            // Target context + cause chain ride the exception so the caller's WARN
            // names the exact endpoint/provider and root cause (still keyless).
            throw new AiProviderException(e, targetDescription + "; cause: " + describeFailure(e));
        }
    }
}
