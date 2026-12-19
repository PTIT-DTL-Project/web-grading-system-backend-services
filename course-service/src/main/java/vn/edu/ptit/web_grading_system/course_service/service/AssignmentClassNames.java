package vn.edu.ptit.web_grading_system.course_service.service;

import vn.edu.ptit.web_grading_system.course_service.dto.response.AssignmentResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.CourseClass;
import vn.edu.ptit.web_grading_system.course_service.repository.CourseClassRepository;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Adds the class name and semester to assignments, with one query for the whole list. */
final class AssignmentClassNames {

    private AssignmentClassNames() {
    }

    static void fill(CourseClassRepository classes, List<AssignmentResponse> assignments) {
        Set<UUID> classIds = assignments.stream()
                .filter(Objects::nonNull)
                .map(AssignmentResponse::getClassId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (classIds.isEmpty()) {
            return;
        }
        Map<UUID, CourseClass> byId = classes.findAllById(classIds).stream()
                .collect(Collectors.toMap(CourseClass::getId, Function.identity()));
        for (AssignmentResponse assignment : assignments) {
            CourseClass courseClass = assignment == null || assignment.getClassId() == null
                    ? null : byId.get(assignment.getClassId());
            if (courseClass != null) {
                assignment.setClassName(courseClass.getName());
                assignment.setClassSemester(courseClass.getSemester());
            }
        }
    }
}
