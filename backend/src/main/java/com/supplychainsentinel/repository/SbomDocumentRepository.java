package com.supplychainsentinel.repository;

import com.supplychainsentinel.entity.SbomDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SbomDocumentRepository extends JpaRepository<SbomDocument, UUID>,
        JpaSpecificationExecutor<SbomDocument> {

    Optional<SbomDocument> findByApplicationIdAndPipelineRunIdAndDocumentSha256(
            UUID applicationId, UUID pipelineRunId, String documentSha256);

    long countByApplicationId(UUID applicationId);

    @org.springframework.data.jpa.repository.Query("SELECT COALESCE(SUM(s.componentCount), 0) FROM SbomDocument s")
    long sumAllComponents();

    /**
     * Returns all SBOM documents for a given (app, run, artifact digest), ordered
     * newest-ingest first (ingestedAt DESC, id DESC as a stable tie-breaker).
     * The first element is the authoritative document for componentCount.
     */
    @Query("SELECT s FROM SbomDocument s "
         + "WHERE s.application.id = :appId "
         + "AND s.pipelineRun.id = :runId "
         + "AND s.artifactDigest = :digest "
         + "ORDER BY s.ingestedAt DESC, s.id DESC")
    List<SbomDocument> findByAppRunDigestOrdered(
            @Param("appId") UUID appId,
            @Param("runId") UUID runId,
            @Param("digest") String digest);
}
