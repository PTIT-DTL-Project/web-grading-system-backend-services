package vn.edu.ptit.web_grading_system.submission_service.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;
import lombok.*;
import lombok.experimental.SuperBuilder;
import vn.edu.ptit.web_grading_system.submission_service.entity.BaseEntity;

import java.util.UUID;

@SQLRestriction("deleted_at IS NULL")
@Entity
@Table(name = "submissions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class Submission extends BaseEntity {

    @Column(name = "assignment_id", nullable = false)
    private UUID assignmentId;

    @Column(name = "student_id", nullable = false)
    private UUID studentId;

    @Column(name = "plan_id")
    private UUID planId;

    @Column(name = "rustfs_path", nullable = false)
    private String rustfsPath;

    @Column(name = "zip_file_name")
    private String zipFileName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private SubmissionStatus status = SubmissionStatus.PENDING;

    @Column(nullable = false)
    @Builder.Default
    private Boolean latest = true;

    // Review: 2026-12-07, user report — the lecturer's submission list showed raw user
    // ids because roster enrichment keys on class_students.student_user_id, which stays
    // NULL for accounts that never browsed after the roster import. Captured from the
    // gateway-stamped JWT headers at presigned-url time (V2 migration); the email lets
    // course-service fall back to the roster's own email binding, the name covers
    // students of no class. Nullable: rows sent before this migration keep NULL.
    @Column(name = "student_email")
    private String studentEmail;

    @Column(name = "student_name")
    private String studentName;
}
