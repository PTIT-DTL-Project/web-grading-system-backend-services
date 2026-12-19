package vn.edu.ptit.web_grading_system.course_service.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import vn.edu.ptit.web_grading_system.course_service.dto.response.AssignmentResponse;
import vn.edu.ptit.web_grading_system.course_service.entity.Assignment;

@Mapper(componentModel = "spring")
public interface AssignmentMapper {

    @Mapping(target = "className", ignore = true)
    @Mapping(target = "classSemester", ignore = true)
    AssignmentResponse toResponse(Assignment assignment);
}