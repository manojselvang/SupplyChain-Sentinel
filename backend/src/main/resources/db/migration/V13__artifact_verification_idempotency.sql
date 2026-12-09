-- V13: artifact verification idempotency.
-- Adds the CI-supplied external verification identity and the evidence
-- fingerprint used for retry/conflict classification.

ALTER TABLE artifact_verifications
    ADD COLUMN external_verification_id VARCHAR(255);

ALTER TABLE artifact_verifications
    ADD COLUMN evidence_fingerprint VARCHAR(64);

-- Uniqueness: (application, pipeline run, external verification ID).
--
-- pipeline_run_id is nullable (run-less verifications remain legal input),
-- and PostgreSQL treats NULLs as distinct in unique indexes, so a plain
-- three-column constraint would silently let two run-less submissions with
-- the SAME external ID both insert - bypassing idempotency. COALESCE maps
-- a NULL run to a sentinel UUID, so run-less submissions collide on the
-- sentinel exactly like run-bound submissions collide on the run UUID.
--
-- Historical rows have external_verification_id = NULL; NULLs are distinct,
-- so existing records never conflict with each other or with new writes.

CREATE UNIQUE INDEX uq_artifact_verification_external_id
    ON artifact_verifications (
        application_id,
        COALESCE(pipeline_run_id, '00000000-0000-0000-0000-000000000000'::uuid),
        external_verification_id
    );

CREATE INDEX idx_av_external_verification_id
    ON artifact_verifications (external_verification_id);
