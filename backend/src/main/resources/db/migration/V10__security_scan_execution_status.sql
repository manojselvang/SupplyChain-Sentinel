-- Add explicit scanner execution status.
-- Historical scans are UNKNOWN because their execution result
-- was not recorded by the previous ingestion contract.

ALTER TABLE security_scans
    ADD COLUMN scan_status VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN';

ALTER TABLE security_scans
    ADD CONSTRAINT chk_security_scan_status
    CHECK (scan_status IN ('SUCCEEDED', 'FAILED', 'UNKNOWN'));

-- New application writes must explicitly provide the status.
ALTER TABLE security_scans
    ALTER COLUMN scan_status DROP DEFAULT;