package com.supplychainsentinel.service;

import com.supplychainsentinel.dto.ArtifactVerificationIngestionRequest;
import com.supplychainsentinel.dto.ArtifactVerificationResponse;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.exception.AuthException;
import com.supplychainsentinel.exception.ConflictException;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.repository.ArtifactVerificationRepository;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates CI-reported Cosign verification ingestion with idempotency,
 * following the V12 security-scan pattern.
 *
 * <p>This class deliberately runs ingestVerification WITHOUT a transaction.
 * Each unit of work (lookup, creation, cached-response build) runs in its
 * own transaction on {@link ArtifactVerificationTransactionService}, invoked
 * through the Spring proxy. A unique constraint violation inside
 * createVerification's transaction rolls back only that transaction; this
 * orchestrator then re-queries and answers 200 (identical evidence) or 409
 * (conflicting evidence).
 *
 * <p>Idempotency rules:
 * <ul>
 *   <li>New externalVerificationId → 201, new record</li>
 *   <li>Same ID + identical evidence fingerprint → 200 with the original record</li>
 *   <li>Same ID + different evidence → 409 Conflict</li>
 *   <li>Re-verification (new ID, e.g. after FAILED) → new record</li>
 *   <li>Concurrent identical submissions → one record, 201 + 200</li>
 *   <li>Concurrent conflicting submissions → one record, 201 + 409</li>
 * </ul>
 *
 * <p>The backend stores CI-reported verification results — it does not
 * independently verify cryptographic signatures.
 */
@Service
public class ArtifactVerificationService {

    private static final Logger log = LoggerFactory.getLogger(ArtifactVerificationService.class);

    /**
     * PostgreSQL name of the V13 idempotency unique index
     * (V13__artifact_verification_idempotency.sql).
     */
    static final String IDEMPOTENCY_CONSTRAINT = "uq_artifact_verification_external_id";

    private final ArtifactVerificationTransactionService transactionService;

    public ArtifactVerificationService(ArtifactVerificationTransactionService transactionService) {
        this.transactionService = transactionService;
    }

    /**
     * Result of verification ingestion, including whether the record was
     * newly created (201) or cached (200).
     */
    public record IngestionResult(ArtifactVerificationResponse response, boolean created) {}

    // ── Ingestion ─────────────────────────────────────────────

