package com.supplychainsentinel.repository;

import com.supplychainsentinel.entity.SecurityScan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface SecurityScanRepository extends JpaRepository<SecurityScan, UUID>,
        JpaSpecificationExecutor<SecurityScan> {

    /**
     * Find an existing scan by application, scanner, and externalScanId.
     * Used for idempotency checks - the uniqueness constraint ensures at most one result.
     */
    Optional<SecurityScan> findByApplicationIdAndScannerAndExternalScanId(
            UUID applicationId, String scanner, String externalScanId);

    /**
     * Same idempotency lookup, but eagerly fetches application and pipelineRun
     * so the result can be used to build a response after the session closes.
     */
    @Query("SELECT s FROM SecurityScan s JOIN FETCH s.application LEFT JOIN FETCH s.pipelineRun "
         + "WHERE s.application.id = :applicationId AND s.scanner = :scanner "
         + "AND s.externalScanId = :externalScanId")
    Optional<SecurityScan> findExistingByIdempotencyKey(
            @Param("applicationId") UUID applicationId,
            @Param("scanner") String scanner,
            @Param("externalScanId") String externalScanId);

    /**
     * Load a scan with its application and pipeline run for response building.
     */
    @Query("SELECT s FROM SecurityScan s JOIN FETCH s.application LEFT JOIN FETCH s.pipelineRun "
         + "WHERE s.id = :scanId")
    Optional<SecurityScan> findByIdWithAssociations(@Param("scanId") UUID scanId);

    /**
     * Find an existing scan by application and request fingerprint.
     * Used when checking if we've seen identical evidence before (different externalScanId).
     */
    Optional<SecurityScan> findByApplicationIdAndRequestFingerprint(
            UUID applicationId, String fingerprint);
}
