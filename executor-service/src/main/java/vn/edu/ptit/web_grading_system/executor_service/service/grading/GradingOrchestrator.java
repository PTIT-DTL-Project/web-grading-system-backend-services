package vn.edu.ptit.web_grading_system.executor_service.service.grading;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import vn.edu.ptit.web_grading_system.executor_service.Constant;
import vn.edu.ptit.web_grading_system.executor_service.client.CourseInternalClient;
import vn.edu.ptit.web_grading_system.executor_service.client.ResultServiceClient;
import vn.edu.ptit.web_grading_system.executor_service.client.SubmissionStatusClient;
import vn.edu.ptit.web_grading_system.executor_service.config.ExecutorProperties;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.AssignmentGradingConfigDto;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.DryRunReport;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.DryRunRequest;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.DryRunStepReport;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.InternalPlanDto;
import vn.edu.ptit.web_grading_system.executor_service.dto.internal.InternalStepDto;
import vn.edu.ptit.web_grading_system.executor_service.entity.GradingJob;
import vn.edu.ptit.web_grading_system.executor_service.entity.GradingJobStatus;
import vn.edu.ptit.web_grading_system.executor_service.entity.GradingLog;
import vn.edu.ptit.web_grading_system.executor_service.entity.GradingLogLevel;
import vn.edu.ptit.web_grading_system.executor_service.entity.GradingStepResult;
import vn.edu.ptit.web_grading_system.executor_service.entity.SagaStatus;
import vn.edu.ptit.web_grading_system.executor_service.entity.SagaStepStatus;
import vn.edu.ptit.web_grading_system.executor_service.entity.StepResultStatus;
import vn.edu.ptit.web_grading_system.executor_service.repository.GradingJobRepository;
import vn.edu.ptit.web_grading_system.executor_service.repository.GradingLogRepository;
import vn.edu.ptit.web_grading_system.executor_service.repository.GradingStepResultRepository;
import vn.edu.ptit.web_grading_system.executor_service.service.step.StepExecutor;
import vn.edu.ptit.web_grading_system.executor_service.service.step.StepContext;
import vn.edu.ptit.web_grading_system.executor_service.service.step.StepRegistry;
import vn.edu.ptit.web_grading_system.executor_service.service.db.DbDialectRegistry;
import vn.edu.ptit.web_grading_system.executor_service.service.db.DbSandboxService;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Supplier;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

import vn.edu.ptit.web_grading_system.executor_service.service.docker.DockerComposePatcher;
import vn.edu.ptit.web_grading_system.executor_service.service.docker.DockerComposeRunner;
import vn.edu.ptit.web_grading_system.executor_service.service.infra.ArtifactService;
import vn.edu.ptit.web_grading_system.executor_service.service.infra.PortAllocator;
import vn.edu.ptit.web_grading_system.executor_service.service.scoring.EvidenceRedactor;
import vn.edu.ptit.web_grading_system.executor_service.service.scoring.ScoreCalculator;
import vn.edu.ptit.web_grading_system.executor_service.service.scoring.VariableContext;

/**
 * Runs one grading job end to end: fetch config, download artifact, boot the
 * student app, execute steps, score, report. Single-job gate — one DinD daemon
 * and tight pod resources mean parallel compose builds would contend.
 */
@Slf4j
@Service
public class GradingOrchestrator
{
    private static final BigDecimal MAX_SCORE = BigDecimal.TEN;

    private final GradingJobRepository gradingJobRepository;
    private final GradingStepResultRepository stepResultRepository;
    private final GradingLogRepository gradingLogRepository;
    private final CourseInternalClient courseInternalClient;
    private final SubmissionStatusClient submissionStatusClient;
    private final ResultServiceClient resultServiceClient;
    private final Tracer tracer;
    private final ArtifactService artifactService;
    private final PortAllocator portAllocator;
    private final DockerComposeRunner composeRunner;
    private final StepRegistry stepRegistry;
    private final ObjectMapper objectMapper;
    private final ExecutorProperties executorProperties;
    private final SagaTracker sagaTracker;
    private final DbDialectRegistry dialectRegistry;
    private final DbSandboxService dbSandbox;

    // Review: 2026-11-09, staging crash fix + PR #93 feedback — @Autowired on the
    // full (Tracer-taking) ctor so Spring 7/Boot 4 resolves construction unambiguously
    // AND keeps trace spans active (Tracer is resolvable when tracing is enabled).
    @org.springframework.beans.factory.annotation.Autowired
    public GradingOrchestrator(GradingJobRepository gradingJobRepository,
                               GradingStepResultRepository stepResultRepository,
                               GradingLogRepository gradingLogRepository,
                               CourseInternalClient courseInternalClient,
                               SubmissionStatusClient submissionStatusClient,
                               ResultServiceClient resultServiceClient,
                               Tracer tracer,
                               ArtifactService artifactService,
                               PortAllocator portAllocator,
                               DockerComposeRunner composeRunner,
                               StepRegistry stepRegistry,
                               ObjectMapper objectMapper,
                               ExecutorProperties executorProperties,
                               SagaTracker sagaTracker,
                               DbDialectRegistry dialectRegistry,
                               DbSandboxService dbSandbox) {
        this.gradingJobRepository = gradingJobRepository;
        this.stepResultRepository = stepResultRepository;
        this.gradingLogRepository = gradingLogRepository;
        this.courseInternalClient = courseInternalClient;
        this.submissionStatusClient = submissionStatusClient;
        this.resultServiceClient = resultServiceClient;
        this.tracer = tracer;
        this.artifactService = artifactService;
        this.portAllocator = portAllocator;
        this.composeRunner = composeRunner;
        this.stepRegistry = stepRegistry;
        this.objectMapper = objectMapper;
        this.executorProperties = executorProperties;
        this.sagaTracker = sagaTracker;
        this.dialectRegistry = dialectRegistry;
        this.dbSandbox = dbSandbox;
    }

    public GradingOrchestrator(GradingJobRepository gradingJobRepository,
                               GradingStepResultRepository stepResultRepository,
                               GradingLogRepository gradingLogRepository,
                               CourseInternalClient courseInternalClient,
                               SubmissionStatusClient submissionStatusClient,
                               ResultServiceClient resultServiceClient,
                               ArtifactService artifactService,
                               PortAllocator portAllocator,
                               DockerComposeRunner composeRunner,
                               StepRegistry stepRegistry,
                               ObjectMapper objectMapper,
                               ExecutorProperties executorProperties,
                               SagaTracker sagaTracker,
                               DbDialectRegistry dialectRegistry,
                               DbSandboxService dbSandbox) {
        this(gradingJobRepository, stepResultRepository, gradingLogRepository, courseInternalClient,
                submissionStatusClient, resultServiceClient, null, artifactService, portAllocator,
                composeRunner, stepRegistry, objectMapper, executorProperties, sagaTracker, dialectRegistry,
                dbSandbox);
    }

