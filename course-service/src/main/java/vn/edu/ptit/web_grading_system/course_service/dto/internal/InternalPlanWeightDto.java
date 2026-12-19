package vn.edu.ptit.web_grading_system.course_service.dto.internal;

import java.util.UUID;

/** One plan's scoring weight, without its steps (see {@code POST /internal/assignments/plan-weights}). */
public record InternalPlanWeightDto(UUID id, Integer weight) {
}
