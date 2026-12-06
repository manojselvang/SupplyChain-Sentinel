package com.supplychainsentinel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.supplychainsentinel.dto.SecurityScanIngestionRequest;
import com.supplychainsentinel.dto.SecurityScanResponse;
import com.supplychainsentinel.dto.SecurityFindingResponse;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.mapper.SecurityFindingMapper;
import com.supplychainsentinel.repository.*;
import com.supplychainsentinel.service.scanner.NormalizedFinding;
import com.supplychainsentinel.service.scanner.ScannerParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/**
 * Transactional core for security scan ingestion.
 *
 * All database work for a single scan submission happens here inside one
 * transaction, so scan, findings and junction rows are written atomically.
 * SecurityFindingService.ingestScan orchestrates WITHOUT a transaction and
 * calls these methods through the Spring proxy, which guarantees each one
 * gets its own transaction. The flush at the end of createScan makes unique
 * constraint violations from concurrent duplicates surface inside the
 * method, where the orchestrator can catch DataIntegrityViolationException
 * and respond 200 (identical evidence) or 409 (conflicting evidence).
 */
@Service
public class SecurityScanTransactionService {

    private static final Logger log = LoggerFactory.getLogger(SecurityScanTransactionService.class);

    private final SecurityFindingRepository findingRepository;
    private final SecurityScanRepository scanRepository;
    private final SecurityScanFindingRepository scanFindingRepository;
    private final ApplicationRepository applicationRepository;
    private final PipelineRunRepository pipelineRunRepository;
    private final Map<String, ScannerParser> parsers;
    private final ObjectMapper objectMapper;

    public SecurityScanTransactionService(
            SecurityFindingRepository findingRepository,
            SecurityScanRepository scanRepository,
            SecurityScanFindingRepository scanFindingRepository,
            ApplicationRepository applicationRepository,
            PipelineRunRepository pipelineRunRepository,
            List<ScannerParser> parserList,
            ObjectMapper objectMapper
    ) {
        this.findingRepository = findingRepository;
        this.scanRepository = scanRepository;
        this.scanFindingRepository = scanFindingRepository;
        this.applicationRepository = applicationRepository;
        this.pipelineRunRepository = pipelineRunRepository;

        this.parsers = new HashMap<>();
        parserList.forEach(p -> this.parsers.put(p.reportFormat(), p));
        
        // Configure ObjectMapper for deterministic JSON serialization
        this.objectMapper = objectMapper.copy();
        this.objectMapper.configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.objectMapper.configure(SerializationFeature.INDENT_OUTPUT, false);
    }

    // Getters for orchestration service access
    public ApplicationRepository getApplicationRepository() {
        return applicationRepository;
    }

    public SecurityFindingRepository getFindingRepository() {
        return findingRepository;
    }

    /**
     * Loads an existing scan by idempotency key inside a read-only transaction.
     * The application is fetch-joined so callers may read it after return.
     * Only the id and fingerprint fields are safe to use on the detached result.
     */
    @Transactional(readOnly = true)
    public Optional<SecurityScan> findExistingScan(UUID applicationId, String scanner, String externalScanId) {
        return scanRepository.findExistingByIdempotencyKey(applicationId, scanner, externalScanId);
    }

    /**
     * Reconstructs the response from an existing scan record inside a
     * read-only transaction, so all lazy associations can be initialized.
     * Findings are fetched through the junction table to return only the
     * findings of this specific scan.
     */
    @Transactional(readOnly = true)
    public SecurityScanResponse buildCachedResponse(UUID scanId) {
        SecurityScan scan = scanRepository.findByIdWithAssociations(scanId)
                .orElseThrow(() -> new ResourceNotFoundException("Scan not found: " + scanId));

        List<SecurityFinding> findings = scanFindingRepository.findFindingsByScanId(scanId);

        List<SecurityFindingResponse> responses = findings.stream()
                .map(SecurityFindingMapper::toDto)
                .toList();

        int totalFindings = scan.getNewFindingsCount() + scan.getUpdatedFindingsCount();

        return new SecurityScanResponse(
                scan.getId(),
                scan.getApplication().getId(),
                scan.getApplication().getName(),
                scan.getPipelineRun() != null ? scan.getPipelineRun().getId() : null,
                scan.getScanner(),
                scan.getReportFormat(),
                scan.getScanTimestamp(),
                totalFindings,
                scan.getNewFindingsCount(),
                scan.getUpdatedFindingsCount(),
                responses
        );
    }

