package vn.edu.ptit.web_grading_system.submission_service.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubmissionResponse {
    private UUID id;
    private UUID assignmentId;
    private UUID studentId;
    private String zipFileName;
    private String status;
    private Boolean latest;
    private OffsetDateTime createdAt;
    /** Null = whole-assignment submission; set when the student picks one plan. */
    private UUID planId;

    /**
     * Submitter's identity captured from the gateway-stamped JWT headers at
     * presigned-url time (V2 migration). course-service overwrites these with the
     * authoritative roster values when the student links; rows sent before the
     * migration carry null and stay id-fallbacks in the grading view.
     */
    private String studentEmail;
    private String studentName;
}
