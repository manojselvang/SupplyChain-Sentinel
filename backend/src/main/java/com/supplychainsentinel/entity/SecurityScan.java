
package com.supplychainsentinel.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity for the security_scans table (V5).
 * Stores one record per scanner report submission.
 */
@Entity
@Table(name = "security_scans")
public class SecurityScan {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "application_id", nullable = false)
    private InventoryApplication application;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pipeline_run_id")
    private PipelineRun pipelineRun;

    @Column(nullable = false)
    private String scanner;

    @Column(name = "report_format", nullable = false)
    private String reportFormat;

    @Column(name = "artifact_digest")
    private String artifactDigest;

    @Column(name = "scan_status", nullable = false, length = 20)
    private String scanStatus;

    @Column(name = "scan_timestamp", nullable = false)
    private Instant scanTimestamp;

    @Column(name = "external_scan_id", length = 255)
    private String externalScanId;

    @Column(name = "request_fingerprint", length = 64)
    private String requestFingerprint;

    @Column(name = "new_findings_count", nullable = false)
    private int newFindingsCount;

    @Column(name = "updated_findings_count", nullable = false)
    private int updatedFindingsCount;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    public SecurityScan() {}

    public UUID getId() { return id; }

    public InventoryApplication getApplication() { return application; }
    public void setApplication(InventoryApplication application) { this.application = application; }

    public PipelineRun getPipelineRun() { return pipelineRun; }
    public void setPipelineRun(PipelineRun pipelineRun) { this.pipelineRun = pipelineRun; }

    public String getScanner() { return scanner; }
    public void setScanner(String scanner) { this.scanner = scanner; }

    public String getReportFormat() { return reportFormat; }
    public void setReportFormat(String reportFormat) { this.reportFormat = reportFormat; }

    public String getArtifactDigest() { return artifactDigest; }
    public void setArtifactDigest(String artifactDigest) { this.artifactDigest = artifactDigest; }

    public String getScanStatus() { return scanStatus; }
    public void setScanStatus(String scanStatus) { this.scanStatus = scanStatus; }

    public Instant getScanTimestamp() { return scanTimestamp; }
    public void setScanTimestamp(Instant scanTimestamp) { this.scanTimestamp = scanTimestamp; }

    public Instant getCreatedAt() { return createdAt; }

    public String getExternalScanId() {
    return externalScanId;
    }

    public void setExternalScanId(String externalScanId) {
        this.externalScanId = externalScanId;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public void setRequestFingerprint(String requestFingerprint) {
        this.requestFingerprint = requestFingerprint;
    }

    public int getNewFindingsCount() {
        return newFindingsCount;
    }

    public void setNewFindingsCount(int newFindingsCount) {
        this.newFindingsCount = newFindingsCount;
    }

    public int getUpdatedFindingsCount() {
        return updatedFindingsCount;
    }

    public void setUpdatedFindingsCount(int updatedFindingsCount) {
        this.updatedFindingsCount = updatedFindingsCount;
    }
}
