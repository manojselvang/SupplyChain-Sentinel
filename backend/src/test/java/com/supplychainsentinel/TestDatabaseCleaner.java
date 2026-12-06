package com.supplychainsentinel;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Shared test-database cleanup for the integration suite.
 *
 * Deletes every row of application-owned data, in an order that satisfies
 * the actual foreign-key dependency graph (children before parents).
 * Flyway's schema history and the roles reference data (seeded by
 * migration V2) are deliberately left untouched.
 *
 * Any failure propagates: cleanup exceptions must never be swallowed,
 * because a half-cleaned database silently corrupts every later test.
 *
 * Used by:
 * - SecurityFindingIntegrationTest: before AND after each test (it is not
 *   @Transactional, so its data commits for real)
 * - ApplicationIntegrationTest / DashboardIntegrationTest: defensively at
 *   setup, so their count-based assertions do not depend on execution
 *   order or leftovers from previous runs
 */
public final class TestDatabaseCleaner {

    private TestDatabaseCleaner() { }

    public static void clean(JdbcTemplate jdbc) {
        // Scan/finding graph
        jdbc.update("DELETE FROM security_scan_findings");   // junction: scans + findings
        jdbc.update("DELETE FROM security_findings");        // -> applications, pipeline_runs
        jdbc.update("DELETE FROM security_scans");            // -> applications, pipeline_runs

        // Supply-chain artifacts
        jdbc.update("DELETE FROM sbom_components");          // -> sbom_documents
        jdbc.update("DELETE FROM sbom_documents");           // -> applications, pipeline_runs
        jdbc.update("DELETE FROM artifact_verifications");    // -> applications, pipeline_runs
        jdbc.update("DELETE FROM release_approvals");        // -> release_assessments, users
        jdbc.update("DELETE FROM release_assessments");      // -> applications, pipeline_runs
        jdbc.update("DELETE FROM deployment_records");       // -> applications, pipeline_runs
        jdbc.update("DELETE FROM pipeline_runs");             // -> applications

        // Identity and audit
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM refresh_tokens");           // -> users (ON DELETE CASCADE)
        jdbc.update("DELETE FROM user_roles");               // -> users, roles
        jdbc.update("DELETE FROM users");

        // Root
        jdbc.update("DELETE FROM applications");
    }
}
