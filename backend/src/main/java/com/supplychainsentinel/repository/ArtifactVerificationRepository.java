package com.supplychainsentinel.repository;

import com.supplychainsentinel.entity.ArtifactVerification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ArtifactVerificationRepository extends JpaRepository<ArtifactVerification, UUID>,
        JpaSpecificationExecutor<ArtifactVerification> {

    long countByVerificationStatus(String status);

    long countByVerificationStatusAndArtifactDigest(String status, String digest);

    @org.springframework.data.jpa.repository.Query(
            "SELECT COUNT(av) FROM ArtifactVerification av WHERE av.verificationStatus = 'VERIFIED'")
    long countVerified();

    @org.springframework.data.jpa.repository.Query(
            "SELECT COUNT(av) FROM ArtifactVerification av WHERE av.verificationStatus = 'FAILED'")
    long countFailed();

    /**
     * Idempotency lookup for verifications linked to a pipeline run.
     * The unique index uq_artifact_verification_external_id uses
     * COALESCE(pipeline_run_id, sentinel), so a run-bound row and a
     * run-less row never collide and are looked up separately.
     */
    @Query("SELECT av FROM ArtifactVerification av JOIN FETCH av.application "
         + "WHERE av.application.id = :applicationId "
         + "AND av.pipelineRun.id = :pipelineRunId "
         + "AND av.externalVerificationId = :externalVerificationId")
    Optional<ArtifactVerification> findExistingWithRun(
            @Param("applicationId") UUID applicationId,
            @Param("pipelineRunId") UUID pipelineRunId,
            @Param("externalVerificationId") String externalVerificationId);

    /**
     * Idempotency lookup for run-less verifications (pipelineRunId omitted).
     */
    @Query("SELECT av FROM ArtifactVerification av JOIN FETCH av.application "
         + "WHERE av.application.id = :applicationId "
         + "AND av.pipelineRun IS NULL "
         + "AND av.externalVerificationId = :externalVerificationId")
    Optional<ArtifactVerification> findExistingWithoutRun(
            @Param("applicationId") UUID applicationId,
            @Param("externalVerificationId") String externalVerificationId);

    /**
     * Loads a verification with its application for cached-response building.
     */
    @Query("SELECT av FROM ArtifactVerification av JOIN FETCH av.application "
         + "LEFT JOIN FETCH av.pipelineRun WHERE av.id = :id")
    Optional<ArtifactVerification> findWithAssociationsById(@Param("id") UUID id);
}
