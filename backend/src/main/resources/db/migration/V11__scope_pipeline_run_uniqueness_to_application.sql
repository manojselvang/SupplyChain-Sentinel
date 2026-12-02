ALTER TABLE pipeline_runs
    DROP CONSTRAINT IF EXISTS uq_pipeline_runs_external;

ALTER TABLE pipeline_runs
    ADD CONSTRAINT uq_pipeline_runs_application_external
    UNIQUE (application_id, provider, repository_url, external_run_id);