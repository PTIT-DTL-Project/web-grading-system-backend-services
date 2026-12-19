package vn.edu.ptit.web_grading_system.course_service.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import tools.jackson.databind.ObjectMapper;
import vn.edu.ptit.web_grading_system.course_service.dto.response.AssignmentResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;
import vn.edu.ptit.web_grading_system.course_service.entity.ClassStudent;
import vn.edu.ptit.web_grading_system.course_service.entity.CourseClass;
import vn.edu.ptit.web_grading_system.course_service.mapper.AssignmentMapper;
import vn.edu.ptit.web_grading_system.course_service.repository.*;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AssignmentClassNamesTest {

    private final UUID user = UUID.randomUUID();
    private final UUID classId = UUID.randomUUID();
    private final UUID assignmentId = UUID.randomUUID();
    private final CourseClassRepository classes = Mockito.mock(CourseClassRepository.class);
    private final AssignmentRepository assignments = Mockito.mock(AssignmentRepository.class);
    private final AssignmentMapper mapper = org.mapstruct.factory.Mappers.getMapper(AssignmentMapper.class);
    private final Assignment graded = Assignment.builder().id(assignmentId).classId(classId).title("A").published(true).build();
    private final Assignment practice = Assignment.builder().id(UUID.randomUUID()).title("P").published(true).build();

    private void stubClass() {
        Mockito.when(classes.findAllById(Set.of(classId))).thenReturn(List.of(
                CourseClass.builder().id(classId).name("Test").semester("2026.1").build()));
    }

    private static void assertNamed(AssignmentResponse response) {
        assertEquals("Test", response.getClassName());
        assertEquals("2026.1", response.getClassSemester());
    }

    @Test
    void lecturerReadsNameTheClassWithOneQueryPerList() {
        stubClass();
        Mockito.when(assignments.findMine(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any())).thenReturn(new PageImpl<>(List.of(graded, practice, graded)));
        Mockito.when(assignments.findByIdAndOwnerId(assignmentId, user)).thenReturn(Optional.of(graded));
        AssignmentService service = new AssignmentService(classes, assignments, mapper);

        List<AssignmentResponse> listed = service.listMine(user, null, null, null, null, null, PageRequest.of(0, 20)).getContent();

        assertNamed(listed.get(0));
        assertNull(listed.get(1).getClassName());
        assertNamed(listed.get(2));
        Mockito.verify(classes, Mockito.times(1)).findAllById(Mockito.any());
        assertNamed(service.getById(assignmentId, user));
    }

    @Test
    void studentReadsNameTheClass() {
        stubClass();
        ClassStudentRepository enrollments = Mockito.mock(ClassStudentRepository.class);
        Mockito.when(enrollments.findAllByStudentUserId(user)).thenReturn(List.of(ClassStudent.builder().classId(classId).build()));
        Mockito.when(assignments.findPublishedForStudent(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any())).thenReturn(new PageImpl<>(List.of(graded)));
        Mockito.when(assignments.findById(assignmentId)).thenReturn(Optional.of(graded));
        Mockito.when(assignments.getReferenceById(assignmentId)).thenReturn(graded);
        StudentAssignmentService service = new StudentAssignmentService(assignments, enrollments,
                Mockito.mock(TestPlanRepository.class), Mockito.mock(TestStepRepository.class), mapper,
                new ObjectMapper(), Mockito.mock(StudentIdentityService.class), classes);

        assertNamed(service.listAssignments(user, "a@b.c", null, null, null, null, PageRequest.of(0, 20)).getContent().get(0));
        assertNamed(service.getAssignment(user, "a@b.c", assignmentId));
    }

    @Test
    void deletedClassLeavesTheNameEmpty() {
        AssignmentResponse response = AssignmentResponse.builder().classId(classId).build();
        AssignmentClassNames.fill(classes, List.of(response));
        assertNull(response.getClassName());
    }
}