    public IngestionResult ingestVerification(ArtifactVerificationIngestionRequest request) {
        // 1. Resolve application
        InventoryApplication app = transactionService.getApplicationRepository()
                .findByApplicationKey(request.applicationKey())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Unknown application key: " + request.applicationKey()));

        // 2. Resolve pipeline run (optional) and enforce application ownership
        PipelineRun pipelineRun = null;
        if (request.pipelineRunId() != null) {
            pipelineRun = transactionService.getPipelineRunRepository()
                    .findById(request.pipelineRunId())
                    .orElseThrow(() -> new AuthException(
                            "Unknown pipeline run ID: " + request.pipelineRunId(),
                            HttpStatus.BAD_REQUEST));
            if (!pipelineRun.getApplication().getId().equals(app.getId())) {
                throw new AuthException(
                        "Pipeline run does not belong to application " + request.applicationKey(),
                        HttpStatus.BAD_REQUEST);
            }
        }

        // 3. Digest validation (hardened): the reference digest is authoritative
        String ref = request.artifactReference();
        if (!ref.contains("@sha256:")) {
            throw new IllegalArgumentException(
                    "Artifact reference must be pinned by SHA-256 digest (e.g. registry/app@sha256:...)");
        }
        String refDigest = ArtifactVerificationTransactionService.extractDigestFromReference(ref);
        if (refDigest == null) {
            throw new IllegalArgumentException(
                    "artifactReference must end with '@sha256:' followed by exactly 64 hex characters, got: " + ref);
        }
        if (request.artifactDigest() != null
                && !request.artifactDigest().equalsIgnoreCase(refDigest)) {
            throw new IllegalArgumentException(
                    "artifactDigest does not match the digest in artifactReference");
        }
        if (pipelineRun != null && pipelineRun.getArtifactDigest() != null
                && !pipelineRun.getArtifactDigest().isBlank()
                && !pipelineRun.getArtifactDigest().equalsIgnoreCase(refDigest)) {
            throw new IllegalArgumentException(
                    "artifactDigest does not match the pipeline run's artifact digest");
        }

        // 4. VERIFIED requires signer metadata
        if ("VERIFIED".equals(request.verificationStatus())) {
            if (request.signerIdentity() == null || request.signerIdentity().isBlank()) {
                throw new IllegalArgumentException(
                        "VERIFIED status requires signerIdentity");
            }
            if ("KEYLESS".equals(request.verificationMode())) {
                if (request.oidcIssuer() == null || request.oidcIssuer().isBlank()) {
                    throw new IllegalArgumentException(
                            "VERIFIED with KEYLESS mode requires oidcIssuer");
                }
            }
            if ("KEY".equals(request.verificationMode())) {
                if (request.publicKeyFingerprint() == null || request.publicKeyFingerprint().isBlank()) {
                    throw new IllegalArgumentException(
                            "VERIFIED with KEY mode requires publicKeyFingerprint");
                }
            }
        }

        // 5. Idempotency: fingerprint + lookup by external verification ID
        String fingerprint = transactionService.computeFingerprint(request, refDigest);

        UUID runId = pipelineRun != null ? pipelineRun.getId() : null;
        Optional<ArtifactVerification> existing = transactionService.findExistingVerification(
                app.getId(), runId, request.externalVerificationId());

        if (existing.isPresent()) {
            ArtifactVerification av = existing.get();

            if (fingerprint.equals(av.getEvidenceFingerprint())) {
                // Identical retry → 200 with the original record
                log.info("Idempotent repeat of verification {} for app {} externalId {}",
                        av.getId(), app.getName(), request.externalVerificationId());
                return new IngestionResult(
                        transactionService.buildCachedResponse(av.getId()), false);
            }

            // Same ID, different evidence → 409
            log.warn("Conflict: externalVerificationId {} reused with different evidence for app {}",
                    request.externalVerificationId(), app.getName());
            throw new ConflictException(
                    "External verification ID '" + request.externalVerificationId()
                    + "' already exists with different verification evidence. "
                    + "Provide a new externalVerificationId for a re-verification.");
        }

        // 6. Create the record in its own transaction
        try {
            ArtifactVerificationResponse response = transactionService.createVerification(
                    request, app, pipelineRun, refDigest, fingerprint);
            return new IngestionResult(response, true);
        } catch (DataIntegrityViolationException e) {
            // 7. A concurrent request committed this idempotency key first.
            //    Recovery runs ONLY when the violation is exactly the V13
            //    unique index, identified through the PostgreSQL driver's
            //    structured server error; every other violation is rethrown.
            if (!isIdempotencyConflict(e)) {
                log.error("DataIntegrityViolationException not caused by the verification idempotency constraint - rethrowing", e);
                throw e;
            }

            log.warn("Concurrent duplicate detected for externalVerificationId {}, returning existing",
                    request.externalVerificationId());

            Optional<ArtifactVerification> concurrent = transactionService.findExistingVerification(
                    app.getId(), runId, request.externalVerificationId());

            if (concurrent.isPresent()) {
                if (fingerprint.equals(concurrent.get().getEvidenceFingerprint())) {
                    // Identical evidence - return the winner's record (200)
                    return new IngestionResult(
                            transactionService.buildCachedResponse(concurrent.get().getId()), false);
                }

                // Different evidence - the winner's record stands
                throw new ConflictException(
                        "Concurrent request created verification with different evidence. "
                        + "Your request was rejected to prevent data inconsistency.");
            }

            log.error("Idempotency constraint violation but verification not found after rollback", e);
            throw e;
        }
    }

    /**
     * Reports whether the exception chain is a violation of exactly the V13
     * artifact-verification idempotency unique index, identified via the
     * PostgreSQL driver's structured server error - never message text.
     */
    static boolean isIdempotencyConflict(DataIntegrityViolationException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof PSQLException psql) {
                ServerErrorMessage serverError = psql.getServerErrorMessage();
                return serverError != null
                        && IDEMPOTENCY_CONSTRAINT.equals(serverError.getConstraint());
            }
        }
        return false;
    }

    // ── Read: list ────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<ArtifactVerificationResponse> listVerifications(
            UUID applicationId, UUID pipelineRunId, String status,
            String artifactDigest, Pageable pageable) {

        Specification<ArtifactVerification> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (applicationId != null)
                predicates.add(cb.equal(root.get("application").get("id"), applicationId));
            if (pipelineRunId != null)
                predicates.add(cb.equal(root.get("pipelineRun").get("id"), pipelineRunId));
            if (status != null)
                predicates.add(cb.equal(root.get("verificationStatus"), status));
            if (artifactDigest != null)
                predicates.add(cb.equal(root.get("artifactDigest"), artifactDigest));
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        return verificationRepository().findAll(spec, pageable)
                .map(com.supplychainsentinel.mapper.ArtifactVerificationMapper::toDto);
    }

    // ── Read: application verifications ─────────────────────────

    @Transactional(readOnly = true)
    public Page<ArtifactVerificationResponse> getApplicationVerifications(
            UUID applicationId, Pageable pageable) {
        Specification<ArtifactVerification> spec = (root, query, cb) ->
                cb.equal(root.get("application").get("id"), applicationId);
        return verificationRepository().findAll(spec, pageable)
                .map(com.supplychainsentinel.mapper.ArtifactVerificationMapper::toDto);
    }

    // Accessed through the transaction service to avoid constructor cycles
    private ArtifactVerificationRepository verificationRepository() {
        return transactionService.getVerificationRepository();
    }
}
