package vn.edu.ptit.web_grading_system.course_service.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import vn.edu.ptit.web_grading_system.course_service.entity.TestPlan;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TestPlanRepository extends JpaRepository<TestPlan, UUID> {

    Optional<TestPlan> findByIdAndAssignmentId(UUID id, UUID assignmentId);

    List<TestPlan> findAllByAssignmentIdOrderBySequenceOrderAsc(UUID assignmentId);

    /** Plans of many assignments in one query (class transcript weights). */
    List<TestPlan> findAllByAssignmentIdIn(Collection<UUID> assignmentIds);

    boolean existsByAssignmentIdAndSequenceOrder(UUID assignmentId, Integer sequenceOrder);
}