    private <T> T traceFeign(String spanName, Supplier<T> call) {
        if (tracer == null) {
            return call.get();
        }
        Span span = tracer.nextSpan().name(spanName).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            return call.get();
        } catch (Throwable ex) {
            if (span != null) {
                span.error(ex);
            }
            throw ex;
        } finally {
            if (span != null) {
                span.end();
            }
        }
    }

    private void traceFeign(String spanName, Runnable call) {
        if (tracer == null) {
            call.run();
            return;
        }
        Span span = tracer.nextSpan().name(spanName).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            call.run();
        } catch (Throwable ex) {
            if (span != null) {
                span.error(ex);
            }
            throw ex;
        } finally {
            if (span != null) {
                span.end();
            }
        }
    }

    @Async("gradingTaskExecutor")
    public void gradeAsync(UUID jobId, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, String rustfsPath, String traceId)
    {
        try
        {
            grade(jobId, submissionId, assignmentId, studentId, planId, rustfsPath, traceId);
        }
        catch (Exception e)
        {
            log.warn("Grading failed before start: job={}", jobId, e);
        }
    }

    void grade(UUID jobId, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, String rustfsPath, String traceId)
    {
        GradingJob job = gradingJobRepository.findById(jobId).orElse(null);
        if (job == null)
        {
            log.warn("Grading job not found: id={} (traceId={})", jobId, traceId);
            return;
        }
        // Review: 2026-11-09 — tạo span cấp cao cho toàn bộ công việc grading chính
        // để xuất hiện trong Tempo. Spring AOP không intercept internal this.grade()
        // từ @Async gradeAsync(), nên @Aspect đơn lẻ không đủ; các span client.*
        // (course-service/result-service/submission-service) bên trong doGrade() sẽ
        // là child span của span này.
        traceFeign("service.GradingOrchestrator.grade",
                () -> doGrade(job, jobId, submissionId, assignmentId, studentId, planId, rustfsPath, traceId));
    }

    private void doGrade(GradingJob job, UUID jobId, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, String rustfsPath, String traceId)
    {
        patchSubmission(submissionId, Constant.GradingLog.STEP_GRADING);
        job.setStatus(GradingJobStatus.FETCHING);
        job.setStartedAt(OffsetDateTime.now());
        gradingJobRepository.save(job);
        writeLog(job.getId(), submissionId, GradingLogLevel.INFO, Constant.Message.FETCHING_PREFIX + "Fetching grading config and artifact");
        UUID sagaId = sagaTracker.begin(job.getId());

        AssignmentGradingConfigDto config;
        List<InternalPlanDto> plans;
        UUID fetchRow = sagaTracker.step(sagaId, Constant.Saga.FETCH_CONFIG, planId, null);
        try
        {
            config = traceFeign("client.course-service.gradingConfig", () -> courseInternalClient.gradingConfig(assignmentId));
            plans = new ArrayList<>(traceFeign("client.course-service.plans", () -> courseInternalClient.plans(assignmentId)));
            sagaTracker.finishStep(fetchRow, SagaStepStatus.DONE, null);
        }
        catch (Exception e)
        {
            sagaTracker.finishStep(fetchRow, SagaStepStatus.FAILED, safeMessage(e));
            fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                    Constant.Message.FAILED_FETCH_CONFIG + safeMessage(e));
            return;
        }
        if (planId != null)
        {
            plans = new ArrayList<>(plans.stream()
                    .filter(p -> planId.equals(p.getId())).toList());
        }
        plans.sort(Comparator.comparing(InternalPlanDto::getSequenceOrder,
                Comparator.nullsLast(Integer::compareTo)));
        if (plans.isEmpty())
        {
            fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                    "Assignment has no test plans");
            return;
        }

        // Engine validation happens BEFORE the download, so an unknown
        // db_type fails the job with no artifact unzipped and no port
        // claimed. Review: 2026-09-26, Pullfrog PR #17 (F1).
        DbRequirements dbReq;
        try
        {
            dbReq = scanDbRequirements(plans);
        }
        catch (IllegalArgumentException unknownEngine)
        {
            fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                    unknownEngine.getMessage());
            return;
        }

        job.setStatus(GradingJobStatus.BUILDING);
        gradingJobRepository.save(job);
        writeLog(job.getId(), submissionId, GradingLogLevel.INFO,
                Constant.Message.BUILDING_PREFIX + "Downloading submission and booting app");
        UUID downloadRow = sagaTracker.step(sagaId, Constant.Saga.DOWNLOAD_ARTIFACT, planId, null);
        Path workDir = null;
        int appPort = -1;
        Integer dbPort = null;
        UUID bootRow = null;
        boolean booted = false;
        try
        {
            try
            {
                workDir = traceFeign("client.artifact.fetchWorkDir",
                        () -> artifactService.fetchWorkDir(submissionId, rustfsPath));
                sagaTracker.finishStep(downloadRow, SagaStepStatus.DONE, null);
            }
            catch (Exception e)
            {
                sagaTracker.finishStep(downloadRow, SagaStepStatus.FAILED, safeMessage(e));
                fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                        Constant.Message.FAILED_DOWNLOAD_SUBMISSION + safeMessage(e));
                return;
            }
            if (dbReq.parseError() != null)
            {
                log.warn("Failed to parse DB step connection config: {}", dbReq.parseError());
            }
            appPort = portAllocator.claim();
            if (dbReq.present())
            {
                dbPort = portAllocator.claimDbPort();
                writeLog(job.getId(), submissionId, GradingLogLevel.INFO,
                        "DB port allocated: host=" + dbPort + " service=" + dbReq.dbService()
                                + " db_type=" + dbReq.dbType());
            }
            long executionTimeoutMs = nz(config.getExecutionTimeoutMs(),
                    executorProperties.container().maxExecutionTimeMs());
            long startupTimeoutMs = nz(config.getStartupTimeoutMs(),
                    executorProperties.container().startupTimeoutMs());
            bootRow = sagaTracker.step(sagaId, Constant.Saga.BOOT_COMPOSE, planId, null);
            try
            {
                DockerComposePatcher.EffectiveCompose effective = DockerComposePatcher.writeEffectiveCompose(
                        workDir, config.getGradingStrategy(), config.getDockerComposeTemplate(),
                        appPort, nz(config.getDockerComposePort(), 8080),
                        config.getMaxCpu(), config.getMaxMemoryMb(),
                        dbReq.dbService(), dbPort, dbReq.dbContainerPort());
                try (DockerComposeRunner.RunningCompose running = traceFeign("client.compose.boot",
                        () -> composeRunner.boot(effective, startupTimeoutMs)))
                {
                    booted = true;
                    sagaTracker.finishStep(bootRow, SagaStepStatus.DONE, null);
                    UUID runRow = sagaTracker.step(sagaId, Constant.Saga.RUN_STEPS, planId, null);
                    int containerPort = running.port();
                    final List<InternalPlanDto> runPlans = plans;
                    final Integer runDbPort = dbPort;
                    try
                    {
                        traceFeign("service.runSteps", () -> runSteps(job, submissionId, assignmentId, studentId,
                                planId, sagaId, runPlans, containerPort, runDbPort, executionTimeoutMs, dbReq));
                        sagaTracker.finishStep(runRow, SagaStepStatus.DONE, null);
                    }
                    catch (Exception inner)
                    {
                        sagaTracker.finishStep(runRow, SagaStepStatus.FAILED,
                                safeMessage(inner));
                        throw inner;
                    }
                }
            }
            catch (Exception e)
            {
                if (bootRow != null && !booted)
                {
                    sagaTracker.finishStep(bootRow, SagaStepStatus.FAILED, safeMessage(e));
                }
                fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                        Constant.Message.FAILED_GRADING_INFRA + safeMessage(e));
            }
        }
        catch (Exception outer)
        {
            // Covers port claims and saga step registration that sit
            // before the inner boot/run catch (which only covers the
            // compose boot + runSteps phase). Review:
            // 2026-09-26, Pullfrog PR #17 (F1).
            if (bootRow != null && !booted)
            {
                sagaTracker.finishStep(bootRow, SagaStepStatus.FAILED, safeMessage(outer));
            }
            fail(job, submissionId, assignmentId, studentId, planId, sagaId, 1,
                    Constant.Message.FAILED_GRADING_INFRA + safeMessage(outer));
        }
        finally
        {
            portAllocator.release(appPort);       // appPort == -1 is a no-op
            // (PortAllocator.release range-guards) — every claimed port is
            // released on all exit paths. Review: 2026-09-26, Pullfrog PR #17 (F1).
            if (dbPort != null)
            {
                portAllocator.release(dbPort);
            }
            if (workDir != null)
            {
                cleanupWorkDir(workDir);
            }
        }
    }

    /**
     * Phase 6 — Dry-run mode. Runs the full grading flow (boot compose,
     * execute steps) but does NOT persist step results to the DB, does NOT
     * post results to result-service, and does NOT patch submission status.
     * Returns a detailed per-step report for lecturer review.
     *
     * <p>Unlike {@link #grade(UUID, UUID, UUID, UUID, UUID, String, String)},
     * this method is synchronous and returns the report directly. All ports
     * and the work directory are cleaned up on every exit path.
     */
    public DryRunReport dryRun(DryRunRequest request)
    {
        UUID assignmentId = request.getAssignmentId();
        String referenceCodeZipUrl = request.getReferenceCodeZipUrl();
        List<InternalPlanDto> plans = request.getPlans() == null
                ? List.of()
                : new ArrayList<>(request.getPlans());
        plans.sort(Comparator.comparing(InternalPlanDto::getSequenceOrder,
                Comparator.nullsLast(Integer::compareTo)));
        if (plans.isEmpty())
        {
            throw new IllegalArgumentException("Assignment has no test plans");
        }

        // Validate DB requirements before downloading/booting.
        DbRequirements dbReq;
        try
        {
            dbReq = scanDbRequirements(plans);
        }
        catch (IllegalArgumentException unknownEngine)
        {
            throw new IllegalArgumentException(unknownEngine.getMessage());
        }

        Path workDir = null;
        int appPort = -1;
        Integer dbPort = null;
        boolean booted = false;
        try
        {
            // Download the reference-code submission artifact.
            workDir = artifactService.fetchWorkDir(UUID.randomUUID(), referenceCodeZipUrl);

            appPort = portAllocator.claim();
            if (dbReq.present())
            {
                dbPort = portAllocator.claimDbPort();
                writeLog(null, null, GradingLogLevel.INFO,
                        "Dry-run DB port allocated: host=" + dbPort
                                + " service=" + dbReq.dbService()
                                + " db_type=" + dbReq.dbType());
            }
            long executionTimeoutMs = 300_000;

            DockerComposePatcher.EffectiveCompose effective = DockerComposePatcher.writeEffectiveCompose(
                    workDir, "STUDENT_DOCKER_COMPOSE", null,
                    appPort, 8080, null, null,
                    dbReq.dbService(), dbPort, dbReq.dbContainerPort());
            try (DockerComposeRunner.RunningCompose running =
                    composeRunner.boot(effective, 60_000L))
            {
                booted = true;
                return dryRunSteps(plans, running.port(), dbPort, executionTimeoutMs);
            }
        }
        catch (Exception e)
        {
            throw new RuntimeException("Dry-run failed: " + e.getMessage(), e);
        }
        finally
        {
            portAllocator.release(appPort);
            if (dbPort != null)
            {
                portAllocator.release(dbPort);
            }
            if (workDir != null)
            {
                cleanupWorkDir(workDir);
            }
        }
    }

    /**
     * Phase 6 — executes all steps in dry-run mode, collecting per-step results
     * without persisting to the DB or posting to result-service. Mirrors
     * {@link #runSteps(...)} but returns a {@link DryRunReport} instead of
     * writing side effects.
     */
    private DryRunReport dryRunSteps(List<InternalPlanDto> plans, int appPort,
            Integer dbPort, long executionTimeoutMs)
    {
        VariableContext vars = new VariableContext();
        vars.put(Constant.VariableContext.APP_PORT, appPort);
        if (dbPort != null)
        {
            vars.put(Constant.VariableContext.DB_PORT, dbPort);
        }
        vars.put(Constant.VariableContext.SUBMISSION_ID, "dry-run");
        vars.put(Constant.VariableContext.ASSIGNMENT_ID, "dry-run");
        vars.put(Constant.VariableContext.STUDENT_ID, "dry-run");
        long deadline = System.currentTimeMillis() + executionTimeoutMs;
        List<DryRunStepReport> stepReports = new ArrayList<>();
        List<ScoreCalculator.StepScore> outcomes = new ArrayList<>();
        boolean timedOut = false;
        outer:
        for (InternalPlanDto plan : plans)
        {
            List<InternalStepDto> steps = plan.getSteps() == null
                    ? List.of()
                    : plan.getSteps().stream()
                            .sorted(Comparator.comparing(InternalStepDto::getStepOrder,
                                    Comparator.nullsLast(Integer::compareTo)))
                            .toList();
            steps = autoInjectExtracts(steps);
            boolean planStopped = false;
            Map<String, String> injectedHeaders = new HashMap<>();
            for (InternalStepDto step : steps)
            {
                if (System.currentTimeMillis() > deadline)
                {
                    timedOut = true;
                    break outer;
                }
                if (planStopped)
                {
                    stepReports.add(DryRunStepReport.builder()
                            .stepOrder(step.getStepOrder())
                            .stepName(step.getName())
                            .stepType(step.getStepType())
                            .status(StepResultStatus.SKIPPED.name())
                            .durationMs(0)
                            .errorMessage(Constant.Message.SKIPPED_REQUIRED_FAILED)
                            .build());
                    outcomes.add(new ScoreCalculator.StepScore(false, true,
                            nz(step.getWeight(), 1)));
                    continue;
                }
                JsonNode config;
                try
                {
                    config = objectMapper.readTree(step.getConfig() == null ? "{}" : step.getConfig());
                }
                catch (Exception e)
                {
                    stepReports.add(DryRunStepReport.builder()
                            .stepOrder(step.getStepOrder())
                            .stepName(step.getName())
                            .stepType(step.getStepType())
                            .status(StepResultStatus.ERROR.name())
                            .durationMs(0)
                            .errorMessage(Constant.Message.INVALID_STEP_CONFIG + safeMessage(e))
                            .build());
                    outcomes.add(new ScoreCalculator.StepScore(false, false,
                            nz(step.getWeight(), 1)));
                    if (Boolean.TRUE.equals(step.getRequired()))
                    {
                        planStopped = true;
                    }
                    continue;
                }
                JsonNode effectiveConfig = injectPlanHeaders(config, injectedHeaders, vars);
                if (effectiveConfig instanceof ObjectNode on)
                {
                    on.remove(Constant.HttpStep.AUTO_INJECT_HEADERS);
                }
                StepExecutor executor;
                try
                {
                    executor = stepRegistry.of(step.getStepType());
                }
                catch (IllegalArgumentException unknown)
                {
                    stepReports.add(DryRunStepReport.builder()
                            .stepOrder(step.getStepOrder())
                            .stepName(step.getName())
                            .stepType(step.getStepType())
                            .status(StepResultStatus.FAILED.name())
                            .durationMs(0)
                            .errorMessage(Constant.Message.UNKNOWN_STEP_TYPE + step.getStepType())
                            .build());
                    outcomes.add(new ScoreCalculator.StepScore(false, false,
                            nz(step.getWeight(), 1)));
                    if (Boolean.TRUE.equals(step.getRequired()))
                    {
                        planStopped = true;
                    }
                    continue;
                }
                GradingStepResult result;
                try
                {
                    result = executor.execute(new StepContext(
                            UUID.randomUUID(), UUID.randomUUID(), step.getId(),
                            step.getStepOrder(), step.getName(), config, vars,
                            step.getTimeoutMs()));
                }
                catch (Exception e)
                {
                    result = GradingStepResult.builder()
                            .status(StepResultStatus.ERROR)
                            .errorMessage(safeMessage(e))
                            .build();
                }
                harvestAutoInjectHeaders(config, injectedHeaders);
                Map<String, Object> extracted = parseExtractedVariables(
                        result.getExtractedVariables());
                stepReports.add(DryRunStepReport.builder()
                        .stepOrder(step.getStepOrder())
                        .stepName(step.getName())
                        .stepType(step.getStepType())
                        .status(result.getStatus().name())
                        .durationMs(result.getDurationMs())
                        .extractedVariables(extracted)
                        .errorMessage(result.getErrorMessage())
                        .build());
                outcomes.add(new ScoreCalculator.StepScore(
                        result.getStatus() == StepResultStatus.PASSED, false,
                        nz(step.getWeight(), 1)));
                if ((result.getStatus() == StepResultStatus.FAILED
                        || result.getStatus() == StepResultStatus.ERROR)
                        && Boolean.TRUE.equals(step.getRequired()))
                {
                    planStopped = true;
                }
            }
        }
        if (timedOut)
        {
            String summary = "Dry-run timed out after " + executionTimeoutMs + "ms";
            return DryRunReport.builder()
                    .dryRunId(UUID.randomUUID())
                    .steps(stepReports)
                    .summary(summary)
                    .build();
        }
        BigDecimal score = ScoreCalculator.score(outcomes, java.math.BigDecimal.TEN);
        long ran = outcomes.stream().filter(o -> !o.skipped()).count();
        long passed = outcomes.stream().filter(o -> !o.skipped() && o.passed()).count();
        long pct = ran == 0 ? 0 : Math.round(passed * 100.0 / ran);
        String summary = String.format("Passed %d/%d steps (%d%%), Score: %.2f/10.00",
                passed, ran, pct, score);
        return DryRunReport.builder()
                .dryRunId(UUID.randomUUID())
                .steps(stepReports)
                .summary(summary)
                .build();
    }

    /**
     * Parses the JSON-serialized {@code extractedVariables} from a step result
     * into a {@link Map}. Returns an empty map when null/invalid.
     */
    private Map<String, Object> parseExtractedVariables(String extractedJson)
    {
        if (extractedJson == null || extractedJson.isBlank())
        {
            return Map.of();
        }
        try
        {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.readValue(extractedJson, Map.class);
            return map == null ? Map.of() : map;
        }
        catch (Exception e)
        {
            return Map.of();
        }
    }

    /**
     * Scans all plans for {@code DB_*} steps and reads the connection block
     * of the first one; a later step targeting a different service/engine
     * is logged and ignored.
     *
     * <p>{@code connection.db_port} is the <em>container-internal</em> port;
     * the allocated <em>host</em> port is injected as {@code ${db_port}} into
     * VariableContext — same name, opposite meaning. Review:
     * 2026-09-26, Pullfrog PR #17 (F5).
     */
    private DbRequirements scanDbRequirements(List<InternalPlanDto> plans)
    {
        DbRequirements first = null;
        for (InternalPlanDto scanPlan : plans)
        {
            if (scanPlan.getSteps() == null)
            {
                continue;
            }
            for (InternalStepDto scanStep : scanPlan.getSteps())
            {
                String stepType = scanStep.getStepType();
                if (stepType == null || !stepType.startsWith(Constant.DbConnection.DB_STEP_PREFIX))
                {
                    continue;
                }
                String dbService = null;
                Integer dbContainerPort = null;
                String dbType = null;
                String database = null;
                String parseError = null;
                try
                {
                    JsonNode scanCfg = objectMapper.readTree(
                            scanStep.getConfig() == null ? "{}" : scanStep.getConfig());
                    if (scanCfg.hasNonNull(Constant.DbConnection.CONNECTION))
                    {
                        JsonNode conn = scanCfg.get(Constant.DbConnection.CONNECTION);
                        if (conn.hasNonNull(Constant.DbConnection.DB_SERVICE))
                        {
                            dbService = conn.path(Constant.DbConnection.DB_SERVICE).asString();
                        }
                        if (conn.hasNonNull(Constant.DbConnection.DB_PORT_CONFIG))
                        {
                            dbContainerPort = conn.path(Constant.DbConnection.DB_PORT_CONFIG).asInt();
                        }
                        if (conn.hasNonNull(Constant.DbConnection.DB_TYPE))
                        {
                            dbType = conn.path(Constant.DbConnection.DB_TYPE).asString();
                        }
                        if (conn.hasNonNull(Constant.DbConnection.DATABASE))
                        {
                            database = conn.path(Constant.DbConnection.DATABASE).asString();
                        }
                    }
                }
                catch (Exception e)
                {
                    parseError = safeMessage(e);
                }
                // Omitted or out-of-range db_port → the dialect owns the
                // engine default (5432 postgres / 3306 mysql). An unknown
                // db_type throws here → grade() fails the job before any
                // port is claimed. Review: 2026-09-26, Pullfrog PR #17 (F1).
                // Resolve the dialect unconditionally (not only when
                // db_port is omitted) so an unknown engine always fails
                // the job — with an explicit valid db_port the old guard
                // never ran, and this also gives sameConnection() the
                // resolved identity it compares on. Review:
                // 2026-09-26, Pullfrog PR #17 (round 2).
                var dialect = dialectRegistry.resolve(dbType);
                if (dbContainerPort == null || dbContainerPort < 1 || dbContainerPort > 65535)
                {
                    if (dbContainerPort != null)
                    {
                        log.warn("Ignoring invalid connection.db_port {} (must be 1–65535) for {}",
                                dbContainerPort, dbService);
                    }
                    dbContainerPort = dialect.defaultPort();
                }
                DbRequirements current = new DbRequirements(true, dbService, dbContainerPort, dbType,
                        database, parseError);
                if (first == null)
                {
                    first = current;
                    continue; // keep scanning for a differing second step
                }
                if (!sameConnection(first, current))
                {
                    // Multiple/conflicting DB connections per assignment
                    // unsupported — the first connection wins. The
                    // mismatch is logged so it is visible instead of
                    // silently grading against the wrong database.
                    // Review: 2026-09-26, Pullfrog PR #17 (round 2).
                    log.warn("Ignoring DB step '{}' (type {}) — connection differs from the first DB step (first service='{}' type={} port={}; this service='{}' type={} port={}): conflicting DB connections per assignment unsupported",
                            scanStep.getName(), scanStep.getStepType(), first.dbService(), first.dbType(), first.dbContainerPort(), current.dbService(), current.dbType(), current.dbContainerPort());
                }
            }
        }
        return first == null ? DbRequirements.none() : first;
    }

    // Compares resolved engine identity rather than the raw configured
     // string — "mysql"/"mariadb"/"MySQL"/" mysql " are one engine
     // (the registry folds case, trims, and aliases them), so raw
     // string comparison logged a false mismatch. Identity == works
     // because dialects are Spring singletons; resolving again is safe
     // (both keys were resolved a few lines above) and throws on an
     // unknown key, which is correct here since scan has resolved both.
     // Also compares dbContainerPort: two steps on the same service
     // with different ports would publish the same host port twice.
     // Review: 2026-09-26, Pullfrog PR #17 (round 2).
     boolean sameConnection(DbRequirements a, DbRequirements b)
     {
         return Objects.equals(a.dbService(), b.dbService())
                 && dialectRegistry.resolve(a.dbType()) == dialectRegistry.resolve(b.dbType())
                 && Objects.equals(a.dbContainerPort(), b.dbContainerPort());
     }

    /**
     * Fully resolved DB requirements: {@code dbContainerPort} is the config value
     * or the resolved dialect default (5432 postgres / 3306 mysql) — never null
     * when {@code present}.
     *
     * @param present        at least one {@code DB_*} step exists in the plans
     * @param dbService      compose service exposing the DB (null → no port patching)
     * @param dbContainerPort container-internal port (config value or dialect default)
     * @param dbType         engine key as configured; null → default engine (postgres)
     * @param parseError     connection-block JSON parse failure, surfaced as a WARN log
     * @throws IllegalArgumentException from {@link #scanDbRequirements} on unknown db_type
     */
    record DbRequirements(boolean present, String dbService, Integer dbContainerPort,
            String dbType, String database, String parseError)
    {
        static DbRequirements none()
        {
            return new DbRequirements(false, null, null, null, null, null);
        }
    }

    private void runSteps(GradingJob job, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, UUID sagaId, List<InternalPlanDto> plans, int appPort, Integer dbPort,
            long executionTimeoutMs, DbRequirements dbReq)
    {
        job.setStatus(GradingJobStatus.RUNNING);
        gradingJobRepository.save(job);
        writeLog(job.getId(), submissionId, GradingLogLevel.INFO, Constant.Message.RUNNING_PREFIX + plans.size() + Constant.Message.PLAN_SUFFIX);
        VariableContext vars = new VariableContext();
        vars.put(Constant.VariableContext.APP_PORT, appPort);
        // DB step executors build their JDBC URL from this port; absent when the
        // assignment has no DB steps.
        if (dbPort != null)
        {
            vars.put(Constant.VariableContext.DB_PORT, dbPort);
        }
        vars.put(Constant.VariableContext.SUBMISSION_ID, submissionId.toString());
        vars.put(Constant.VariableContext.ASSIGNMENT_ID, assignmentId.toString());
        vars.put(Constant.VariableContext.STUDENT_ID, studentId.toString());
        long deadline = System.currentTimeMillis() + executionTimeoutMs;
        List<ScoreCalculator.StepScore> outcomes = new ArrayList<>();
        List<ResultServiceClient.StepResultItem> items = new ArrayList<>();
        boolean timedOut = false;
        outer:
        for (InternalPlanDto plan : plans)
        {
            List<InternalStepDto> steps = plan.getSteps() == null
                    ? List.of()
                    : plan.getSteps().stream()
                            .sorted(Comparator.comparing(InternalStepDto::getStepOrder,
                                    Comparator.nullsLast(Integer::compareTo)))
                            .toList();
            steps = autoInjectExtracts(steps);
            boolean planStopped = false;
            /*
             * Phase 3: auto_inject_headers at plan scope. Headers declared by an
             * earlier step (typically login extracting ${accessToken}) are injected
             * into every subsequent HTTP_REQUEST step in the same plan. The map is
             * plan-scoped: it accumulates across steps and resets per plan.
             */
            Map<String, String> injectedHeaders = new HashMap<>();
            for (InternalStepDto step : steps)
            {
                if (System.currentTimeMillis() > deadline)
                {
                    timedOut = true;
                    break outer;
                }
                if (planStopped)
                {
                    skipStep(job, plan, step, sagaId, outcomes, items);
                    continue;
                }
                UUID stepRow = sagaTracker.step(sagaId, Constant.Saga.STEP_PREFIX + step.getName(),
                        plan.getId(), step.getId());
                JsonNode config;
                try
                {
                    config = objectMapper.readTree(step.getConfig() == null ? "{}" : step.getConfig());
                }
                catch (Exception e)
                {
                    GradingStepResult result = persist(job, plan, step, StepResultStatus.ERROR,
                            Constant.Message.INVALID_STEP_CONFIG + safeMessage(e));
                    boolean passed = result.getStatus() == StepResultStatus.PASSED;
                    sagaTracker.finishStep(stepRow,
                            passed ? SagaStepStatus.DONE : SagaStepStatus.FAILED,
                            passed ? null : result.getErrorMessage());
                    outcomes.add(new ScoreCalculator.StepScore(
                            passed, false, nz(step.getWeight(), 1)));
                    items.add(stepItem(plan, step, result, passed, false, result.getErrorMessage()));
                    if ((result.getStatus() == StepResultStatus.FAILED
                            || result.getStatus() == StepResultStatus.ERROR)
                            && Boolean.TRUE.equals(step.getRequired()))
                    {
                        planStopped = true;
                        writeLog(job.getId(), submissionId, GradingLogLevel.WARN,
                                Constant.Message.REQUIRED_STEP_FAILED + step.getName());
                    }
                    continue;
                }
                // Inject headers accumulated from earlier steps in this plan.
                JsonNode effectiveConfig = injectPlanHeaders(config, injectedHeaders, vars);
                // auto_inject_headers is an orchestrator concern, not an executor config key.
                if (effectiveConfig instanceof ObjectNode on)
                {
                    on.remove(Constant.HttpStep.AUTO_INJECT_HEADERS);
                }
                GradingStepResult result = runStep(job, plan, step, effectiveConfig, vars);
                // Harvest this step's auto_inject_headers for subsequent steps only
                // (after it ran, so its extracts such as ${accessToken} are resolvable).
                harvestAutoInjectHeaders(config, injectedHeaders);
                boolean passed = result.getStatus() == StepResultStatus.PASSED;
                sagaTracker.finishStep(stepRow,
                        passed ? SagaStepStatus.DONE : SagaStepStatus.FAILED,
                        passed ? null : result.getErrorMessage());
                outcomes.add(new ScoreCalculator.StepScore(
                        passed, false, nz(step.getWeight(), 1)));
                items.add(stepItem(plan, step, result, passed, false, result.getErrorMessage()));
                if ((result.getStatus() == StepResultStatus.FAILED
                        || result.getStatus() == StepResultStatus.ERROR)
                        && Boolean.TRUE.equals(step.getRequired()))
                {
                    planStopped = true;
                    writeLog(job.getId(), submissionId, GradingLogLevel.WARN,
                            Constant.Message.REQUIRED_STEP_FAILED + step.getName());
                }
            }
            // --- Phase 5: DB Isolation Sandbox ---
            // Reset the DB after each plan so the next plan starts with a
            // pristine database (no leftover rows/schema from this plan).
            // Skipped when the assignment has no DB steps.
            if (dbReq.present() && dbPort != null && dbReq.database() != null)
            {
                JsonNode dbConfig = findFirstDbConfig(plan);
                if (dbConfig != null)
                {
                    dbSandbox.resetDatabase(dbConfig, dbPort);
                    writeLog(job.getId(), submissionId, GradingLogLevel.INFO,
                            "DB sandbox reset after plan '" + plan.getName() + "'");
                }
            }
        }
        if (timedOut)
        {
            fail(job, submissionId, assignmentId, studentId, planId, sagaId,
                    weightOf(plans, planId), Constant.Message.EXCEEDED_TIMEOUT);
            return;
        }
        UUID scoreRow = sagaTracker.step(sagaId, Constant.Saga.SCORE_REPORT, planId, null);
        BigDecimal score = ScoreCalculator.score(outcomes, MAX_SCORE);
        String summary = buildSummary(outcomes, items, score);
        job.setStatus(GradingJobStatus.DONE);
        job.setCompletedAt(OffsetDateTime.now());
        gradingJobRepository.save(job);
        writeLog(job.getId(), submissionId, GradingLogLevel.INFO, summary);
        log.info("Grading done: job={} {}", job.getId(), summary);
        postResult(job, submissionId, assignmentId, studentId, planId, plans, score, summary, items,
                GradingJobStatus.DONE);
        patchSubmission(submissionId, Constant.GradingLog.STEP_DONE);
        sagaTracker.finishStep(scoreRow, SagaStepStatus.DONE, null);
        sagaTracker.finish(sagaId, SagaStatus.DONE);
    }

    private void skipStep(GradingJob job, InternalPlanDto plan, InternalStepDto step,
            UUID sagaId, List<ScoreCalculator.StepScore> outcomes,
            List<ResultServiceClient.StepResultItem> items)
    {
        UUID skipRow = sagaTracker.step(sagaId, Constant.Saga.STEP_PREFIX + step.getName(),
                plan.getId(), step.getId());
        sagaTracker.finishStep(skipRow, SagaStepStatus.SKIPPED,
                Constant.Message.SKIPPED_REQUIRED_FAILED);
        persist(job, plan, step, StepResultStatus.SKIPPED, Constant.Message.SKIPPED_REQUIRED_FAILED);
        outcomes.add(new ScoreCalculator.StepScore(false, true, nz(step.getWeight(), 1)));
        items.add(stepItem(plan, step, null, false, true, Constant.Message.SKIPPED_REQUIRED_FAILED));
    }

    private GradingStepResult runStep(GradingJob job, InternalPlanDto plan, InternalStepDto step,
            JsonNode config, VariableContext vars)
    {
        StepExecutor executor;
        try
        {
            executor = stepRegistry.of(step.getStepType());
        }
        catch (IllegalArgumentException unknown)
        {
            return persist(job, plan, step, StepResultStatus.FAILED,
                    Constant.Message.UNKNOWN_STEP_TYPE + step.getStepType());
        }
        try
        {
            GradingStepResult result = executor.execute(new StepContext(
                    job.getId(), plan.getId(), step.getId(), step.getStepOrder(),
                    step.getName(), config, vars, step.getTimeoutMs()));
            return stepResultRepository.save(result);
        }
        catch (Exception e)
        {
            return persist(job, plan, step, StepResultStatus.ERROR, safeMessage(e));
        }
    }

    private List<InternalStepDto> autoInjectExtracts(List<InternalStepDto> steps)
    {
        Pattern varPattern = Pattern.compile("\\$\\{([^}]+)}");
        List<InternalStepDto> result = new ArrayList<>(steps);

        // Phase 1: Build variable → source step map from existing extract entries
        Map<String, Integer> varSourceMap = new LinkedHashMap<>();
        for (int i = 0; i < result.size(); i++)
        {
            try
            {
                JsonNode config = objectMapper.readTree(result.get(i).getConfig() == null ? "{}" : result.get(i).getConfig());
                if (config.hasNonNull(Constant.HttpStep.EXTRACT) && config.get(Constant.HttpStep.EXTRACT).isArray())
                {
                    for (JsonNode ex : config.get(Constant.HttpStep.EXTRACT))
                    {
                        String varName = ex.path(Constant.HttpStep.NAME).asString();
                        varSourceMap.putIfAbsent(varName, i);
                    }
                }
            }
            catch (Exception e)
            {
                // skip on parse error
            }
        }

        // Phase 2: Smart injection — only inject when variable not already mapped to a source
        for (int i = result.size() - 1; i >= 1; i--)
        {
            try
            {
                JsonNode config = objectMapper.readTree(result.get(i).getConfig() == null ? "{}" : result.get(i).getConfig());
                Set<String> neededVars = new HashSet<>();
                collectVarRefs(config, varPattern, neededVars);
                for (String varName : neededVars)
                {
                    /*
                     * Phase 2: Only skip auto-injection if the source step actually
                     * executes BEFORE this step (src < i). If the explicit producer
                     * runs AFTER the referencing step (src >= i), fall back to
                     * injecting into the adjacent step (i-1). Otherwise S1's
                     * ${var} silently becomes "" and grading fails misleadingly.
                     * Review: 2026-09-20, Pullfrog PR #16.
                     */
                    Integer src = varSourceMap.get(varName);
                    if (src != null && src < i)
                    {
                        continue;
                    }
                    int targetStep = i - 1;
                    InternalStepDto target = result.get(targetStep);
                    JsonNode targetConfig = objectMapper.readTree(target.getConfig() == null ? "{}" : target.getConfig());
                    ObjectNode enhanced = (ObjectNode) targetConfig;
                    ArrayNode extractArray = enhanced.withArray(Constant.HttpStep.EXTRACT);
                    boolean exists = false;
                    if (extractArray != null)
                    {
                        for (JsonNode ex : extractArray)
                        {
                            if (ex.path(Constant.HttpStep.NAME).asString().equals(varName))
                            {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists)
                        {
                            ObjectNode entry = objectMapper.createObjectNode();
                            entry.put(Constant.HttpStep.NAME, varName);
                            entry.put(Constant.HttpStep.FROM, Constant.HttpStep.FROM_DEFAULT);
                            entry.put(Constant.HttpStep.EXPRESSION, "$." + varName);
                            extractArray.add(entry);
                        }
                    }
                    result.set(targetStep, new InternalStepDto(
                            target.getId(), target.getStepOrder(), target.getName(),
                            target.getStepType(), enhanced.toString(),
                            target.getExpectedResult(), target.getWeight(),
                            target.getTimeoutMs(), target.getRequired()));
                    varSourceMap.put(varName, targetStep);
                }
            }
            catch (Exception e)
            {
                // skip on parse error
            }
        }
        return result;
    }

    private void collectVarRefs(JsonNode config, Pattern varPattern, Set<String> vars)
    {
        String jsonStr = config.toString();
        Matcher m = varPattern.matcher(jsonStr);
        while (m.find())
        {
            vars.add(m.group(1));
        }
    }

    /**
     * Finds the `connection` block of the first DB_* step in {@code plan},
     * which carries the target database name, credentials, and engine key
     * needed for the DB sandbox reset. Returns null when the plan has no
     * DB steps or the config is unparseable.
     */
    private JsonNode findFirstDbConfig(InternalPlanDto plan)
    {
        if (plan.getSteps() == null)
        {
            return null;
        }
        for (InternalStepDto step : plan.getSteps())
        {
            if (step.getStepType() != null
                    && step.getStepType().startsWith(Constant.DbConnection.DB_STEP_PREFIX))
            {
                try
                {
                    JsonNode cfg = objectMapper.readTree(
                            step.getConfig() == null ? "{}" : step.getConfig());
                    if (cfg.hasNonNull(Constant.DbConnection.CONNECTION))
                    {
                        return cfg.get(Constant.DbConnection.CONNECTION);
                    }
                }
                catch (Exception e)
                {
                    // unparseable config — skip
                }
            }
        }
        return null;
    }

    /**
     * Phase 3: merge plan-scoped auto_inject_headers into an HTTP step config.
     * Header templates are substituted against the current variable context, so a
     * token extracted by an earlier step (e.g. ${accessToken}) resolves here.
     * Headers already set on the step take precedence; injection never overrides.
     */
    private JsonNode injectPlanHeaders(JsonNode config, Map<String, String> injectedHeaders,
            VariableContext vars)
    {
        if (injectedHeaders == null || injectedHeaders.isEmpty() || !(config instanceof ObjectNode))
        {
            return config;
        }
        ObjectNode enhanced = (ObjectNode) config.deepCopy();
        ObjectNode headers;
        if (enhanced.hasNonNull(Constant.HttpStep.HEADERS)
                && enhanced.get(Constant.HttpStep.HEADERS).isObject())
        {
            headers = (ObjectNode) enhanced.get(Constant.HttpStep.HEADERS);
        }
        else
        {
            headers = objectMapper.createObjectNode();
            enhanced.set(Constant.HttpStep.HEADERS, headers);
        }
        injectedHeaders.forEach((name, template) ->
        {
            if (!headers.has(name))
            {
                headers.put(name, vars.substitute(template));
            }
        });
        return enhanced;
    }

    /**
     * Phase 3: harvest a step's declared auto_inject_headers into the plan-scoped
     * map so they apply to subsequent steps. Called after the step ran so its
     * extracts are resolvable when the templates are later substituted.
     */
    private void harvestAutoInjectHeaders(JsonNode config, Map<String, String> injectedHeaders)
    {
        if (config == null || !(config instanceof ObjectNode))
        {
            return;
        }
        JsonNode headers = config.path(Constant.HttpStep.AUTO_INJECT_HEADERS);
        if (headers != null && headers.isObject())
        {
            headers.properties().forEach(e -> {
                injectedHeaders.put(e.getKey(), e.getValue().asString());
            });
        }
    }

    private GradingStepResult persist(GradingJob job, InternalPlanDto plan, InternalStepDto step,
            StepResultStatus status, String errorMessage)
    {
        OffsetDateTime now = OffsetDateTime.now();
        return stepResultRepository.save(GradingStepResult.builder()
                .jobId(job.getId())
                .planId(plan.getId())
                .stepId(step.getId())
                .stepOrder(step.getStepOrder())
                .stepName(step.getName())
                .stepType(step.getStepType())
                .status(status)
                .errorMessage(errorMessage)
                .startedAt(now)
                .completedAt(now)
                .build());
    }

    private void fail(GradingJob job, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, UUID sagaId, int planWeight, String reason)
    {
        job.setStatus(GradingJobStatus.FAILED);
        job.setErrorMessage(reason);
        job.setCompletedAt(OffsetDateTime.now());
        gradingJobRepository.save(job);
        writeLog(job.getId(), submissionId, GradingLogLevel.ERROR, reason);
        log.warn("Grading failed: job={} reason={}", job.getId(), reason);
        sagaTracker.finish(sagaId, SagaStatus.FAILED);
        postResult(job, submissionId, assignmentId, studentId, planId, List.of(),
                BigDecimal.ZERO.setScale(2), reason, List.of(), GradingJobStatus.FAILED);
        patchSubmission(submissionId, Constant.GradingLog.STEP_FAILED);
    }

    private void postResult(GradingJob job, UUID submissionId, UUID assignmentId, UUID studentId,
            UUID planId, List<InternalPlanDto> plans, BigDecimal score, String summary,
            List<ResultServiceClient.StepResultItem> items, GradingJobStatus status)
    {
        ResultServiceClient.CreateResultRequest request = ResultServiceClient.CreateResultRequest.builder()
                .submissionId(submissionId)
                .assignmentId(assignmentId)
                .studentId(studentId)
                .planId(planId)
                .planWeight(weightOf(plans, planId))
                .score(score)
                .maxScore(MAX_SCORE)
                .status(status.name())
                .summaryLog(summary)
                .stepResults(items)
                .build();
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                traceFeign("client.result-service.create", () -> resultServiceClient.create(request));
                return;
            } catch (Exception e) {
                if (isValidationError(e)) {
                    log.warn("Result report rejected (job already {}), not retrying: {}", status,
                            safeMessage(e));
                    return;
                }
                if (attempt == 3) {
                    log.warn("Result report failed after 3 attempts (job already {}): {}", status,
                            safeMessage(e));
                } else {
                    log.warn("Result report attempt {} failed for job={}, retrying", attempt, job.getId());
                    try {
                        Thread.sleep(attempt * 2000L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private static boolean isValidationError(Exception e)
    {
        if (e instanceof feign.FeignException fe)
        {
            int status = fe.status();
            return status >= 400 && status < 500 && status != 408 && status != 429;
        }
        return false;
    }

    private void patchSubmission(UUID submissionId, String status)
    {
        try
        {
            traceFeign("client.submission-service.updateStatus", () -> submissionStatusClient.updateStatus(submissionId,
                    new SubmissionStatusClient.UpdateStatusRequest(status)));
        }
        catch (Exception e)
        {
            log.warn("Submission status update failed ({}): {}", status,
                    safeMessage(e));
        }
    }

    private void writeLog(UUID jobId, UUID submissionId, GradingLogLevel level, String message)
    {
        try
        {
            gradingLogRepository.save(GradingLog.builder()
                    .jobId(jobId)
                    .submissionId(submissionId)
                    .step(Constant.GradingLog.STEP_GRADING)
                    .level(level)
                    .message(message)
                    .build());
        }
        catch (Exception e)
        {
            log.warn("Grading log write failed: {}", safeMessage(e));
        }
    }

    private ResultServiceClient.StepResultItem stepItem(InternalPlanDto plan, InternalStepDto step,
            GradingStepResult result, boolean passed, boolean skipped, String errorMessage)
    {
        return ResultServiceClient.StepResultItem.builder()
                .planId(plan.getId())
                .stepId(step.getId())
                .stepOrder(step.getStepOrder())
                .stepName(step.getName())
                .stepType(step.getStepType())
                .passed(passed)
                // Review: 2026-10-10, max-per-plan scoring needs exact skip
                // exclusion when decomposing FULL rows — a skip stored as a
                // plain fail would drag the plan subtotal down.
                .skipped(skipped)
                .weight(nz(step.getWeight(), 1))
                .score(passed ? new BigDecimal(nz(step.getWeight(), 1)).setScale(2) : BigDecimal.ZERO.setScale(2))
                .actualValue(truncateForStudent(result == null ? null : result.getResponseBody()))
                .expectedValue(step.getExpectedResult())
                .errorMessage(errorMessage != null ? errorMessage
                        : joinFailedVerdicts(result == null ? null : result.getAssertionResult()))
                .durationMs(result != null ? result.getDurationMs() : null)
                // Review: 2026-10-11, phase A2 verbose evidence — raw evidence
                // strings redacted here (trust boundary); nulls stay null.
                // Review: 2026-10-11, Pullfrog — every evidence string is
                // redacted; assertionDetails/extractedVars reuse the
                // redact-intact-then-cap helper so large verdict arrays cannot
                // bloat the row/payload unbounded.
                .assertionDetails(result == null ? null
                        : truncateForStudent(result.getAssertionResult()))
                .extractedVars(result == null ? null
                        : truncateForStudent(result.getExtractedVariables()))
                .requestUrl(result == null ? null
                        : EvidenceRedactor.redact(result.getRequestUrl()))
                .requestBody(result == null ? null
                        : truncateForStudent(result.getRequestBody()))
                .responseStatus(result == null ? null : result.getActualStatusCode())
                .dbQueryCount(result == null ? null : result.getDbQueryCount())
                .dbQueryLogs(result == null ? null : truncateForStudent(result.getDbQueryLogs()))
                .stackTrace(result == null ? null : truncateForStudent(result.getStackTrace()))
                .build();
    }

    /**
     * Response body for student evidence on every verdict (failed steps need it
     * most). Redaction runs on the INTACT body first — cutting first would
     * break JSON and silently disable key masking past 20000 chars — then the
     * redacted result is capped with an N/M marker (denominated in redacted
     * length) so a cut body never reads as the full body.
     *
     * <p>Review: 2026-10-10, phase A1 verbose logs; Pullfrog redact-before-cut.
     */
    private static String truncateForStudent(String body)
    {
        if (body == null)
        {
            return null;
        }
        String safe = EvidenceRedactor.redact(body);
        return safe.length() <= 20000 ? safe
                : safe.substring(0, 20000) + "...(truncated 20000/" + safe.length() + ")";
    }

    /**
     * Turns stored per-assertion verdicts into a readable block, one verdict per
     * line, e.g. {@code "status: expected 201, got 404\ncontains: expected ok, got err"}.
     * Newlines instead of {@code "; "} so the FE (which renders errorMessage with
     * {@code pre-wrap}) shows each failed check as its own sentence — the joined
     * single line read like one merged blob. Review: 2026-12-11, user report.
     * Verdicts have internal whitespace collapsed so a verdict containing newlines
     * (a contains-actual body) still occupies exactly one line. Blank/unparseable
     * input returns null so the summary's generic {@code "assertion failed"}
     * fallback keeps working and one weird blob can never break a whole report.
     *
     * <p>Review: 2026-10-10, phase A1 verbose logs.
     */
    /** Collapses internal whitespace so one verdict always occupies one line. */
    private String oneLine(String text)
    {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }

    private String joinFailedVerdicts(String assertionJson)
    {
        if (assertionJson == null || assertionJson.isBlank())
        {
            return null;
        }
        try
        {
            JsonNode details = objectMapper.readTree(assertionJson);
            if (!details.isArray())
            {
                return null;
            }
            // Two distinct checks can fail with a byte-identical verdict (e.g. two
            // integer columns both "expected int4, got integer"): repeating the same
            // line reads like a re-grade glitch to the lecturer, so keep the first
            // occurrence only. Review: 2026-12-11, user report — "Lỗi" showed the same
            // verdict twice.
            Set<String> seen = new LinkedHashSet<>();
            for (JsonNode d : details)
            {
                if (d.path("passed").asBoolean(false))
                {
                    continue;
                }
                String kind = d.path("kind").asString();
                // A failed contains verdict embeds the entire response body as
                // actual — redact each side while intact (a joined line is not
                // JSON, so end-of-line redaction alone misses JSON keys), then
                // cap at 500 chars so one verdict cannot swallow
                // errorMessage/summaryLog (deliberately tighter than the
                // 20000 body cap; Pullfrog unbounded-errorMessage + JSON-key leak).
                String expected = capVerdictText(
                        EvidenceRedactor.redact(d.path("expected").asString()));
                String actual = capVerdictText(
                        EvidenceRedactor.redact(d.path("actual").asString()));
                String message = capVerdictText(
                        EvidenceRedactor.redact(d.path("message").asString()));
                if (!kind.isEmpty() && (!expected.isEmpty() || !actual.isEmpty()))
                {
                    seen.add(oneLine(kind + ": expected " + expected + ", got " + actual));
                }
                else if (!message.isEmpty())
                {
                    seen.add(oneLine(message));
                }
            }
            if (seen.isEmpty())
            {
                return null;
            }
            List<String> failed = new ArrayList<>(seen);
            String joined = failed.size() <= 5 ? String.join("\n", failed)
                    : String.join("\n", failed.subList(0, 5))
                            + "\n…(" + (failed.size() - 5) + " more)";
            return EvidenceRedactor.redact(joined);
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Bounds one (already redacted) verdict side inside the joined error line.
     * Redaction of each side happens before capping (see above); the final
     * assembled-line redact stays as an idempotent safety net.
     */
    private static String capVerdictText(String text)
    {
        if (text != null && text.length() > 500)
        {
            return text.substring(0, 500) + "...(truncated 500/" + text.length() + ")";
        }
        return text;
    }

    private String buildSummary(List<ScoreCalculator.StepScore> outcomes,
            List<ResultServiceClient.StepResultItem> items, BigDecimal score)
    {
        long ran = outcomes.stream().filter(o -> !o.skipped()).count();
        long passed = outcomes.stream().filter(o -> !o.skipped() && o.passed()).count();
        long pct = ran == 0 ? 0 : Math.round(passed * 100.0 / ran);
        StringBuilder summary = new StringBuilder("Passed " + passed + "/" + ran
                + " steps (" + pct + "%), Score: " + score + "/" + MAX_SCORE);
        List<String> failed = items.stream()
                .filter(i -> Boolean.FALSE.equals(i.getPassed()))
                .map(i -> i.getStepName() + " — "
                        + (i.getErrorMessage() != null ? i.getErrorMessage() : "assertion failed"))
                .toList();
        if (!failed.isEmpty())
        {
            summary.append(". Failed: ").append(String.join("; ", failed));
        }
        return summary.toString();
    }

    private int weightOf(List<InternalPlanDto> plans, UUID planId)
    {
        if (planId == null)
        {
            return 1;
        }
        return plans.stream()
                .filter(p -> planId.equals(p.getId()))
                .map(p -> nz(p.getWeight(), 1))
                .findFirst()
                .orElse(1);
    }

    private static long nz(Integer value, long fallback)
    {
        return value != null ? value : fallback;
    }

    private static int nz(Integer value, int fallback)
    {
        return value != null ? value : fallback;
    }

    private static String safeMessage(Exception e)
    {
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }

    private static void cleanupWorkDir(Path workDir)
    {
        try (java.util.stream.Stream<Path> paths = Files.walk(workDir))
        {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> { try { Files.deleteIfExists(path); } catch (Exception e) { log.warn("Temp cleanup failed for {}: {}", path, safeMessage(e)); } });
        }
        catch (Exception e)
        {
            log.warn("Temp cleanup failed for {}: {}", workDir, safeMessage(e));
        }
    }
}
