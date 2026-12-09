package com.supplychainsentinel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.supplychainsentinel.dto.ArtifactVerificationIngestionRequest;
import com.supplychainsentinel.dto.ArtifactVerificationResponse;
import com.supplychainsentinel.entity.ArtifactVerification;
import com.supplychainsentinel.entity.InventoryApplication;
import com.supplychainsentinel.entity.PipelineRun;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.mapper.ArtifactVerificationMapper;
import com.supplychainsentinel.repository.ApplicationRepository;
import com.supplychainsentinel.repository.ArtifactVerificationRepository;
import com.supplychainsentinel.repository.PipelineRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transactional core for artifact verification ingestion, following the V12
 * security-scan idempotency pattern: the orchestrator
 * ({@link ArtifactVerificationService}) runs WITHOUT a transaction and calls
 * these methods through the Spring proxy, so each one gets its own
 * transaction. The flush at the end of createVerification surfaces unique
 * constraint violations from concurrent duplicates inside the method, where
 * the orchestrator can catch them and answer 200 or 409.
 */
@Service
public class ArtifactVerificationTransactionService {

    /**
     * Digest pinned by an artifact reference must appear as
     * '@sha256:' followed by exactly 64 hex characters at the very end of
     * the reference. Short, oversized, non-hex, or trailing-character
     * forms are rejected (returns null).
     */
    private static final Pattern DIGEST_IN_REFERENCE =
            Pattern.compile("@sha256:([0-9a-fA-F]{64})$");

    private final ArtifactVerificationRepository verificationRepository;
    private final ApplicationRepository applicationRepository;
    private final PipelineRunRepository pipelineRunRepository;
    private final ObjectMapper objectMapper;

    public ArtifactVerificationTransactionService(
            ArtifactVerificationRepository verificationRepository,
            ApplicationRepository applicationRepository,
            PipelineRunRepository pipelineRunRepository,
            ObjectMapper objectMapper
    ) {
        this.verificationRepository = verificationRepository;
        this.applicationRepository = applicationRepository;
        this.pipelineRunRepository = pipelineRunRepository;

        // Deterministic JSON serialization: sorted object keys, no indentation
        this.objectMapper = objectMapper.copy();
        this.objectMapper.configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.objectMapper.configure(SerializationFeature.INDENT_OUTPUT, false);
    }

    // Getters for orchestrator access
    public ApplicationRepository getApplicationRepository() {
        return applicationRepository;
    }

    public PipelineRunRepository getPipelineRunRepository() {
        return pipelineRunRepository;
    }

    public ArtifactVerificationRepository getVerificationRepository() {
        return verificationRepository;
    }

    /**
     * Loads an existing verification by idempotency key inside a read-only
     * transaction. Only the id and evidenceFingerprint fields are safe to
     * use on the detached result.
     */
    @Transactional(readOnly = true)
    public Optional<ArtifactVerification> findExistingVerification(
            UUID applicationId, UUID pipelineRunId, String externalVerificationId) {
        return pipelineRunId != null
                ? verificationRepository.findExistingWithRun(applicationId, pipelineRunId, externalVerificationId)
                : verificationRepository.findExistingWithoutRun(applicationId, externalVerificationId);
    }

    /**
     * Rebuilds the response for an already-persisted verification inside a
     * read-only transaction so lazy associations are initialized.
     */
    @Transactional(readOnly = true)
    public ArtifactVerificationResponse buildCachedResponse(UUID id) {
        ArtifactVerification av = verificationRepository.findWithAssociationsById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Verification not found: " + id));
        return ArtifactVerificationMapper.toDto(av);
    }

    /**
     * Deterministic SHA-256 fingerprint of the verification evidence.
     *
     * Covers: artifactReference, artifactDigest (the authoritative reference
     * digest), verificationMode, verificationStatus, signerIdentity,
     * oidcIssuer, publicKeyFingerprint, cosignVersion, verificationEvidence.
     * Deliberately excludes generated request timestamps (reportedAt) that
     * change during a transport retry, and verifiedAt, which is not part of
     * the evidence identity.
     */
    public String computeFingerprint(ArtifactVerificationIngestionRequest request, String refDigest) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("artifactReference", request.artifactReference());
        data.put("artifactDigest", refDigest);
        data.put("verificationMode", request.verificationMode());
        data.put("verificationStatus", request.verificationStatus());
        data.put("signerIdentity", request.signerIdentity());
        data.put("oidcIssuer", request.oidcIssuer());
        data.put("publicKeyFingerprint", request.publicKeyFingerprint());
        data.put("cosignVersion", request.cosignVersion());
        if (request.verificationEvidence() != null
                && !request.verificationEvidence().isNull()
                && !request.verificationEvidence().isMissingNode()) {
            try {
                data.put("verificationEvidence",
                        objectMapper.readValue(request.verificationEvidence().toString(), Object.class));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Failed to canonicalize verification evidence", e);
            }
        }
        try {
            String canonicalJson = objectMapper.writeValueAsString(data);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return String.format("%064x", new BigInteger(1, hash));
        } catch (NoSuchAlgorithmException | JsonProcessingException e) {
            throw new IllegalStateException("Failed to compute evidence fingerprint", e);
        }
    }

    /**
     * Persists a new verification in its own transaction. The artifact
     * digest stored is always the validated reference digest. The flush at
     * the end surfaces unique constraint violations from concurrent
     * duplicates inside this method.
     */
    @Transactional
    public ArtifactVerificationResponse createVerification(
            ArtifactVerificationIngestionRequest request,
            InventoryApplication app,
            PipelineRun pipelineRun,
            String refDigest,
            String evidenceFingerprint) {

        ArtifactVerification av = new ArtifactVerification();
        av.setApplication(app);
        av.setPipelineRun(pipelineRun);
        av.setExternalVerificationId(request.externalVerificationId());
        av.setArtifactReference(request.artifactReference());
        av.setArtifactDigest(refDigest);
        av.setVerificationTool("COSIGN");
        av.setVerificationMode(request.verificationMode());
        av.setVerificationStatus(request.verificationStatus());
        av.setSignerIdentity(request.signerIdentity());
        av.setOidcIssuer(request.oidcIssuer());
        av.setPublicKeyFingerprint(request.publicKeyFingerprint());
        av.setCosignVersion(request.cosignVersion());
        av.setVerifiedAt(request.verifiedAt());
        av.setReportedAt(request.reportedAt() != null ? request.reportedAt() : Instant.now());
        av.setEvidenceFingerprint(evidenceFingerprint);

        if (request.verificationEvidence() != null) {
            // Store as string, excluding any private key material
            String evidence = request.verificationEvidence().toString();
            if (evidence.length() > 10000) evidence = evidence.substring(0, 10000);
            av.setVerificationEvidence(evidence);
        }

        verificationRepository.save(av);
        verificationRepository.flush();

        return ArtifactVerificationMapper.toDto(av);
    }

    /**
     * Extracts the SHA-256 digest pinned by the artifact reference, or null
     * when the reference is not end-anchored with '@sha256:' + 64 hex.
     */
    public static String extractDigestFromReference(String ref) {
        Matcher m = DIGEST_IN_REFERENCE.matcher(ref);
        return m.find()
                ? m.group(1).toLowerCase(java.util.Locale.ROOT)
                : null;
    }
}
