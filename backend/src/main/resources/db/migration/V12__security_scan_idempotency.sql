-- Add stable CI-provided scan identity.
-- Existing historical records remain NULL.

ALTER TABLE security_scans
    ADD COLUMN external_scan_id VARCHAR(255);

ALTER TABLE security_scans
    ADD COLUMN request_fingerprint VARCHAR(64);

ALTER TABLE security_scans
    ADD COLUMN new_findings_count INTEGER NOT NULL DEFAULT 0;

ALTER TABLE security_scans
    ADD COLUMN updated_findings_count INTEGER NOT NULL DEFAULT 0;

ALTER TABLE security_scans
    ADD CONSTRAINT chk_scan_new_findings_count
    CHECK (new_findings_count >= 0);

ALTER TABLE security_scans
    ADD CONSTRAINT chk_scan_updated_findings_count
    CHECK (updated_findings_count >= 0);

ALTER TABLE security_scans
    ADD CONSTRAINT uq_security_scan_external_id
    UNIQUE (application_id, scanner, external_scan_id);

-- New application writes must explicitly supply these values.
ALTER TABLE security_scans
    ALTER COLUMN new_findings_count DROP DEFAULT;

ALTER TABLE security_scans
    ALTER COLUMN updated_findings_count DROP DEFAULT;