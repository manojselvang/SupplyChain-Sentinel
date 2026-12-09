package com.supplychainsentinel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.supplychainsentinel.dto.CiReleaseGateResponse;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.exception.AuthException;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Transactional core for the CI release gate, following the V12/V13 pattern.
 *
 * <p>The orchestrator ({@link ReleaseAssessmentService#evaluateReleaseGate})
 * runs WITHOUT its own transaction and calls these methods through the Spring
 * proxy (this is a separate bean — self-invocation cannot bypass the
 * transactional annotations). Each method therefore runs in its own
 * transaction, and loads the Application and PipelineRun by identifier
 * inside that transaction.
 *
 * <p>Snapshot consistency: evidence-reading and creation transactions use
 * PostgreSQL {@code REPEATABLE_READ} isolation, so every evidence query
 * contributing to one fingerprint — SBOM documents, verifications, security
 * scans, active findings, accepted findings — reads from a single database
 * snapshot. No individual evidence query runs in its own {@code REQUIRES_NEW}
 * transaction.
 */
@Service
public class ReleaseGateTransactionService {

    /**
     * PostgreSQL name of the V14 idempotency unique index.
     * (V14__release_gate_idempotency.sql: uq_release_assessment_evaluation_id)
     */
    static final String IDEMPOTENCY_INDEX = "uq_release_assessment_evaluation_id";

    private final ReleaseAssessmentRepository assessmentRepo;
    private final ReleaseApprovalRepository approvalRepo;
    private final ApplicationRepository applicationRepository;
    private final PipelineRunRepository pipelineRunRepository;
    private final AuditService auditService;
    private final ReleaseRiskPolicy policy;
    private final SbomDocumentRepository sbomRepo;
    private final ObjectMapper canonicalMapper;

    public ReleaseGateTransactionService(
            ReleaseAssessmentRepository assessmentRepo,
            ReleaseApprovalRepository approvalRepo,
            ApplicationRepository applicationRepository,
            PipelineRunRepository pipelineRunRepository,
            AuditService auditService,
            ReleaseRiskPolicy policy,
            SbomDocumentRepository sbomRepo,
            ObjectMapper objectMapper) {
        this.assessmentRepo = assessmentRepo;
        this.approvalRepo = approvalRepo;
        this.applicationRepository = applicationRepository;
        this.pipelineRunRepository = pipelineRunRepository;
        this.auditService = auditService;
        this.policy = policy;
        this.sbomRepo = sbomRepo;

        // ObjectMapper configured for deterministic canonical JSON serialization:
        // recursively sorted object keys, no indentation.
        this.canonicalMapper = objectMapper.copy();
        this.canonicalMapper.configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.canonicalMapper.configure(SerializationFeature.INDENT_OUTPUT, false);
    }

    // ── Internal entity resolution (inside the caller's transaction) ──

    /**
     * Loads the application by key, or throws 404. Callers must be inside
     * the transaction that will read the evidence.
     */
    private InventoryApplication loadApplication(String applicationKey) {
        return applicationRepository.findByApplicationKey(applicationKey)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Unknown application key: " + applicationKey));
    }

    /**
     * Loads the pipeline run by ID and validates it belongs to the given
     * application, or throws 404/400. Callers must be inside the transaction
     * that will read the evidence.
     */
    private PipelineRun loadOwnedRun(InventoryApplication app, UUID pipelineRunId) {
        PipelineRun run = pipelineRunRepository.findById(pipelineRunId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Pipeline run not found: " + pipelineRunId));
        if (!run.getApplication().getId().equals(app.getId())) {
            throw new AuthException(
                    "Pipeline run does not belong to application " + app.getApplicationKey(),
                    HttpStatus.BAD_REQUEST);
        }
        return run;
    }

    // ── Idempotency lookup ────────────────────────────────────

    /**
     * Detached-safe summary of an existing assessment. The orchestrator never
     * touches the entity after this read-only transaction closes.
     */
    public record ExistingSummary(
            UUID id,
            String evidenceFingerprint,
            String decision,
            int riskScore) {}

    /**
     * Looks up an existing assessment by evaluation identity. Runs in a
     * read-only transaction; loads the application by key inside it.
     */
    @Transactional(readOnly = true)
    public Optional<ExistingSummary> findExisting(
            String applicationKey, UUID pipelineRunId, String externalEvaluationId) {
        InventoryApplication app = loadApplication(applicationKey);
        return assessmentRepo.findExistingByEvaluationId(
                        app.getId(), pipelineRunId, externalEvaluationId)
                .map(a -> new ExistingSummary(
                        a.getId(), a.getEvidenceFingerprint(), a.getDecision(), a.getRiskScore()));
    }

    /**
     * Builds a full gate response from the persisted record inside a
     * read-only transaction so all fields are initialized. The record's
     * hard-block reasons are validated strictly: malformed persisted JSON
     * fails the request rather than silently returning an empty list.
     */
    @Transactional(readOnly = true)
    public CiReleaseGateResponse buildCachedResponse(UUID assessmentId) {
        ReleaseAssessment a = assessmentRepo.findById(assessmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Assessment not found: " + assessmentId));
        List<String> blocks = parseStringList(a.getHardBlockReasons());
        String summary = "Risk score: " + a.getRiskScore() + " → " + a.getDecision()
                + (blocks.isEmpty() ? "" : " | Blocked: " + String.join(", ", blocks));
        return new CiReleaseGateResponse(a.getId(), a.getDecision(), a.getRiskScore(), blocks, summary);
    }

    // ── Evidence evaluation ───────────────────────────────────

    /**
     * Result of evaluating the CURRENT evidence for a (application, run)
     * pair. Carries the fingerprint and the decision the current evidence
     * would produce — no entities cross the transaction boundary.
     */
    public record FingerprintEvaluation(String fingerprint, String attemptedDecision) {}

    /**
     * Reads ALL evidence for the given (application, run) in a single
     * REPEATABLE READ transaction, evaluates the policy, and computes the
     * evidence fingerprint. Used by the retry/recovery path so the comparison
     * against a stored fingerprint uses the same consistent-snapshot
     * semantics as creation.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FingerprintEvaluation evaluateCurrentEvidence(
            String applicationKey, UUID pipelineRunId) {
        InventoryApplication app = loadApplication(applicationKey);
        PipelineRun run = loadOwnedRun(app, pipelineRunId);

        SbomEvidence sbomEvidence = collectSbomEvidence(app.getId(), run.getId(),
                run.getArtifactDigest());
        ReleaseRiskPolicy.AssessmentResult result =
                policy.evaluate(app, run, sbomEvidence.selectedDocument());
        String fingerprint = computeFingerprint(app, run, result, sbomEvidence);
        return new FingerprintEvaluation(fingerprint, result.decision());
    }

    // ── Assessment creation ───────────────────────────────────

    /**
     * Result record carrying the new assessment's gate response and the
     * evidence fingerprint. No entities leak to the orchestrator.
     */
    public record CreationResult(CiReleaseGateResponse response, String fingerprint) {}

    /**
     * Loads the application and pipeline run by identifier, reads all
     * evidence, evaluates the policy, persists a new immutable assessment,
     * and emits the CI_GATE_EVALUATED audit event — all in a single
     * REPEATABLE READ transaction so every contributing evidence query
     * shares one snapshot.
     *
     * <p>The flush after save surfaces the unique-index violation from a
     * concurrent duplicate inside this transaction, where the orchestrator
     * can catch it without a rollback-only outer transaction.
     *
     * <p>Approvals: every new assessment starts at PENDING_APPROVAL or
     * BLOCKED. No approval from any previous assessment is inherited.
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public CreationResult createAssessment(
            String applicationKey, UUID pipelineRunId, String externalEvaluationId) {

        InventoryApplication app = loadApplication(applicationKey);
        PipelineRun run = loadOwnedRun(app, pipelineRunId);

        // Deterministic SBOM evidence (newest-ingest first; the selected
        // entity is carried directly — no re-resolution by ID)
        SbomEvidence sbomEvidence = collectSbomEvidence(app.getId(), run.getId(),
                run.getArtifactDigest());

        // Evaluate risk policy with the pre-selected authoritative SBOM
        ReleaseRiskPolicy.AssessmentResult result =
                policy.evaluate(app, run, sbomEvidence.selectedDocument());

        // Build evidence snapshot from policy output + deterministic SBOM manifest
        String augmentedEvidence = buildEvidenceSnapshot(result.evidenceSnapshotJson(), sbomEvidence);

        // Compute evidence fingerprint
        String fingerprint = computeFingerprint(app, run, result, sbomEvidence);

        // Persist immutable assessment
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
        assessment.setEvidenceSnapshot(augmentedEvidence);
        assessment.setRequestedBy("CI_INTEGRATION");
        assessment.setAssessedAt(Instant.now());
        assessment.setExternalEvaluationId(externalEvaluationId);
        assessment.setEvidenceFingerprint(fingerprint);
        assessmentRepo.save(assessment);
        assessmentRepo.flush(); // surfaces uq_release_assessment_evaluation_id violation here

        // Audit: REQUIRES_NEW in AuditService commits independently
        auditService.record(null, "CI_INTEGRATION", "CI_GATE_EVALUATED",
                "release_assessment", assessment.getId(),
                Map.of("decision", result.decision(),
                        "riskScore", result.riskScore(),
                        "pipelineRunId", run.getId().toString(),
                        "externalEvaluationId", externalEvaluationId));

        List<String> blocks = parseStringList(result.hardBlockReasonsJson());
        String summary = "Risk score: " + result.riskScore() + " → " + result.decision()
                + (blocks.isEmpty() ? "" : " | Blocked: " + String.join(", ", blocks));

        return new CreationResult(
                new CiReleaseGateResponse(assessment.getId(), result.decision(),
                        result.riskScore(), blocks, summary),
                fingerprint);
    }

    // ── Fingerprint ───────────────────────────────────────────

    /**
     * Computes a deterministic SHA-256 fingerprint over all mutable policy
     * inputs that can affect the hard-block decision, risk score, or evidence
     * snapshot. Every required input field is validated strictly — missing
     * or mistyped values never default to false/zero, and fractional or
     * out-of-range numbers are rejected rather than truncated.
     *
     * <p>Serialization uses ORDER_MAP_ENTRIES_BY_KEYS (recursive sorted-key
     * JSON) with INDENT_OUTPUT=false. findingsBySeverity uses a TreeMap so
     * the JSON key order is independent of database result ordering.
     */
    public String computeFingerprint(
            InventoryApplication app,
            PipelineRun run,
            ReleaseRiskPolicy.AssessmentResult result,
            SbomEvidence sbomEvidence) {

        Map<String, Integer> findingsBySeverity =
                extractFindingsBySeverity(result.scoreBreakdownJson());
        Map<String, Object> evidenceMap = parseEvidenceMap(result.evidenceSnapshotJson());
        boolean hasSbom           = requiredBoolean(evidenceMap, "hasSbom");
        boolean hasVerification   = requiredBoolean(evidenceMap, "hasCosignVerification");
        boolean hasScan           = requiredBoolean(evidenceMap, "hasSecurityScan");
        int activeFindingsCount   = requiredInt(evidenceMap, "activeFindingsCount");
        int criticalFindings      = requiredInt(evidenceMap, "criticalFindings");
        int acceptedFindingsCount = requiredInt(evidenceMap, "acceptedFindingsCount");

        Map<String, Object> fp = new LinkedHashMap<>();
        fp.put("policyVersion",               result.policyVersion());
        fp.put("artifactDigest",              run.getArtifactDigest());
        fp.put("pipelineStatus",              run.getStatus());
        fp.put("applicationCriticality",     app.getCriticality());
        fp.put("internetFacing",             app.isInternetFacing());
        fp.put("hasSbom",                    hasSbom);
        fp.put("sbomDocumentCount",          sbomEvidence.documentCount());
        fp.put("selectedSbomComponentCount", sbomEvidence.selectedComponentCount());
        fp.put("sbomDocumentHashes",         sbomEvidence.sortedHashes());
        fp.put("hasVerification",            hasVerification);
        fp.put("hasScan",                    hasScan);
        fp.put("activeFindingsCount",        activeFindingsCount);
        fp.put("criticalFindings",           criticalFindings);
        fp.put("findingsBySeverity",         new TreeMap<>(findingsBySeverity));
        fp.put("acceptedFindingsCount",      acceptedFindingsCount);

        try {
            String canonicalJson = canonicalMapper.writeValueAsString(fp);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return String.format("%064x", new BigInteger(1, hash));
        } catch (NoSuchAlgorithmException | JsonProcessingException e) {
            throw new IllegalStateException("Failed to compute evidence fingerprint", e);
        }
    }

    // ── SBOM evidence ─────────────────────────────────────────

    /**
     * Collects the ordered set of SBOM documents matching (app, run, digest).
     * The first element is the most recently ingested document, carried as a
     * full entity — it is the authoritative source for componentCount, and
     * policy evaluation, evidence snapshot and fingerprint all consume the
     * same instance. No second resolution by ID is performed, so a previously
     * selected document can never silently degrade to null.
     */
    public SbomEvidence collectSbomEvidence(UUID appId, UUID runId, String digest) {
        if (digest == null || digest.isBlank()) {
            return new SbomEvidence(0, null, List.of());
        }
        List<SbomDocument> docs = sbomRepo.findByAppRunDigestOrdered(appId, runId, digest);
        if (docs.isEmpty()) {
            return new SbomEvidence(0, null, List.of());
        }
        SbomDocument selected = docs.get(0); // newest by ingestedAt DESC, id DESC
        List<String> sortedHashes = docs.stream()
                .map(SbomDocument::getDocumentSha256)
                .sorted()
                .collect(Collectors.toList());
        return new SbomEvidence(docs.size(), selected, sortedHashes);
    }

    /**
     * Immutable value carrying auditable SBOM evidence for a single
     * evaluation. The selected document is carried as the full entity,
     * or null when no SBOM matches.
     */
    public record SbomEvidence(
            int documentCount,
            SbomDocument selectedDocument,
            List<String> sortedHashes) {

        public int selectedComponentCount() {
            return selectedDocument != null ? selectedDocument.getComponentCount() : 0;
        }

        public UUID selectedDocumentId() {
            return selectedDocument != null ? selectedDocument.getId() : null;
        }

        public String selectedDocumentSha256() {
            return selectedDocument != null ? selectedDocument.getDocumentSha256() : null;
        }
    }

    // ── Helpers ───────────────────────────────────────────────

    /**
     * Builds the final evidence snapshot from policy output and the
     * deterministic SBOM manifest. Throws {@link IllegalStateException}
     * if parsing or serialization fails — the caller's transaction must
     * roll back and no assessment may be persisted with incomplete evidence.
     */
    public String buildEvidenceSnapshot(String existingJson, SbomEvidence sbomEvidence) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = new LinkedHashMap<>(
                    canonicalMapper.readValue(existingJson, LinkedHashMap.class));
            map.put("sbomComponentCount",         sbomEvidence.selectedComponentCount());
            map.put("sbomDocumentCount",          sbomEvidence.documentCount());
            map.put("sbomDocumentHashes",         sbomEvidence.sortedHashes());
            if (sbomEvidence.selectedDocumentId() != null) {
                map.put("sbomSelectedDocumentId",    sbomEvidence.selectedDocumentId().toString());
            }
            if (sbomEvidence.selectedDocumentSha256() != null) {
                map.put("sbomSelectedDocumentSha256", sbomEvidence.selectedDocumentSha256());
            }
            return canonicalMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to build evidence snapshot: " + e.getMessage(), e);
        }
    }

    /**
     * Extracts findingsBySeverity into a {@link TreeMap} (sorted keys) so the
     * fingerprint is independent of database result ordering.
     *
     * <p>Strict: the {@code findingsBySeverity} key must be present as a
     * JSON object; every entry must be String → integral number within the
     * int range. Fractional values (e.g. 1.5) and out-of-range numbers are
     * rejected — never silently truncated via {@code Number.intValue()}.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Integer> extractFindingsBySeverity(String scoreBreakdownJson) {
        Map<String, Object> breakdown;
        try {
            breakdown = canonicalMapper.readValue(scoreBreakdownJson, LinkedHashMap.class);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to parse score breakdown JSON: " + e.getMessage(), e);
        }
        Object raw = breakdown.get("findingsBySeverity");
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalStateException(
                    "Score breakdown is missing the required 'findingsBySeverity' object: "
                            + scoreBreakdownJson);
        }
        Map<String, Integer> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : m.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                throw new IllegalStateException(
                        "findingsBySeverity contains a non-string key: " + entry.getKey());
            }
            result.put((String) entry.getKey(), strictIntValue(entry.getValue(), "findingsBySeverity[" + entry.getKey() + "]"));
        }
        return result;
    }

    /**
     * Parses the evidence JSON map. Throws on malformed JSON.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseEvidenceMap(String evidenceJson) {
        try {
            return canonicalMapper.readValue(evidenceJson, LinkedHashMap.class);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to parse evidence snapshot JSON: " + e.getMessage(), e);
        }
    }

    /** Required boolean field — never silently defaults. */
    private static boolean requiredBoolean(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalStateException(
                    "Evidence snapshot is missing required boolean '" + key
                            + "' or has an unexpected type: " + v);
        }
        return b;
    }

    /** Required integer field — never silently defaults. */
    private static int requiredInt(Map<String, Object> map, String key) {
        return strictIntValue(map.get(key), key);
    }

    /**
     * Converts a JSON value to an int under strict rules: only
     * {@link Integer}, or a {@link Long} within the int range, are accepted.
     * Fractional numbers (Double/Float), other Number types, null, and
     * non-numeric types are rejected — never truncated.
     */
    private static int strictIntValue(Object v, String what) {
        if (v instanceof Integer i) {
            return i;
        }
        if (v instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalStateException(
                        what + " is out of the supported int range: " + l);
            }
            return l.intValue();
        }
        throw new IllegalStateException(
                what + " must be an integral number, but was: " + v);
    }

    /**
     * Parses a persisted JSON array of strings. A null value is a legitimate
     * empty (nullable JSONB column on historical rows) and yields an empty
     * list. Malformed JSON, a non-array value, or any non-string element
     * throws {@link IllegalStateException} — a cached BLOCK response must
     * never silently lose its hard-block reasons.
     */
    @SuppressWarnings("unchecked")
    private List<String> parseStringList(String json) {
        if (json == null) return List.of();
        List<Object> list;
        try {
            list = canonicalMapper.readValue(json, List.class);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Persisted hard-block reasons JSON is malformed: " + json, e);
        }
        List<String> result = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String s)) {
                throw new IllegalStateException(
                        "Persisted hard-block reasons contains a non-string element: " + element);
            }
            result.add(s);
        }
        return result;
    }
}
