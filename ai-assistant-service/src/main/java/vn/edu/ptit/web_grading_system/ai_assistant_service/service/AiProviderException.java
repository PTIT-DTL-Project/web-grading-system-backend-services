package vn.edu.ptit.web_grading_system.ai_assistant_service.service;

/**
 * Marks a provider failure without exposing its response body to the chat UI.
 *
 * <p>An optional {@code target} (provider/baseUrl/model — never the API key) can ride the
 * message so the caller's failure log names the exact endpoint the explanation client
 * pointed at. Review: 2026-12-12, user report — failures logged no endpoint context.
 */
public class AiProviderException extends RuntimeException {
    public AiProviderException(Throwable cause) {
        super("AI provider request failed", cause);
    }

    public AiProviderException(Throwable cause, String target) {
        super("AI provider request failed (" + target + ")", cause);
    }
}
