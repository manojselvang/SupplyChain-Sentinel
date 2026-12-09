package com.supplychainsentinel.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CiReleaseGateRequest(
    @NotBlank(message = "applicationKey is required")
    String applicationKey,

    @NotBlank(message = "pipelineRunId is required")
    String pipelineRunId,

    /**
     * Stable CI-supplied identity for this gate evaluation, e.g.
     * "${run_id}-${run_attempt}-gate". Retries of the same execution reuse
     * it; a fresh evaluation after evidence changes uses a new one.
     */
    @NotBlank(message = "externalEvaluationId is required")
    @Size(max = 255, message = "externalEvaluationId must not exceed 255 characters")
    String externalEvaluationId
) {}
