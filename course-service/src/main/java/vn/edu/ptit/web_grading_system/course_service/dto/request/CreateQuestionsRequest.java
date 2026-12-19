package vn.edu.ptit.web_grading_system.course_service.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** Several questions, each with its steps, created together or not at all. */
@Data
public class CreateQuestionsRequest {
    public static final int MAX_QUESTIONS = 10;

    @NotEmpty
    @Size(max = MAX_QUESTIONS)
    private List<@Valid @NotNull CreateQuestionRequest> questions;
}