    /**
     * Creates a new scan with atomic guarantees.
     * Runs in its own transaction when called from the non-transactional
     * orchestrator (SecurityFindingService.ingestScan). If it throws, the
     * entire operation rolls back. The flush at the end surfaces unique
     * constraint violations from concurrent duplicates inside this method,
     * where the orchestrator can catch them.
     */
    @Transactional
    public SecurityScanResponse createScan(SecurityScanIngestionRequest request, String fingerprint) {
        // Resolve application
        InventoryApplication app = applicationRepository
                .findByApplicationKey(request.applicationKey())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Unknown application key: " + request.applicationKey()));

        // Optionally resolve pipeline run
        PipelineRun pipelineRun = resolvePipelineRun(request, app);

        // Validate scanner execution status
        boolean scanSucceeded = validateScanStatus(request);

        // Parse findings only when the scanner completed successfully
        List<NormalizedFinding> normalized = new ArrayList<>();
        if (scanSucceeded) {
            normalized = parseFindings(request, app);
        }

        // Persist scan execution evidence
        SecurityScan scan = new SecurityScan();
        scan.setApplication(app);
        scan.setPipelineRun(pipelineRun);
        scan.setScanner(request.scanner());
        scan.setExternalScanId(request.externalScanId());
        scan.setRequestFingerprint(fingerprint);
        scan.setReportFormat(request.reportFormat());
        scan.setArtifactDigest(request.artifactDigest());
        scan.setScanStatus(request.scanStatus());
        scan.setScanTimestamp(request.scanTimestamp());

        scan = scanRepository.save(scan);

        // Upsert findings and create junction records - use explicit new/updated classification
        int newCount = 0;
        int updatedCount = 0;
        List<SecurityFindingResponse> responses = new ArrayList<>();

        for (NormalizedFinding nf : normalized) {
            UpsertResult result = upsertFindingWithClassification(app, pipelineRun, nf, request.scanTimestamp());
            SecurityFinding finding = result.finding();
            
            if (result.isNew()) {
                newCount++;
            } else {
                updatedCount++;
            }

            // Create scan-to-finding junction record for historical traceability
            if (!scanFindingRepository.existsByScanIdAndFindingId(scan.getId(), finding.getId())) {
                SecurityScanFinding junction = new SecurityScanFinding();
                junction.setScanId(scan.getId());
                junction.setFindingId(finding.getId());
                scanFindingRepository.save(junction);
            }

            responses.add(SecurityFindingMapper.toDto(finding));
        }

        // Update scan with actual counts
        scan.setNewFindingsCount(newCount);
        scan.setUpdatedFindingsCount(updatedCount);
        scanRepository.save(scan);
        scanRepository.flush();

        log.info("Created new scan {} for app {} scanner {} externalId {}",
                scan.getId(), app.getName(), request.scanner(), request.externalScanId());

        return new SecurityScanResponse(
                scan.getId(),
                app.getId(),
                app.getName(),
                pipelineRun != null ? pipelineRun.getId() : null,
                request.scanner(),
                request.reportFormat(),
                request.scanTimestamp(),
                normalized.size(),
                newCount,
                updatedCount,
                responses
        );
    }

    /**
     * Computes a deterministic SHA-256 fingerprint of the request evidence.
     * Uses Jackson to serialize the request fields (excluding externalScanId) into
     * a canonical JSON structure with alphabetically sorted object keys.
     * 
     * This avoids delimiter-based ambiguity - different field combinations could
     * theoretically produce the same delimited string, but canonical JSON ensures
     * each unique evidence combination produces a unique fingerprint.
     */
    public String computeFingerprint(SecurityScanIngestionRequest request) {
        try {
            // Build a deterministic structure for hashing
            Map<String, Object> fingerprintData = new LinkedHashMap<>();
            fingerprintData.put("applicationKey", request.applicationKey());
            fingerprintData.put("pipelineRunId", request.pipelineRunId() != null ? request.pipelineRunId().toString() : null);
            fingerprintData.put("scanner", request.scanner());
            fingerprintData.put("reportFormat", request.reportFormat());
            fingerprintData.put("artifactDigest", request.artifactDigest());
            fingerprintData.put("scanStatus", request.scanStatus());
            fingerprintData.put("scanTimestamp", request.scanTimestamp().toString());
            
            // Canonicalize the report JSON with sorted keys
            if (request.report() != null && !request.report().isNull() && !request.report().isMissingNode()) {
                JsonNode canonicalReport = sortKeysRecursively(request.report());
                fingerprintData.put("report", objectMapper.readValue(canonicalReport.toString(), Object.class));
            }

            // Serialize to canonical JSON (sorted keys, no indentation)
            String canonicalJson = objectMapper.writeValueAsString(fingerprintData);
            
            // Hash the canonical JSON
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return String.format("%064x", new BigInteger(1, hash));
            
        } catch (NoSuchAlgorithmException | JsonProcessingException e) {
            throw new IllegalStateException("Failed to compute fingerprint", e);
        }
    }

