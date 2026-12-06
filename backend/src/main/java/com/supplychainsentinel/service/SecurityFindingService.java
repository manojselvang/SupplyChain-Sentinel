package com.supplychainsentinel.service;

import com.supplychainsentinel.dto.*;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.exception.ConflictException;
import com.supplychainsentinel.exception.ResourceNotFoundException;
import com.supplychainsentinel.mapper.SecurityFindingMapper;
import com.supplychainsentinel.repository.SecurityFindingRepository;
import jakarta.persistence.criteria.Predicate;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Orchestrates security scan ingestion with idempotency support.
 *
 * <p>Transaction boundaries: this class deliberately runs ingestScan WITHOUT
 * a transaction. Each unit of work (lookup, creation, cached-response build)
 * runs in its own transaction on {@link SecurityScanTransactionService},
 * invoked through the Spring proxy. This is what makes recovery possible:
 * a unique constraint violation inside createScan's transaction rolls back
 * only that transaction, and this orchestrator can then re-query and answer
 * 200 or 409. If ingestScan itself were transactional, the shared transaction
 * would be marked rollback-only by the violation and every outcome would fail.
 *
 * <p>Idempotency rules:
 * <ul>
 *   <li>Same (app, scanner, externalScanId) + same fingerprint → 200, return cached response</li>
 *   <li>Same (app, scanner, externalScanId) + different fingerprint → 409 Conflict</li>
 *   <li>Different externalScanId → creates new scan record</li>
 *   <li>Concurrent identical submissions → exactly one 201, others get 200 with the same scan</li>
 *   <li>Concurrent conflicting submissions → one 201, others get 409</li>
 * </ul>
 */
@Service
public class SecurityFindingService {

    private static final Logger log = LoggerFactory.getLogger(SecurityFindingService.class);

    private final SecurityScanTransactionService transactionService;

    public SecurityFindingService(SecurityScanTransactionService transactionService) {
        this.transactionService = transactionService;
    }

    /**
     * Result of scan ingestion, including whether the scan was newly created.
     */
    public record IngestionResult(SecurityScanResponse response, boolean isNewScan) {}

    /**
     * Main entry point for scan ingestion with idempotency and concurrency handling.
     *
     * <p>Flow:
     * 1. Compute the request fingerprint
     * 2. Look up an existing scan with the same (app, scanner, externalScanId)
     * 3. If it exists: identical fingerprint → cached 200; different → 409
     * 4. If not: create the scan in its own transaction (201)
     * 5. On a unique constraint violation from a concurrent duplicate: re-query
     *    and answer 200 (identical evidence) or 409 (conflicting evidence)
     */
    public IngestionResult ingestScan(SecurityScanIngestionRequest request) {
        // 1. Compute fingerprint
        String fingerprint = transactionService.computeFingerprint(request);

        // 2. Resolve application and check for an existing scan by idempotency key
        InventoryApplication app = transactionService.getApplicationRepository()
                .findByApplicationKey(request.applicationKey())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Unknown application key: " + request.applicationKey()));

        Optional<SecurityScan> existing = transactionService.findExistingScan(
                app.getId(), request.scanner(), request.externalScanId());

        if (existing.isPresent()) {
            SecurityScan scan = existing.get();

            if (fingerprint.equals(scan.getRequestFingerprint())) {
                // Identical retry → return the cached response (200)
                log.info("Idempotent repeat of scan {} for app {} scanner {} externalId {}",
                        scan.getId(), app.getName(), request.scanner(), request.externalScanId());
                return new IngestionResult(
                        transactionService.buildCachedResponse(scan.getId()), false);
            }

            // Same idempotency key, different evidence → 409
            log.warn("Conflict: externalScanId {} reused with different evidence for app {} scanner {}",
                    request.externalScanId(), app.getName(), request.scanner());
            throw new ConflictException(
                    "External scan ID '" + request.externalScanId() + "' already exists with different scan evidence. " +
                    "Provide a new externalScanId or submit identical evidence.");
        }

        // 3. No existing scan with this idempotency key → create one in its own transaction
        try {
            SecurityScanResponse response = transactionService.createScan(request, fingerprint);
            return new IngestionResult(response, true);
        } catch (DataIntegrityViolationException e) {
            // 4. A concurrent request may have committed this idempotency key first.
            // Recovery runs ONLY when the violation is exactly the idempotency
            // unique constraint, identified through the PostgreSQL driver's
            // structured server error. Every other integrity violation is
            // rethrown unchanged. The creation transaction has fully rolled
            // back; the re-query reads what the winner committed.
            if (!isIdempotencyConflict(e)) {
                log.error("DataIntegrityViolationException not caused by the idempotency constraint - rethrowing", e);
                throw e;
            }

            log.warn("Concurrent duplicate detected for externalScanId {} scanner {}, returning existing",
                    request.externalScanId(), request.scanner());

            Optional<SecurityScan> concurrent = transactionService.findExistingScan(
                    app.getId(), request.scanner(), request.externalScanId());

            if (concurrent.isPresent()) {
                SecurityScan scan = concurrent.get();

                if (fingerprint.equals(scan.getRequestFingerprint())) {
                    // Identical evidence - return the winner's cached response (200)
                    return new IngestionResult(
                            transactionService.buildCachedResponse(scan.getId()), false);
                }

                // Different evidence - the winner's scan stands, ours is rejected
                throw new ConflictException(
                        "Concurrent request created scan with different evidence. " +
                        "Your request was rejected to prevent data inconsistency.");
            }

            log.error("Idempotency constraint violation but scan not found after rollback", e);
            throw e;
        }
    }

