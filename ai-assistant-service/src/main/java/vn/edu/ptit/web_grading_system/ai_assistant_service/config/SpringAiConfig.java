package vn.edu.ptit.web_grading_system.ai_assistant_service.config;

import com.openai.client.OpenAIClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.setup.OpenAiSetup;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.List;
import java.util.Map;

@Configuration
public class SpringAiConfig {

    @Bean
    public static BeanPostProcessor openAiChatPropertiesSanitizer() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof OpenAiChatProperties properties) {
                    if (properties.getReasoningEffort() != null &&
                            (properties.getReasoningEffort().isBlank() || "none".equalsIgnoreCase(properties.getReasoningEffort()))) {
                        properties.setReasoningEffort(null);
                    }
                    if (properties.getOptions() != null && properties.getOptions().getReasoningEffort() != null &&
                            (properties.getOptions().getReasoningEffort().isBlank() || "none".equalsIgnoreCase(properties.getOptions().getReasoningEffort()))) {
                        properties.getOptions().setReasoningEffort(null);
                    }
                }
                return bean;
            }
        };
    }

    @Bean
    @Primary
    public ChatClient chatClient(@Qualifier("agentChatModel") ChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }

    @Bean(name = "agentChatModel")
    @Primary
    public ChatModel agentChatModel(@Qualifier("openAiChatModel") ChatModel chatModel) {
        return chatModel;
    }

    @Bean(name = "explanationChatModel")
    public ChatModel explanationChatModel(AiExplanationModelProperties props) {
        // Review: 2026-12-12, user report — this bean previously returned the primary
        // openAiChatModel (autoconfigured from spring.ai.openai.* / AI_AGENT_*), so
        // ai.explanation.{base-url,api-key,model-name} never reached the wire: the
        // startup log advertised the explanation provider while the request actually
        // went to the agent's endpoint with the agent's key. Build a dedicated client
        // so the explanation feature drives the endpoint it describes. The OpenAI SDK
        // refuses a null/blank key at client construction; use a placeholder so the
        // bean still exists in offline mode — ExplanationLlmClient.isOfflineMode()
        // gates all real calls on the real key.
        String apiKey = (props.apiKey() == null || props.apiKey().isBlank())
                ? "dummy-key-for-local-and-test" : props.apiKey();
        OpenAIClient client = OpenAiSetup.setupSyncClient(
                props.baseUrl(), apiKey,
                null,   // Credential — plain bearer key, no Azure auth
                null,   // Azure deployment name
                null,   // Azure OpenAI service version
                null,   // organization id
                false, false,  // isMicrosoftFoundry / isGitHubModels
                props.modelName(), java.time.Duration.ofSeconds(60), 2, null, Map.of(),  // model for provider detection, 60s timeout, SDK-default retries
                ObservationRegistry.NOOP, new SimpleMeterRegistry(), List.of());
        return OpenAiChatModel.builder()
                .openAiClient(client)
                .options(OpenAiChatOptions.builder()
                        .model(props.modelName())
                        // build() lazily creates the async client from the options'
                        // baseUrl/apiKey — without these it probes env vars and blows up
                        // when none is set ("At least one credential source…").
                        .baseUrl(props.baseUrl())
                        .apiKey(apiKey)
                        .build())
                .build();
    }
}
