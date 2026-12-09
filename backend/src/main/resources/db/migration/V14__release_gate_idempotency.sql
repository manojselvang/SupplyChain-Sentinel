-- V14: release gate idempotency.
-- Adds the CI-supplied external evaluation identity and the evidence
-- fingerprint used for retry/conflict classification.

ALTER TABLE release_assessments
    ADD COLUMN external_evaluation_id VARCHAR(255);

ALTER TABLE release_assessments
    ADD COLUMN evidence_fingerprint   VARCHAR(64);

-- Idempotency unique index:
--   (application_id, pipeline_run_id, external_evaluation_id)
--
-- pipeline_run_id is NOT NULL (V8 schema), so no COALESCE sentinel is needed.
-- external_evaluation_id is nullable for historical rows; PostgreSQL treats
-- NULLs as distinct in unique indexes, so old rows never conflict with each
-- other or with new writes.
CREATE UNIQUE INDEX uq_release_assessment_evaluation_id
    ON release_assessments (application_id, pipeline_run_id, external_evaluation_id);

CREATE INDEX idx_ra_external_evaluation_id
    ON release_assessments (external_evaluation_id);
