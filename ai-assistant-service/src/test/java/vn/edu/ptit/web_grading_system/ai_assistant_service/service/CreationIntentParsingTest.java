package vn.edu.ptit.web_grading_system.ai_assistant_service.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CreationIntentParsingTest {

    @Test
    void readsTargetTaskAndSuggestionFlag() {
        LlmClient.CreationIntent intent = LlmClient.parseCreationIntent(
                "{\"target\":\"PLAN_WITH_STEPS\",\"task\":\"Thêm nhiều câu kiểm tra kèm bước chấm\",\"acceptsSuggestion\":true}");
        assertEquals(LlmClient.CreationTarget.PLAN_WITH_STEPS, intent.target());
        assertEquals("Thêm nhiều câu kiểm tra kèm bước chấm", intent.task());
        assertTrue(intent.acceptsSuggestion());
    }

    @Test
    void acceptsJsonWrappedInCodeFenceAndLowercaseTarget() {
        LlmClient.CreationIntent intent = LlmClient.parseCreationIntent(
                "```json\n{\"target\":\"step\",\"task\":\"Thêm bước chấm\"}\n```");
        assertEquals(LlmClient.CreationTarget.STEP, intent.target());
        assertFalse(intent.acceptsSuggestion());
    }

    @Test
    void readsSeveralQuestionsFlagAndDefaultsItToFalse() {
        assertTrue(LlmClient.parseCreationIntent(
                "{\"target\":\"PLAN_WITH_STEPS\",\"task\":\"Tạo 4 câu\",\"severalQuestions\":true}").severalQuestions());
        assertFalse(LlmClient.parseCreationIntent(
                "{\"target\":\"PLAN_WITH_STEPS\",\"task\":\"Tạo 1 câu\"}").severalQuestions());
    }

    @Test
    void fallsBackToNoneForUnknownOrMalformedAnswers() {
        assertSame(LlmClient.CreationIntent.NONE, LlmClient.parseCreationIntent("STEP"));
        assertSame(LlmClient.CreationIntent.NONE, LlmClient.parseCreationIntent("{\"target\":\"DELETE\"}"));
        assertSame(LlmClient.CreationIntent.NONE, LlmClient.parseCreationIntent("{\"target\":\"NONE\",\"task\":\"x\"}"));
        assertSame(LlmClient.CreationIntent.NONE, LlmClient.parseCreationIntent(null));
    }
}