    /**
     * Recursively sorts object keys alphabetically while preserving array order.
     * This ensures that JSON objects with the same content but different property
     * ordering produce identical canonical forms.
     */
    private JsonNode sortKeysRecursively(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> sortedFields = new TreeMap<>();
            node.fields().forEachRemaining(entry -> sortedFields.put(entry.getKey(), sortKeysRecursively(entry.getValue())));
            return objectMapper.valueToTree(sortedFields);
        } else if (node.isArray()) {
            ArrayNode arrayNode = objectMapper.createArrayNode();
            for (JsonNode element : node) {
                arrayNode.add(sortKeysRecursively(element));
            }
            return arrayNode;
        }
        return node;
    }

    private PipelineRun resolvePipelineRun(SecurityScanIngestionRequest request, InventoryApplication app) {
        if (request.pipelineRunId() == null) {
            return null;
        }

        PipelineRun pipelineRun = pipelineRunRepository.findById(request.pipelineRunId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown pipeline run ID: " + request.pipelineRunId()));

        if (!pipelineRun.getApplication().getId().equals(app.getId())) {
            throw new IllegalArgumentException(
                    "Pipeline run does not belong to application " + request.applicationKey());
        }

        return pipelineRun;
    }

    private boolean validateScanStatus(SecurityScanIngestionRequest request) {
        boolean scanSucceeded = "SUCCEEDED".equals(request.scanStatus());

        if (!scanSucceeded && !"FAILED".equals(request.scanStatus())) {
            throw new IllegalArgumentException("scanStatus must be SUCCEEDED or FAILED");
        }

        if (scanSucceeded && (request.report() == null
                || request.report().isNull()
                || request.report().isMissingNode())) {
            throw new IllegalArgumentException(
                    "A report is required when scanStatus is SUCCEEDED");
        }

        return scanSucceeded;
    }

    private List<NormalizedFinding> parseFindings(SecurityScanIngestionRequest request, InventoryApplication app) {
        ScannerParser parser = parsers.get(request.reportFormat());
        if (parser == null) {
            throw new IllegalArgumentException("Unsupported reportFormat: " + request.reportFormat());
        }
        return parser.parse(request.scanner(), request.report(), app.getId());
    }

    /**
     * Upserts a finding and explicitly reports whether a new finding was created.
     * This allows accurate newFindingsCount vs updatedFindingsCount calculation
     * regardless of whether firstSeen happens to equal scanTimestamp.
     *
     * Called internally from createScan(), so it simply joins that method's
     * transaction - which is what atomicity requires.
     */
    public UpsertResult upsertFindingWithClassification(InventoryApplication app, PipelineRun pipelineRun,
                                                         NormalizedFinding nf, Instant scanTimestamp) {
        Optional<SecurityFinding> existing = findingRepository.findByApplicationIdAndFingerprint(
                app.getId(), nf.fingerprint());

        SecurityFinding finding;
        boolean isNew;

        if (existing.isPresent()) {
            // Update existing finding - preserve firstSeen and status
            isNew = false;
            finding = existing.get();
            finding.setLastSeen(scanTimestamp);
            finding.setScanner(nf.scanner());

            if (nf.fixedVersion() != null) {
                finding.setFixedVersion(nf.fixedVersion());
            }
            if (nf.remediationUrl() != null) {
                finding.setRemediationUrl(nf.remediationUrl());
            }
            if (nf.affectedLocation() != null) {
                finding.setAffectedLocation(nf.affectedLocation());
            }
            if (pipelineRun != null) {
                finding.setPipelineRun(pipelineRun);
            }
        } else {
            // Create new finding
            isNew = true;
            finding = new SecurityFinding();
            finding.setApplication(app);
            finding.setPipelineRun(pipelineRun);
            finding.setFingerprint(nf.fingerprint());
            finding.setScanner(nf.scanner());
            finding.setVulnerabilityId(nf.vulnerabilityId());
            finding.setRuleId(nf.ruleId());
            finding.setTitle(nf.title());
            finding.setDescription(nf.description());
            finding.setSeverity(nf.severity());
            finding.setAffectedPackage(nf.affectedPackage());
            finding.setInstalledVersion(nf.installedVersion());
            finding.setFixedVersion(nf.fixedVersion());
            finding.setAffectedLocation(nf.affectedLocation());
            finding.setRemediationUrl(nf.remediationUrl());
            finding.setStatus("OPEN");
            finding.setFirstSeen(scanTimestamp);
            finding.setLastSeen(scanTimestamp);
        }

        return new UpsertResult(findingRepository.save(finding), isNew);
    }

    /**
     * Result of upsert operation with explicit new/updated classification.
     */
    public record UpsertResult(SecurityFinding finding, boolean isNew) {}
}