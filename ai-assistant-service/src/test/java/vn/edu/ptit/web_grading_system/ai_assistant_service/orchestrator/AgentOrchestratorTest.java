package vn.edu.ptit.web_grading_system.ai_assistant_service.orchestrator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import vn.edu.ptit.web_grading_system.ai_assistant_service.domain.conversation.Conversation;
import vn.edu.ptit.web_grading_system.ai_assistant_service.domain.conversation.Message;
import vn.edu.ptit.web_grading_system.ai_assistant_service.domain.run.Run;
import vn.edu.ptit.web_grading_system.ai_assistant_service.domain.run.RunStatus;
import vn.edu.ptit.web_grading_system.ai_assistant_service.repository.*;
import vn.edu.ptit.web_grading_system.ai_assistant_service.service.LlmClient;
import vn.edu.ptit.web_grading_system.ai_assistant_service.service.AiProviderException;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.AgentTool;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.EffectType;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolDefinition;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolRegistry;
import vn.edu.ptit.web_grading_system.ai_assistant_service.tools.ToolResult;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class AgentOrchestratorTest {

    @Mock
    private RunRepository runRepository;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private MessageRepository messageRepository;
    @Mock
    private TaskRepository taskRepository;
    @Mock
    private RunEventRepository runEventRepository;
    @Mock
    private GuardChecker guardChecker;
    @Mock
    private ContextBuilder contextBuilder;
    @Mock
    private SseBroadcaster sseBroadcaster;
    @Mock
    private LlmClient llmClient;

    private AgentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        orchestrator = new AgentOrchestrator(
                runRepository,
                conversationRepository,
                messageRepository,
                taskRepository,
                runEventRepository,
                guardChecker,
                contextBuilder,
                sseBroadcaster,
                llmClient
        );
    }

    @Test
    void executeRun_emptyStreamDoesNotSendSecondPrompt() {
        UUID runId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();

        Run run = Run.builder()
                .id(runId)
                .conversationId(convId)
                .status(RunStatus.QUEUED)
                .build();

        Conversation conv = Conversation.builder()
                .id(convId)
                .ownerId(UUID.randomUUID())
                .title("Test Chat")
                .build();

        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any(Run.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("System prompt");
        when(llmClient.streamChatWithMemory(any(), any(), any(), any()))
                .thenReturn(reactor.core.publisher.Flux.empty());

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        verify(llmClient, never()).generateCompletion(any(), any());
        verify(sseBroadcaster).sendEvent(eq(runId), eq("run.failed"), any());
        verify(sseBroadcaster).complete(eq(runId));
        verify(messageRepository).save(any(Message.class));
    }

    @Test
    void executeRun_streamingExecution() {
        UUID runId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();

        Run run = Run.builder()
                .id(runId)
                .conversationId(convId)
                .status(RunStatus.QUEUED)
                .build();

        Conversation conv = Conversation.builder()
                .id(convId)
                .ownerId(UUID.randomUUID())
                .title("Test Streaming")
                .build();

        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any(Run.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("System prompt");
        when(llmClient.streamChatWithMemory(any(), any(), any(), any())).thenReturn(reactor.core.publisher.Flux.just("Chunk 1", " Chunk 2"));
        when(messageRepository.findMaxSequenceNo(convId)).thenReturn(1);

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.SUCCEEDED, run.getStatus());
        verify(sseBroadcaster).sendDelta(eq(runId), eq("Chunk 1"));
        verify(sseBroadcaster).sendDelta(eq(runId), eq(" Chunk 2"));
        verify(sseBroadcaster).sendEvent(eq(runId), eq("run.completed"), any());
        verify(sseBroadcaster).complete(eq(runId));
        verify(messageRepository).save(any(Message.class));
    }

    @Test
    void executeRun_failedWriteOverridesFalseSuccessFromModel() {
        UUID runId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        ToolRegistry registry = mock(ToolRegistry.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, registry, null, null);
        AgentTool writeTool = mock(AgentTool.class);
        when(writeTool.getDefinition()).thenReturn(new ToolDefinition("createAssignment", "Create", "1.0",
                "lecturer", "write", "assignment", EffectType.DOMAIN_WRITE,
                Set.of("ROLE_LECTURER"), Duration.ofSeconds(10), 1000));
        when(registry.getToolCallbacksForRoles(any(), any(), any())).thenAnswer(invocation -> {
            BiConsumer<AgentTool, ToolResult> observer = invocation.getArgument(2);
            observer.accept(writeTool, ToolResult.error("VALIDATION_ERROR", "Thiếu gradingStrategy", false));
            return List.of();
        });
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any(Run.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("System prompt");
        when(llmClient.streamChatWithMemory(any(), any(), any(), any()))
                .thenReturn(reactor.core.publisher.Flux.just("Đã tạo thành công!"));

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        org.mockito.ArgumentCaptor<Message> message = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(message.capture());
        org.junit.jupiter.api.Assertions.assertTrue(message.getValue().getContent().contains("Thiếu gradingStrategy"));
        org.junit.jupiter.api.Assertions.assertFalse(message.getValue().getContent().contains("thành công"));
        verify(sseBroadcaster).sendEvent(eq(runId), eq("assistant.replace"), any());
    }

    @Test
    void providerLimitFailureShowsGenericMessageWithoutQuotaDetails() {
        UUID runId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any(Run.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("System prompt");
        when(llmClient.streamChatWithMemory(any(), any(), any(), any())).thenReturn(
                reactor.core.publisher.Flux.error(new AiProviderException(
                        new RuntimeException("413 TPM Limit 8000 Requested 8163"))));

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        assertEquals("AI_PROVIDER_UNAVAILABLE", run.getErrorCode());
        org.junit.jupiter.api.Assertions.assertFalse(run.getErrorMessage().contains("8000"));
        org.mockito.ArgumentCaptor<Message> saved = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(saved.capture());
        org.junit.jupiter.api.Assertions.assertEquals(run.getErrorMessage(), saved.getValue().getContent());
        verify(sseBroadcaster).sendEvent(eq(runId), eq("assistant.replace"), eq(run.getErrorMessage()));
    }

    @Test
    void cancelledRunDoesNotPersistAssistantOrBecomeFailed() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(runtime.execute(any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            run.setStatus(RunStatus.CANCELLED);
            throw new RunCancelledException();
        });

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.CANCELLED, run.getStatus());
        verify(messageRepository, never()).save(any(Message.class));
        verify(sseBroadcaster).complete(runId);
    }

    @Test
    void productionPathUsesAgentRuntimeAndPersistsReplyWithRunId() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_STUDENT")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(ownerId).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        vn.edu.ptit.web_grading_system.ai_assistant_service.memory.JpaChatMemory memory =
                mock(vn.edu.ptit.web_grading_system.ai_assistant_service.memory.JpaChatMemory.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, memory, runtime);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(messageRepository.findFirstByRunIdAndRoleOrderBySequenceNoAsc(runId, "user"))
                .thenReturn(Optional.of(Message.builder().content("Xem bài nộp").build()));
        when(runtime.execute(any(), eq("system"), eq("Xem bài nộp"), eq(llmClient), any(), any(), any()))
                .thenAnswer(call -> {
                    java.util.function.Consumer<String> delta = call.getArgument(4);
                    delta.accept("Đây là bài nộp");
                    return "Đây là bài nộp";
                });

        orchestrator.executeRun(runId);

        verify(runtime).execute(any(), eq("system"), eq("Xem bài nộp"), eq(llmClient), any(), any(), any());
        verify(memory).addForRun(eq(convId.toString()), eq(runId), anyList());
        assertEquals(RunStatus.SUCCEEDED, run.getStatus());
    }

    @Test
    void streamedAnswerReplacementBecomesPersistedReply() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_LECTURER")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        RunTimelineService timeline = mock(RunTimelineService.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "timeline", timeline);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(messageRepository.findFirstByRunIdAndRoleOrderBySequenceNoAsc(runId, "user"))
                .thenReturn(Optional.of(Message.builder().content("thêm bước" ).build()));
        when(runtime.execute(any(), eq("system"), eq("thêm bước"), eq(llmClient), any(), any(), any(), any()))
                .thenAnswer(call -> {
                    java.util.function.Consumer<String> delta = call.getArgument(4);
                    java.util.function.Consumer<AgentRuntime.RuntimeEvent> events = call.getArgument(6);
                    delta.accept("Bạn xác nhận để tạo?");
                    events.accept(new AgentRuntime.RuntimeEvent("assistant.replace", 9, null,
                            Map.of("text", "Bản nháp chưa được lưu.")));
                    return "Bản nháp chưa được lưu.";
                });

        orchestrator.executeRun(runId);

        org.mockito.ArgumentCaptor<Message> saved = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(saved.capture());
        assertEquals("Bản nháp chưa được lưu.", saved.getValue().getContent());
    }

    @Test
    void agentStepLimitIsReportedAsRunErrorRatherThanProviderOutage() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_STUDENT")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(runtime.execute(any(), eq("system"), anyString(), eq(llmClient), any(), any()))
                .thenThrow(new IllegalStateException("Agent reached model step limit"));

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        assertEquals("RUN_ERROR", run.getErrorCode());
    }

    @Test
    void emptyFinalModelResponseIsReportedAsSpecificFailedRun() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_LECTURER")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(runtime.execute(any(), eq("system"), anyString(), eq(llmClient), any(), any(), any()))
                .thenThrow(new AgentRuntime.EmptyModelResponseException());

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        assertEquals("AI_EMPTY_RESPONSE", run.getErrorCode());
        assertEquals("Mô hình AI không trả về nội dung sau khi thử lại. Chưa có kết quả nào được xác nhận.",
                run.getErrorMessage());
    }

    @Test
    void repeatedReadCallFailsWithSpecificMessage() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_LECTURER")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(runtime.execute(any(), eq("system"), anyString(), eq(llmClient), any(), any(), any()))
                .thenThrow(new ReadToolCallGuard.RepeatedReadCallException("listVisibleAssignments"));

        orchestrator.executeRun(runId);

        assertEquals(RunStatus.FAILED, run.getStatus());
        assertEquals("REPEATED_READ_CALL", run.getErrorCode());
        assertTrue(run.getErrorMessage().contains("lặp lại cùng một truy vấn"));
    }

    // Review: 2026-12-10 — streaming latency and AGENT_STREAM_REASONING.
    private RunTimelineService runWithReasoningEvents(boolean streamReasoning) {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_LECTURER")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        RunTimelineService timeline = mock(RunTimelineService.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "timeline", timeline);
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "streamReasoning", streamReasoning);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(messageRepository.findFirstByRunIdAndRoleOrderBySequenceNoAsc(runId, "user"))
                .thenReturn(Optional.of(Message.builder().content("hỏi").build()));
        when(runtime.execute(any(), eq("system"), eq("hỏi"), eq(llmClient), any(), any(), any(), any()))
                .thenAnswer(call -> {
                    java.util.function.Consumer<String> answer = call.getArgument(4);
                    java.util.function.Consumer<AgentRuntime.RuntimeEvent> events = call.getArgument(6);
                    events.accept(new AgentRuntime.RuntimeEvent("reasoning.started", 1, "r1", Map.of("attempt", 1)));
                    for (int i = 0; i < 5; i++) {
                        events.accept(new AgentRuntime.RuntimeEvent("reasoning.delta", 1, "r1", Map.of("text", "ab")));
                    }
                    events.accept(new AgentRuntime.RuntimeEvent("reasoning.completed", 1, "r1", Map.of("available", true)));
                    events.accept(new AgentRuntime.RuntimeEvent("tool.started", 1, "t1", Map.of("name", "listMyClasses")));
                    events.accept(new AgentRuntime.RuntimeEvent("tool.completed", 1, "t1", Map.of("result", "[]")));
                    events.accept(new AgentRuntime.RuntimeEvent("tool.started", 1, "t2", Map.of("name", "getMyClass")));
                    events.accept(new AgentRuntime.RuntimeEvent("tool.failed", 1, "t2", Map.of("error", "404")));
                    answer.accept("Xin ");
                    answer.accept("chào");
                    return "Xin chào";
                });
        orchestrator.executeRun(runId);
        return timeline;
    }

    @Test
    void streamedChunksDoNotQueryTheDatabaseOneByOne() {
        UUID runId = UUID.randomUUID(), convId = UUID.randomUUID();
        Run run = Run.builder().id(runId).conversationId(convId).callerRoles("ROLE_LECTURER")
                .status(RunStatus.QUEUED).build();
        Conversation conv = Conversation.builder().id(convId).ownerId(UUID.randomUUID()).build();
        AgentRuntime runtime = mock(AgentRuntime.class);
        RunTimelineService timeline = mock(RunTimelineService.class);
        orchestrator = new AgentOrchestrator(runRepository, conversationRepository, messageRepository,
                taskRepository, runEventRepository, guardChecker, contextBuilder, sseBroadcaster,
                llmClient, mock(ToolRegistry.class), null, null, runtime);
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "timeline", timeline);
        java.util.concurrent.atomic.AtomicInteger lookups = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger lookupsWhileStreaming = new java.util.concurrent.atomic.AtomicInteger();
        when(runRepository.findById(runId)).thenAnswer(call -> {
            lookups.incrementAndGet();
            return Optional.of(run);
        });
        when(runRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(guardChecker.canContinue(any(), eq(0))).thenReturn(true);
        when(contextBuilder.buildSystemPrompt(any(), any())).thenReturn("system");
        when(messageRepository.findFirstByRunIdAndRoleOrderBySequenceNoAsc(runId, "user"))
                .thenReturn(Optional.of(Message.builder().content("hỏi").build()));
        when(runtime.execute(any(), eq("system"), eq("hỏi"), eq(llmClient), any(), any(), any(), any()))
                .thenAnswer(call -> {
                    java.util.function.Consumer<String> answer = call.getArgument(4);
                    int before = lookups.get();
                    for (int i = 0; i < 300; i++) answer.accept("abc");
                    lookupsWhileStreaming.set(lookups.get() - before);
                    return "abc".repeat(300);
                });

        orchestrator.executeRun(runId);

        assertEquals(0, lookupsWhileStreaming.get());
        org.mockito.ArgumentCaptor<Message> saved = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(saved.capture());
        assertEquals("abc".repeat(300), saved.getValue().getContent());
    }

    @Test
    void consecutiveDeltasAreCoalescedBeforeTheNextEvent() {
        RunTimelineService timeline = runWithReasoningEvents(true);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(timeline);
        order.verify(timeline).append(any(), eq("reasoning.started"), eq(1), eq("r1"), any());
        org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> data =
                org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        order.verify(timeline).append(any(), eq("reasoning.delta"), eq(1), eq("r1"), data.capture());
        assertEquals("ababababab", data.getValue().get("text").asText());
        order.verify(timeline).append(any(), eq("reasoning.completed"), eq(1), eq("r1"), any());
        order.verify(timeline).append(any(), eq("assistant.delta"), any(), eq("answer"), data.capture());
        assertEquals("Xin chào", data.getValue().get("text").asText());
        order.verify(timeline).append(any(), eq("run.completed"), any(), any(), any());
        verify(timeline, org.mockito.Mockito.times(1)).append(any(), eq("reasoning.delta"), any(), any(), any());
    }

    @Test
    void toolEventsAreKeptWhenStreamingReasoningIsOn() {
        RunTimelineService timeline = runWithReasoningEvents(true);
        verify(timeline, org.mockito.Mockito.times(2)).append(any(), eq("tool.started"), any(), any(), any());
        verify(timeline).append(any(), eq("tool.completed"), any(), eq("t1"), any());
        verify(timeline).append(any(), eq("tool.failed"), any(), eq("t2"), any());
    }

    @Test
    void reasoningAndToolEventsAreHiddenWhenStreamingReasoningIsOff() {
        RunTimelineService timeline = runWithReasoningEvents(false);
        verify(timeline, org.mockito.Mockito.never()).append(any(), org.mockito.ArgumentMatchers.startsWith("reasoning."), any(), any(), any());
        verify(timeline, org.mockito.Mockito.never()).append(any(), org.mockito.ArgumentMatchers.startsWith("tool."), any(), any(), any());
        verify(timeline).append(any(), eq("assistant.delta"), any(), eq("answer"), any());
        verify(timeline).append(any(), eq("run.completed"), any(), any(), any());
    }
}
