package vn.edu.ptit.web_grading_system.ai_assistant_service.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;
import reactor.core.publisher.Flux;
import vn.edu.ptit.web_grading_system.ai_assistant_service.config.AiAgentModelProperties;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolResult;
import vn.edu.ptit.web_grading_system.ai_assistant_service.dto.AiExplanationResultDto;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolResult;

import java.util.List;
import java.util.UUID;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LlmClientTest {

    @Test
    void creationContinuationClassificationUsesRecentConversation() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("CONTINUE")))));

        assertTrue(client.classifyCreationContinuation("làm tiếp", "Tạo bước chấm cho Q1",
                "assistant: Đã tạo câu kiểm tra Q1"));
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertTrue(prompt.getValue().getContents().contains("Đã tạo câu kiểm tra Q1"));
        assertTrue(prompt.getValue().getContents().contains("làm tiếp"));
    }

    @Test
    void creationContinuationClassificationTreatsNewQuestionAsNewTask() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("NEW")))));

        assertFalse(client.classifyCreationContinuation("bạn có thể làm gì cho tôi?",
                "Tạo bước chấm cho Q1", "user: Tạo bước chấm cho Q1"));
    }

    @Test
    void replyReviewKeepsOnlyOfferedIdentifiersAndReadsFlags() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                "{\"requestedIdentifiers\":[\"planId\",\"bookId\"],\"needsLookup\":true,"
                        + "\"asksToRecreateTestPlan\":false,\"asksForConfirmation\":true}")))));

        LlmClient.ReplyReview review = client.reviewAssistantReply("tạo bước chấm",
                "Bạn cho mình biết câu kiểm tra nào? Bạn xác nhận nhé?", List.of("assignmentId", "planId"));

        assertEquals(List.of("planId"), review.requestedIdentifiers());
        assertTrue(review.needsLookup());
        assertFalse(review.asksToRecreateTestPlan());
        assertTrue(review.asksForConfirmation());
    }

    @Test
    void replyReviewIsEmptyWhenTheModelAnswerIsNotJson() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("không biết")))));

        assertSame(LlmClient.ReplyReview.NONE, client.reviewAssistantReply("x", "Bạn xác nhận nhé?", List.of()));
    }

    @Test
    void planFollowUpRejectsAnIndexOutsideTheListedMessages() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("{\"planIndex\":0,\"onlyThisStep\":true}")))),
                new ChatResponse(List.of(new Generation(new AssistantMessage("{\"planIndex\":5}")))));

        assertEquals(new LlmClient.PlanFollowUp(0, true),
                client.findPlanFollowUp("chỉ làm bước này thôi", List.of("1. Sửa bước 1\n2. Thêm bước 3")));
        assertEquals(LlmClient.PlanFollowUp.NONE, client.findPlanFollowUp("ok", List.of("Đã tạo xong.")));
    }

    @Mock
    private ChatModel chatModel;

    private AiAgentModelProperties liveProperties;
    private AiAgentModelProperties dummyProperties;

    @BeforeEach
    void setUp() {
        liveProperties = new AiAgentModelProperties("openai", "sk-live-test-key", "gpt-4o-mini", "https://api.openai.com/v1");
        dummyProperties = new AiAgentModelProperties("openai", "dummy-key", "gpt-4o-mini", "https://api.openai.com/v1");
    }

    @Test
    void testSpringAiChatModelCalledWhenKeyConfigured() {
        LlmClient client = new LlmClient(liveProperties, chatModel);

        AssistantMessage assistantOutput = new AssistantMessage("Xin chào! Tôi có thể giúp gì cho bạn?");
        Generation generation = new Generation(assistantOutput);
        ChatResponse mockResponse = new ChatResponse(List.of(generation));

        when(chatModel.call(any(Prompt.class))).thenReturn(mockResponse);

        String result = client.generateCompletion("Hệ thống WGS", "Chào bạn");

        assertNotNull(result);
        assertEquals("Xin chào! Tôi có thể giúp gì cho bạn?", result);
        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    @Test
    void testFallbackGeneratedWhenDummyKey() {
        LlmClient client = new LlmClient(dummyProperties, chatModel);

        String result = client.generateCompletion("System Prompt", "{\"steps\":[]}");

        assertNotNull(result);
        assertTrue(result.contains("overallSummary"));
        verifyNoInteractions(chatModel);
    }

    @Test
    void completedActionReplyUsesActualResultAndOriginalRequestWithoutTools() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("Đã tạo câu kiểm tra cho bài tập 4 rồi nhé.")))));

        String reply = client.generateConfirmedActionReply(
                "Tạo câu kiểm tra cho bài tập 4", "createTestPlan",
                "{\"assignmentId\":\"a4\",\"payload\":{\"name\":\"Kiểm tra API\"}}",
                ToolResult.ok(java.util.Map.of("id", "p1", "name", "Kiểm tra API")));

        assertEquals("Đã tạo câu kiểm tra cho bài tập 4 rồi nhé.", reply);
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        String sent = prompt.getValue().getContents();
        assertTrue(sent.contains("Tạo câu kiểm tra cho bài tập 4"));
        assertTrue(sent.contains("createTestPlan"));
        assertTrue(sent.contains("Kiểm tra API"));
        assertTrue(sent.contains("COMPLETED"));
        assertFalse(sent.contains("Tạo câu kiểm tra với name, sequenceOrder"));
    }

    @Test
    void choosesAuthorizedToolsFromCompactCatalogWithoutFourToolCap() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        List<AgentTool> tools = java.util.stream.IntStream.rangeClosed(1, 5).mapToObj(index -> {
            AgentTool tool = mock(AgentTool.class);
            String name = "readTool" + index;
            when(tool.getName()).thenReturn(name);
            when(tool.getDescription()).thenReturn("Read data for task " + index);
            when(tool.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
                    .name(name).description("Read data for task " + index)
                    .inputSchema("{\"type\":\"object\",\"properties\":{\"assignmentId\":{\"type\":\"string\"}},\"required\":[\"assignmentId\"]}")
                    .build());
            return tool;
        }).toList();
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("[\"readTool1\",\"readTool2\",\"readTool3\",\"readTool4\",\"readTool5\",\"unknown\"]")))));

        List<String> chosen = client.chooseRelevantTools("Earlier: create test questions. Current: for assignment 4", tools);

        assertEquals(List.of("readTool1", "readTool2", "readTool3", "readTool4", "readTool5"), chosen);
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        String request = prompt.getValue().getContents();
        assertTrue(request.contains("assignmentId:string required"));
        assertTrue(request.contains("Current: for assignment 4"));
    }

    @Test
    void testStreamCompletionWithSpringAi() {
        LlmClient client = new LlmClient(liveProperties, chatModel);

        Generation gen1 = new Generation(new AssistantMessage("Xin "));
        Generation gen2 = new Generation(new AssistantMessage("chào!"));
        ChatResponse r1 = new ChatResponse(List.of(gen1));
        ChatResponse r2 = new ChatResponse(List.of(gen2));

        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(r1, r2));

        List<String> deltas = client.streamCompletion("System Prompt", "User Prompt")
                .collectList()
                .block();

        assertNotNull(deltas);
        assertEquals(2, deltas.size());
        assertEquals("Xin ", deltas.get(0));
        assertEquals("chào!", deltas.get(1));
    }

    @Test
    void streamChatWithMemoryDoesNotPersistTheUserMessageAgain() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        ChatMemory memory = mock(ChatMemory.class);
        String conversationId = "conversation-1";
        when(memory.get(conversationId)).thenReturn(List.of(new UserMessage("Danh sách lớp của tôi")));
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Có một lớp"))))));

        List<String> output = client.streamChatWithMemory("System prompt", conversationId, memory, List.of())
                .collectList().block();

        assertEquals(List.of("Có một lớp"), output);
        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(1)).stream(promptCaptor.capture());
        assertEquals(1, promptCaptor.getValue().getInstructions().stream()
                .filter(message -> message.getMessageType() == MessageType.USER).count());
        verify(memory, never()).add(eq(conversationId), any(org.springframework.ai.chat.messages.Message.class));
        verify(memory, never()).add(eq(conversationId), anyList());
    }

    @Test
    void streamChatWithMemoryPropagatesProviderFailureInsteadOfFakeFallback() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.error(
                new RuntimeException("413 TPM Limit 8000 Requested 8163")));

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> client.streamChatWithMemory("System prompt", "conversation-1", null, List.of())
                        .collectList().block());

        assertInstanceOf(AiProviderException.class, error);
    }

    @Test
    void strictSummaryCompletionDoesNotReplaceProviderFailureWithPedagogicalJson() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("provider unavailable"));
        assertThrows(AiProviderException.class,
                () -> client.generateStrictCompletion("Summarize decisions", "Decision: Friday"));
    }

    @Test
    void directToolResultEndsCurrentProviderTurnForPreflight() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.getOptions()).thenReturn(org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build());
        AssistantMessage toolCall = AssistantMessage.builder().content("").toolCalls(List.of(
                new AssistantMessage.ToolCall("call-1", "function", "search_tools", "{\"query\":\"bài nộp\"}")))
                .build();
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(new ChatResponse(List.of(new Generation(toolCall)))));
        java.util.concurrent.atomic.AtomicInteger invoked = new java.util.concurrent.atomic.AtomicInteger();
        org.springframework.ai.tool.ToolCallback callback = new org.springframework.ai.tool.ToolCallback() {
            public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                return org.springframework.ai.tool.definition.ToolDefinition.builder().name("search_tools")
                        .description("search").inputSchema("{\"type\":\"object\"}").build();
            }
            public org.springframework.ai.tool.metadata.ToolMetadata getToolMetadata() {
                return org.springframework.ai.tool.metadata.ToolMetadata.builder().returnDirect(true).build();
            }
            public String call(String input) { invoked.incrementAndGet(); return "found-tool"; }
        };

        List<String> output = client.streamAgentTurn("system", List.of(new UserMessage("question")), List.of(callback))
                .collectList().block();
        assertNotNull(output);
        assertEquals(1, invoked.get(), "output=" + output);
        assertTrue(String.join("", output).contains("found-tool"), "output=" + output);
        verify(chatModel, times(1)).stream(any(Prompt.class));
    }

    @Test
    void lookupTurnForcesTheSearchTool() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.getOptions()).thenReturn(org.springframework.ai.openai.OpenAiChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("done"))))));
        org.springframework.ai.tool.ToolCallback callback = mock(org.springframework.ai.tool.ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name("search_tools").description("search").inputSchema("{\"type\":\"object\"}").build());

        client.streamAgentTurn("system", List.of(new UserMessage("question")),
                List.of(callback), "search_tools").collectList().block();
        client.streamAgentTurn("system", List.of(new UserMessage("question")),
                List.of(callback), "required").collectList().block();

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(2)).stream(prompt.capture());
        assertEquals(java.util.Map.of("type", "function", "function", java.util.Map.of("name", "search_tools")),
                ((org.springframework.ai.openai.OpenAiChatOptions) prompt.getAllValues().get(0).getOptions()).getToolChoice());
        assertEquals("required",
                ((org.springframework.ai.openai.OpenAiChatOptions) prompt.getAllValues().get(1).getOptions()).getToolChoice());
    }

    @Test
    void classifiesExplicitChatConsentForThePendingAction() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("CONFIRM")))));

        assertEquals(LlmClient.ApprovalDecision.CONFIRM,
                client.classifyPendingActionReply("đồng ý, tạo đi", "Tạo câu kiểm tra Q1"));
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertTrue(prompt.getValue().getContents().contains("Tạo câu kiểm tra Q1"));
        assertTrue(prompt.getValue().getContents().contains("đồng ý, tạo đi"));
    }

    @Test
    void ambiguousClassifierOutputCannotAuthorizeAWrite() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("CONFIRM, nếu hợp lệ")))));

        assertEquals(LlmClient.ApprovalDecision.OTHER,
                client.classifyPendingActionReply("có thể xem lại không", "Tạo câu kiểm tra Q1"));
    }

    // Regression: offline mode (no API key) cannot produce a real analysis — generateEntity
    // returns null so AiExplanationService treats it as degraded and skips the cache write.
    @Test
    void generateEntityOfflineModeReturnsNull() {
        LlmClient client = new LlmClient(dummyProperties, chatModel);

        AiExplanationResultDto result = client.generateEntity("system", "any prompt", AiExplanationResultDto.class);

        assertNull(result);
    }

    // Regression: live-path provider failure makes generateEntity return null instead of
    // throwing — AiExplanationService.generate then skips the cache write so a retry
    // can regenerate a real analysis.
    @Test
    void generateEntityLivePathReturnsNullOnProviderFailure() {
        LlmClient client = new LlmClient(liveProperties, chatModel);

        AiExplanationResultDto result = client.generateEntity("system", "any prompt", AiExplanationResultDto.class);

        assertNull(result);
    }

    // Regression: generateEntity returns null instead of throwing when the live call fails —
    // AiExplanationService.generate skips the cache write so a retry can regenerate.
    @Test
    void generateEntityReturnsNullOnParseFailure() {
        LlmClient client = new LlmClient(liveProperties, chatModel);
        // Integer.class expects a JSON number primitive, but the response is a JSON object.
        Integer result = client.generateEntity("system", "any prompt", Integer.class);

        assertNull(result);
    }
}
