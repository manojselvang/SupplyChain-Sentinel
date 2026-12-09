package com.supplychainsentinel.service;

import com.supplychainsentinel.dto.*;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.exception.AuthException;
import com.supplychainsentinel.exception.ConflictException;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.repository.*;
import jakarta.persistence.criteria.Predicate;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Creates and manages release assessments, approvals and audit trail.
 * All risk scoring is delegated to {@link ReleaseRiskPolicy}.
 *
 * <p>The CI release gate ({@link #evaluateReleaseGate}) is a non-transactional
 * orchestrator following the V12/V13 idempotency pattern. Each unit of work
 * runs in its own transaction on {@link ReleaseGateTransactionService}. This
 * guarantees that a unique-index violation from a concurrent duplicate is fully
 * rolled back before recovery, so the outer method is never left in a
 * rollback-only state.
 */
@Service
public class ReleaseAssessmentService {

    private static final Logger log = LoggerFactory.getLogger(ReleaseAssessmentService.class);

    private final ReleaseAssessmentRepository assessmentRepo;
    private final ReleaseApprovalRepository approvalRepo;
    private final ApplicationRepository applicationRepository;
    private final PipelineRunRepository pipelineRunRepository;
    private final UserRepository userRepository;
    private final ReleaseRiskPolicy policy;
    private final AuditService auditService;
    private final ReleaseGateTransactionService gateTxService;

    public ReleaseAssessmentService(
            ReleaseAssessmentRepository assessmentRepo,
            ReleaseApprovalRepository approvalRepo,
            ApplicationRepository applicationRepository,
            PipelineRunRepository pipelineRunRepository,
            UserRepository userRepository,
            ReleaseRiskPolicy policy,
            AuditService auditService,
            ReleaseGateTransactionService gateTxService) {
        this.assessmentRepo = assessmentRepo;
        this.approvalRepo = approvalRepo;
        this.applicationRepository = applicationRepository;
        this.pipelineRunRepository = pipelineRunRepository;
        this.userRepository = userRepository;
        this.policy = policy;
        this.auditService = auditService;
        this.gateTxService = gateTxService;
    }

    // ── Create assessment (manual / UI path) ──────────────────

    @Transactional
    public ReleaseAssessmentResponse createAssessment(CreateAssessmentRequest req, String requesterUsername) {
        UUID appId = UUID.fromString(req.applicationId());
        UUID runId = UUID.fromString(req.pipelineRunId());

        InventoryApplication app = applicationRepository.findById(appId)
                .orElseThrow(() -> new ResourceNotFoundException("Application not found: " + appId));
        PipelineRun run = pipelineRunRepository.findById(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Pipeline run not found: " + runId));

        if (!run.getApplication().getId().equals(appId)) {
            throw new AuthException("Pipeline run does not belong to this application", HttpStatus.BAD_REQUEST);
        }

        // Deterministic SBOM selection (same as CI gate path); the selected
        // entity is carried directly from the ordered query — no re-resolution
        ReleaseGateTransactionService.SbomEvidence sbomEvidence =
                gateTxService.collectSbomEvidence(app.getId(), run.getId(), run.getArtifactDigest());

        // Run deterministic scoring with the selected SBOM
        ReleaseRiskPolicy.AssessmentResult result = policy.evaluate(app, run, sbomEvidence.selectedDocument());

        ReleaseAssessment assessment = new ReleaseAssessment();
        assessment.setApplication(app);
        assessment.setPipelineRun(run);
        assessment.setArtifactDigest(run.getArtifactDigest() != null ? run.getArtifactDigest() : "");
        assessment.setRiskScore(result.riskScore());
        assessment.setDecision(result.decision());
        assessment.setPolicyVersion(result.policyVersion());
        assessment.setAssessmentStatus(result.initialStatus());
        assessment.setHardBlockReasons(result.hardBlockReasonsJson());
        assessment.setScoreBreakdown(result.scoreBreakdownJson());
        assessment.setEvidenceSnapshot(gateTxService.buildEvidenceSnapshot(result.evidenceSnapshotJson(), sbomEvidence));
        assessment.setRequestedBy(requesterUsername);
        assessment.setAssessedAt(Instant.now());
        // externalEvaluationId and evidenceFingerprint remain null for manual assessments
        assessmentRepo.save(assessment);
        assessmentRepo.flush();

        // Audit
        User requester = userRepository.findByUsername(requesterUsername).orElse(null);
        auditService.record(
                requester != null ? requester.getId() : null,
                "USER",
                "ASSESSMENT_CREATED",
                "release_assessment",
                assessment.getId(),
                Map.of("decision", result.decision(), "riskScore", result.riskScore(),
                        "pipelineRunId", runId.toString()));

        return toResponse(assessment);
    }

    // ── CI release gate ───────────────────────────────────────

    /**
     * Result of gate evaluation, including the HTTP semantics for the caller.
     */
    public record GateResult(CiReleaseGateResponse response, boolean created) {}

    /**
     * Non-transactional orchestrator for idempotent CI gate evaluation.
     *
     * <p>This method holds NO transaction and resolves NO entities itself:
     * the transaction service loads the Application and PipelineRun by
     * identifier inside each transactional method, so no detached entities
     * cross a transaction boundary, and all evidence contributing to one
     * fingerprint is read under a single REPEATABLE READ snapshot there.
     *
     * <p>Flow:
     * <ol>
     *   <li>Look up an existing assessment by (applicationKey, run, externalEvaluationId).
     *   <li>If found: re-evaluate current evidence in one consistent-snapshot
     *       transaction, compare fingerprints → 200 cached, or 409 conflict.
     *   <li>If not found: create in its own transaction (201).
     *   <li>On unique-index race: catch exactly uq_release_assessment_evaluation_id,
     *       re-query, compare fingerprints → 200 or 409.
     * </ol>
     */
    public GateResult evaluateReleaseGate(
            String applicationKey, UUID pipelineRunId, String externalEvaluationId) {

        // 1. Idempotency pre-check (read-only transaction, entities loaded inside)
        Optional<ReleaseGateTransactionService.ExistingSummary> existing =
                gateTxService.findExisting(applicationKey, pipelineRunId, externalEvaluationId);

        if (existing.isPresent()) {
            return handleExistingAssessment(existing.get(), applicationKey, pipelineRunId,
                    externalEvaluationId, "sequential");
        }

        // 2. Create in its own transaction (flush surfaces uq violation)
        try {
            ReleaseGateTransactionService.CreationResult created =
                    gateTxService.createAssessment(applicationKey, pipelineRunId,
                            externalEvaluationId);
            return new GateResult(created.response(), true);

        } catch (DataIntegrityViolationException e) {
            // 3. Race: a concurrent identical submission committed first.
            //    Only the exact V14 idempotency index triggers recovery.
            if (!isIdempotencyConflict(e)) {
                log.error("DataIntegrityViolationException not from V14 idempotency index — rethrowing", e);
                throw e;
            }

            log.warn("Concurrent duplicate for externalEvaluationId={}, recovering",
                    externalEvaluationId);

            Optional<ReleaseGateTransactionService.ExistingSummary> concurrent =
                    gateTxService.findExisting(applicationKey, pipelineRunId,
                            externalEvaluationId);

            if (concurrent.isPresent()) {
                return handleExistingAssessment(concurrent.get(), applicationKey, pipelineRunId,
                        externalEvaluationId, "concurrent");
            }

            log.error("V14 idempotency violation but assessment not found after rollback for id={}",
                    externalEvaluationId);
            throw e;
        }
    }

    // ── Read ──────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<ReleaseAssessmentResponse> listAssessments(
            UUID applicationId, String decision, String status, Pageable pageable) {
        Specification<ReleaseAssessment> spec = (root, q, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (applicationId != null) p.add(cb.equal(root.get("application").get("id"), applicationId));
            if (decision != null) p.add(cb.equal(root.get("decision"), decision));
            if (status != null) p.add(cb.equal(root.get("assessmentStatus"), status));
            return cb.and(p.toArray(new Predicate[0]));
        };
        return assessmentRepo.findAll(spec, pageable).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public ReleaseAssessmentResponse getAssessment(UUID id) {
        ReleaseAssessment a = assessmentRepo.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Assessment not found: " + id));
        return toResponse(a);
    }

    @Transactional(readOnly = true)
    public Page<ReleaseAssessmentResponse> getApplicationAssessments(UUID appId, Pageable pageable) {
        Specification<ReleaseAssessment> spec = (root, q, cb) ->
                cb.equal(root.get("application").get("id"), appId);
        return assessmentRepo.findAll(spec, pageable).map(this::toResponse);
    }

    // ── Approval ──────────────────────────────────────────────

    @Transactional
    public ApprovalResponse submitApproval(UUID assessmentId, ApprovalRequest req, String approverUsername) {
        ReleaseAssessment a = assessmentRepo.findById(assessmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assessment not found: " + assessmentId));

        // BLOCK cannot be approved
        if ("BLOCK".equals(a.getDecision())) {
            throw new AuthException("BLOCK assessments cannot be approved — create a new assessment after resolving blockers", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        // Already completed
        if ("READY_FOR_DEPLOYMENT".equals(a.getAssessmentStatus()) || "REJECTED".equals(a.getAssessmentStatus())) {
            throw new AuthException("Assessment is already completed", HttpStatus.CONFLICT);
        }

        // Requester cannot approve their own assessment
        if (approverUsername.equals(a.getRequestedBy())) {
            throw new AuthException("You cannot approve your own release assessment", HttpStatus.FORBIDDEN);
        }

        // WARN requires justification
        if ("WARN".equals(a.getDecision()) && "APPROVED".equals(req.decision()) &&
                (req.justification() == null || req.justification().isBlank())) {
            throw new AuthException("Justification is required when approving a WARN assessment", HttpStatus.BAD_REQUEST);
        }

        // Prevent duplicate from same approver
        User approver = userRepository.findByUsername(approverUsername).orElse(null);
        UUID approverId = approver != null ? approver.getId() : null;
        if (approverId != null && approvalRepo.existsByAssessmentIdAndApproverId(assessmentId, approverId)) {
            throw new AuthException("You have already submitted a decision for this assessment", HttpStatus.CONFLICT);
        }

        ReleaseApproval approval = new ReleaseApproval();
        approval.setAssessmentId(assessmentId);
        approval.setApproverId(approverId);
        approval.setDecision(req.decision());
        approval.setJustification(req.justification());
        approval.setApprovedAt(Instant.now());
        approvalRepo.save(approval);

        // Update assessment status
        a.setAssessmentStatus("APPROVED".equals(req.decision()) ? "READY_FOR_DEPLOYMENT" : "REJECTED");
        assessmentRepo.save(a);

        // Audit
        String auditAction = "APPROVED".equals(req.decision()) ? "RELEASE_APPROVED" : "RELEASE_REJECTED";
        auditService.record(approverId, "USER", auditAction, "release_assessment", assessmentId,
                Map.of("decision", req.decision(), "approver", approverUsername));

        return new ApprovalResponse(approval.getId(), approval.getApproverId(),
                approval.getDecision(), approval.getJustification(),
                approval.getApprovedAt(), approval.getCreatedAt());
    }

    // ── Helpers ───────────────────────────────────────────────

    /**
     * Handles the branch where an assessment already exists for the given
     * identity. Delegates to the transaction service to recompute the
     * fingerprint inside a single REPEATABLE READ transaction, so the
     * comparison uses the same consistent-snapshot semantics as creation.
     * No entities are passed from the orchestrator.
     */
    private GateResult handleExistingAssessment(
            ReleaseGateTransactionService.ExistingSummary existing,
            String applicationKey,
            UUID pipelineRunId,
            String externalEvaluationId,
            String recoveryType) {

        // Re-evaluate current evidence in one consistent-snapshot transaction
        ReleaseGateTransactionService.FingerprintEvaluation eval =
                gateTxService.evaluateCurrentEvidence(applicationKey, pipelineRunId);
        String currentFingerprint = eval.fingerprint();

        if (currentFingerprint.equals(existing.evidenceFingerprint())) {
            // Identical retry → return cached response (200)
            log.info("Idempotent retry ({}) of gate evaluation {} for externalEvaluationId={}",
                    recoveryType, existing.id(), externalEvaluationId);
            auditService.record(null, "CI_INTEGRATION", "CI_GATE_REEVALUATED_NO_CHANGE",
                    "release_assessment", existing.id(),
                    Map.of("externalEvaluationId", externalEvaluationId,
                            "decision", existing.decision(),
                            "riskScore", existing.riskScore()));
            return new GateResult(gateTxService.buildCachedResponse(existing.id()), false);
        }

        // Same ID, changed evidence → 409
        log.warn("Evidence conflict for externalEvaluationId={}, assessmentId={}",
                externalEvaluationId, existing.id());
        auditService.record(null, "CI_INTEGRATION", "CI_GATE_EVALUATION_CONFLICT",
                "release_assessment", existing.id(),
                Map.of("externalEvaluationId", externalEvaluationId,
                        "attemptedDecision", eval.attemptedDecision(),
                        "existingDecision", existing.decision()));
        throw new ConflictException(
                "External evaluation ID '" + externalEvaluationId
                + "' already exists with different evidence. "
                + "Use a new externalEvaluationId to record a fresh evaluation.");
    }

    /**
     * Reports whether the exception chain is exactly the V14 idempotency unique
     * index violation — identified via the PostgreSQL driver's structured server
     * error, never via message-text matching.
     */
    static boolean isIdempotencyConflict(DataIntegrityViolationException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof PSQLException psql) {
                ServerErrorMessage serverError = psql.getServerErrorMessage();
                return serverError != null
                        && ReleaseGateTransactionService.IDEMPOTENCY_INDEX
                                .equals(serverError.getConstraint());
            }
        }
        return false;
    }

    private ReleaseAssessmentResponse toResponse(ReleaseAssessment a) {
        List<ApprovalResponse> approvals = approvalRepo.findByAssessmentId(a.getId())
                .stream()
                .map(ap -> new ApprovalResponse(ap.getId(), ap.getApproverId(), ap.getDecision(),
                        ap.getJustification(), ap.getApprovedAt(), ap.getCreatedAt()))
                .toList();
        List<AuditEventResponse> audit = auditService.getForEntity("release_assessment", a.getId());
        return new ReleaseAssessmentResponse(
                a.getId(), a.getApplication().getId(), a.getApplication().getName(),
                a.getPipelineRun().getId(), a.getArtifactDigest(),
                a.getRiskScore(), a.getDecision(), a.getPolicyVersion(),
                a.getAssessmentStatus(), a.getHardBlockReasons(), a.getScoreBreakdown(),
                a.getEvidenceSnapshot(), a.getRequestedBy(), a.getAssessedAt(), a.getCreatedAt(),
                approvals, audit);
    }

    @SuppressWarnings("unchecked")
    private List<String> parseStringList(String json) {
        try {
            if (json == null) return List.of();
            List<Object> list = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, List.class);
            return list.stream().map(Object::toString).toList();
        } catch (Exception e) { return List.of(); }
    }
}
