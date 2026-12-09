
package com.supplychainsentinel.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.repository.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class ReleaseRiskPolicy {

    public static final String POLICY_VERSION = "SCS-RELEASE-POLICY-V1";
    static final int SCORE_CAP = 100;

    private final SecurityFindingRepository findingRepo;
    private final SbomDocumentRepository sbomRepo;
    private final ArtifactVerificationRepository verificationRepo;
    private final SecurityScanRepository scanRepo;
    private final ObjectMapper objectMapper;

    public ReleaseRiskPolicy(
            SecurityFindingRepository findingRepo,
            SbomDocumentRepository sbomRepo,
            ArtifactVerificationRepository verificationRepo,
            SecurityScanRepository scanRepo,
            ObjectMapper objectMapper) {
        this.findingRepo = findingRepo;
        this.sbomRepo = sbomRepo;
        this.verificationRepo = verificationRepo;
        this.scanRepo = scanRepo;
        this.objectMapper = objectMapper;
    }

    // ── Public entry points ───────────────────────────────────

    /**
     * Evaluate using internally chosen SBOM (unordered query, legacy path
     * for manual assessment creation where no deterministic selection exists).
     */
    public AssessmentResult evaluate(InventoryApplication app, PipelineRun run) {
        return evaluate(app, run, null);
    }

    /**
     * Evaluate with a caller-supplied pre-selected SBOM document.
     * When {@code selectedSbom} is non-null its componentCount is used directly
     * and no additional SBOM query is issued. When null the legacy query runs.
     */
    public AssessmentResult evaluate(InventoryApplication app, PipelineRun run,
                                      SbomDocument selectedSbom) {

        UUID appId = app.getId();
        UUID runId = run.getId();
        String digest = run.getArtifactDigest();

        List<String> hardBlocks = new ArrayList<>();
        Map<String, Object> breakdown = new LinkedHashMap<>();
        Map<String, Object> evidence = new LinkedHashMap<>();

        // ── 1. Hard-block gates ────────────────────────────────

        // Gate 1: Pipeline must be SUCCESS
        if (!"SUCCESS".equals(run.getStatus())) {
            hardBlocks.add("PIPELINE_NOT_SUCCESSFUL: status=" + run.getStatus());
        }

        // Gate 2: Artifact digest must exist
        boolean hasDigest = digest != null && !digest.isBlank();
        if (!hasDigest) {
            hardBlocks.add("MISSING_ARTIFACT_DIGEST");
        }

        evidence.put("artifactDigest", digest);
        evidence.put("pipelineStatus", run.getStatus());

        // Gate 3: SBOM must exist for this exact run and digest
        boolean hasSbom = false;
        int sbomComponents = 0;

        if (hasDigest) {
            if (selectedSbom != null) {
                // Authoritative document provided by caller — use it directly
                hasSbom = true;
                sbomComponents = selectedSbom.getComponentCount();
            } else {
                // Legacy path: unordered query (manual assessments)
                Specification<SbomDocument> sbomSpec = (root, q, cb) ->
                        cb.and(
                                cb.equal(root.get("application").get("id"), appId),
                                cb.equal(root.get("pipelineRun").get("id"), runId),
                                cb.equal(root.get("artifactDigest"), digest)
                        );
                var sbomList = sbomRepo.findAll(sbomSpec);
                hasSbom = !sbomList.isEmpty();
                if (hasSbom) {
                    sbomComponents = sbomList.get(0).getComponentCount();
                }
            }

            if (!hasSbom) {
                hardBlocks.add("NO_SBOM_FOR_ARTIFACT");
            }
        }

        evidence.put("hasSbom", hasSbom);
        evidence.put("sbomComponentCount", sbomComponents);

        // Gate 4: Successful Cosign verification must exist for this digest
        boolean hasVerification = false;

        if (hasDigest) {
            Specification<ArtifactVerification> avSpec = (root, q, cb) ->
                    cb.and(
                            cb.equal(root.get("application").get("id"), appId),
                            cb.equal(root.get("artifactDigest"), digest),
                            cb.equal(root.get("verificationStatus"), "VERIFIED")
                    );
            hasVerification = !verificationRepo.findAll(avSpec).isEmpty();
            if (!hasVerification) {
                hardBlocks.add("NO_VERIFIED_COSIGN_FOR_DIGEST");
            }
        }

        evidence.put("hasCosignVerification", hasVerification);

        // Gate 5: A successful security scan must exist for this exact artifact.
        boolean hasScan = false;

        if (hasDigest) {
            Specification<SecurityScan> scanSpec = (root, q, cb) ->
                    cb.and(
                            cb.equal(root.get("application").get("id"), appId),
                            cb.equal(root.get("pipelineRun").get("id"), runId),
                            cb.equal(root.get("scanStatus"), "SUCCEEDED"),
                            cb.equal(root.get("artifactDigest"), digest)
                    );
            hasScan = !scanRepo.findAll(scanSpec).isEmpty();
        }

        if (!hasScan) {
            hardBlocks.add("NO_SUCCESSFUL_SECURITY_SCAN_FOR_ARTIFACT");
        }

        evidence.put("hasSecurityScan", hasScan);

        // ── 2. Gather active findings ──────────────────────────

        Specification<SecurityFinding> findingSpec = (root, q, cb) -> {
            List<jakarta.persistence.criteria.Predicate> p = new ArrayList<>();
            p.add(cb.equal(root.get("application").get("id"), appId));
            p.add(root.get("status").in("OPEN", "ACKNOWLEDGED"));
            return cb.and(p.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };

        List<SecurityFinding> activeFindings = findingRepo.findAll(findingSpec);

        // Gate 6: Any CRITICAL open/acknowledged finding → hard block
        long critCount = activeFindings.stream()
                .filter(f -> "CRITICAL".equals(f.getSeverity()))
                .count();

        if (critCount > 0) {
            hardBlocks.add("ACTIVE_CRITICAL_VULNERABILITIES: count=" + critCount);
        }

        // Count accepted findings separately
        long acceptedCount = findingRepo.findAll((root, q, cb) ->
                cb.and(
                        cb.equal(root.get("application").get("id"), appId),
                        cb.equal(root.get("status"), "ACCEPTED")
                )).size();

        // ── 3. Score calculation ───────────────────────────────

        int critPoints = switch (app.getCriticality()) {
            case "CRITICAL" -> 20;
            case "HIGH" -> 15;
            case "MEDIUM" -> 10;
            default -> 5;
        };

        breakdown.put("criticalityPoints", critPoints);
        breakdown.put("applicationCriticality", app.getCriticality());

        int exposurePoints = app.isInternetFacing() ? 10 : 0;
        breakdown.put("internetFacingPoints", exposurePoints);

        int vulnPoints = 0;

        // TreeMap: alphabetical key order, independent of database result ordering
        Map<String, Integer> sevCounts = new TreeMap<>();

        Map<String, Integer> sevWeights = Map.of(
                "CRITICAL", 30,
                "HIGH", 15,
                "MEDIUM", 5,
                "LOW", 1,
                "INFO", 0,
                "UNKNOWN", 0
        );

        for (SecurityFinding f : activeFindings) {
            int weight = sevWeights.getOrDefault(f.getSeverity(), 0);
            vulnPoints += weight;
            sevCounts.merge(f.getSeverity(), 1, Integer::sum);
        }

        breakdown.put("vulnerabilityPoints", vulnPoints);
        breakdown.put("findingsBySeverity", sevCounts);

        int totalScore = Math.min(critPoints + exposurePoints + vulnPoints, SCORE_CAP);
        breakdown.put("totalScore", totalScore);

        evidence.put("activeFindingsCount", activeFindings.size());
        evidence.put("acceptedFindingsCount", (int) acceptedCount);
        evidence.put("criticalFindings", (int) critCount);

        // ── 4. Decision ────────────────────────────────────────

        String decision;
        if (!hardBlocks.isEmpty()) {
            decision = "BLOCK";
        } else if (totalScore >= 50) {
            decision = "BLOCK";
        } else if (totalScore >= 25) {
            decision = "WARN";
        } else {
            decision = "PASS";
        }

        String initialStatus = switch (decision) {
            case "BLOCK" -> "BLOCKED";
            case "PASS" -> "PENDING_APPROVAL";
            default -> "PENDING_APPROVAL";
        };

        try {
            return new AssessmentResult(
                    totalScore,
                    decision,
                    initialStatus,
                    POLICY_VERSION,
                    objectMapper.writeValueAsString(hardBlocks),
                    objectMapper.writeValueAsString(breakdown),
                    objectMapper.writeValueAsString(evidence)
            );
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialise assessment result", e);
        }
    }

    // ── Result record ─────────────────────────────────────────

    public record AssessmentResult(
            int riskScore,
            String decision,
            String initialStatus,
            String policyVersion,
            String hardBlockReasonsJson,
            String scoreBreakdownJson,
            String evidenceSnapshotJson
    ) {}
}