    // ── Read: list ────────────────────────────────────────────

    /**
     * PostgreSQL name of the V12 idempotency unique constraint
     * (V12__security_scan_idempotency.sql: uq_security_scan_external_id).
     */
    static final String IDEMPOTENCY_CONSTRAINT = "uq_security_scan_external_id";

    /**
     * Reports whether the exception chain is a violation of exactly the
     * security-scan idempotency unique constraint.
     *
     * <p>Walks the full cause chain to the underlying PostgreSQL
     * {@link PSQLException} and reads the constraint name from the driver's
     * structured {@link ServerErrorMessage}. If no PSQLException with a server
     * error is present, or the server error carries no constraint name, this
     * returns false - the caller must then rethrow. Classification is never
     * based on generic exception-message text.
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

    @Transactional(readOnly = true)
    public Page<SecurityFindingResponse> listFindings(
            UUID applicationId,
            String severity,
            String status,
            String scanner,
            String vulnerabilityId,
            String search,
            Pageable pageable) {

        Specification<SecurityFinding> spec = (root, query, cb) -> {

            List<Predicate> predicates = new ArrayList<>();

            if (applicationId != null) {
                predicates.add(cb.equal(
                        root.get("application").get("id"),
                        applicationId));
            }

            if (severity != null) {
                predicates.add(cb.equal(root.get("severity"), severity));
            }

            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }

            if (scanner != null) {
                predicates.add(cb.equal(root.get("scanner"), scanner));
            }

            if (vulnerabilityId != null) {
                predicates.add(cb.like(
                        cb.lower(root.get("vulnerabilityId")),
                        "%" + vulnerabilityId.toLowerCase() + "%"));
            }

            if (search != null && !search.isBlank()) {

                String pattern = "%" + search.toLowerCase() + "%";

                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("title")), pattern),
                        cb.like(cb.lower(root.get("vulnerabilityId")), pattern)
                ));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        return findingRepository().findAll(spec, pageable)
                .map(SecurityFindingMapper::toDto);
    }

    // ── Read: single ──────────────────────────────────────────

    @Transactional(readOnly = true)
    public SecurityFindingResponse getFinding(UUID id) {
        SecurityFinding f = findingRepository().findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Finding not found: " + id));

        return SecurityFindingMapper.toDto(f);
    }

    // ── Read: application findings ────────────────────────────

    @Transactional(readOnly = true)
    public Page<SecurityFindingResponse> getApplicationFindings(
            UUID applicationId,
            Pageable pageable) {

        Specification<SecurityFinding> spec = (root, query, cb) ->
                cb.equal(root.get("application").get("id"), applicationId);

        return findingRepository().findAll(spec, pageable)
                .map(SecurityFindingMapper::toDto);
    }

    // ── Status update ─────────────────────────────────────────

    @Transactional
    public SecurityFindingResponse updateStatus(
            UUID id,
            UpdateFindingStatusRequest request) {

        SecurityFinding f = findingRepository().findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Finding not found: " + id));

        f.setStatus(request.status());

        findingRepository().save(f);
        findingRepository().flush();

        return SecurityFindingMapper.toDto(f);
    }

    // Lazy-loaded to avoid circular dependency at construction time
    private SecurityFindingRepository findingRepository() {
        return transactionService.getFindingRepository();
    }
}
