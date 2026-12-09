package com.supplychainsentinel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.supplychainsentinel.entity.InventoryApplication;
import com.supplychainsentinel.repository.ApplicationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Focused integration tests for the hardened artifact-verification digest
 * validation: the reference digest must be a well-formed SHA-256 value, is
 * authoritative for the stored digest, and must agree with the pipeline
 * run's digest whenever a run is linked.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ArtifactVerificationDigestValidationIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ApplicationRepository applicationRepository;

    private static final String INGESTION_KEY = "test-ingestion-key-for-ci-pipeline-integration";
    private static final String INGESTION_HEADER = "X-CI-INGESTION-KEY";
    private static final String APP_KEY = "digest-test-app";

    private static final String D1 =
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2";
    private static final String D2 =
            "b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3";
    private static final String SHORT_63 =
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b";
    private static final String OVERSIZED_65 =
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3";
    private static final String NON_HEX =
            "zz1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b";

    @BeforeEach
    void setUp() {
        InventoryApplication app = new InventoryApplication();
        app.setApplicationKey(APP_KEY);
        app.setName("Digest Validation Test App");
        app.setCriticality("HIGH");
        app.setLifecycleStatus("ACTIVE");
        app.setDataClassification("INTERNAL");
        app.setHostingEnvironment("AWS");
        applicationRepository.saveAndFlush(app);
    }

    // ── Happy paths ────────────────────────────────────────────

    @Test
    void validReferenceAndMatchingSuppliedDigestReturns201() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1, D1, "VERIFIED", "KEYLESS")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactDigest").value(D1))
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"));
    }

    @Test
    void omittedArtifactDigestIsPopulatedFromReference() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactDigest").value(D1))
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"));
    }

    @Test
    void existingKeylessVerificationStillSucceeds() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1, D1, "VERIFIED", "KEYLESS")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationMode").value("KEYLESS"))
            .andExpect(jsonPath("$.signerIdentity").value("https://github.com/actions/runner"))
            .andExpect(jsonPath("$.oidcIssuer").value("https://token.actions.githubusercontent.com"));
    }

    @Test
    void existingKeyVerificationStillSucceeds() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1, D1, "VERIFIED", "KEY")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationMode").value("KEY"))
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"));
    }

    // ── Rejections ────────────────────────────────────────────

    @Test
    void shortReferenceDigestRejected() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, SHORT_63, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void nonHexReferenceDigestRejected() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, NON_HEX, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void oversizedReferenceDigestRejected() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, OVERSIZED_65, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void trailingCharactersAfterReferenceDigestRejected() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1 + "-tag", null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void suppliedDigestDifferingFromReferenceRejected() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(null, D1, D2, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void referenceDigestDifferingFromPipelineRunDigestRejected() throws Exception {
        // Pipeline run carries digest D1
        String runId = ingestPipelineRunWithDigest(D1);

        // Verification references digest D2 while linked to that run -> 400
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(runId, D2, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void referenceDigestMatchingPipelineRunAccepted() throws Exception {
        String runId = ingestPipelineRunWithDigest(D1);
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(verificationPayload(runId, D1, null, "VERIFIED", "KEYLESS")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.artifactDigest").value(D1))
            .andExpect(jsonPath("$.pipelineRunId").value(runId));
    }

    // ── Helpers ───────────────────────────────────────────────

    /**
     * Builds a verification payload. {@code referenceSuffix} is appended to
     * "@sha256:" (null means use {@code digest}); {@code digestField} is the
     * optional artifactDigest JSON field (null omits it).
     */
    private String verificationPayload(String pipelineRunId, String referenceSuffix,
                                        String digestField, String status, String mode) {
        String digestInReference = referenceSuffix != null ? referenceSuffix : "";
        String digestJson = digestField != null
                ? "\"artifactDigest\":\"%s\",".formatted(digestField)
                : "";
        String runJson = pipelineRunId != null
                ? "\"pipelineRunId\":\"%s\",".formatted(pipelineRunId)
                : "";
        String keyJson = "KEY".equals(mode)
                ? "\"publicKeyFingerprint\":\"" + D1 + "\","
                : "\"oidcIssuer\":\"https://token.actions.githubusercontent.com\",";
        return """
            {
              "applicationKey": "%s",
              "externalVerificationId": "av-%s",
              %s
              "artifactReference": "docker.io/example/app@sha256:%s",
              %s
              "verificationMode": "%s",
              "verificationStatus": "%s",
              "signerIdentity": "https://github.com/actions/runner",
              %s
              "cosignVersion": "v2.2.4",
              "verifiedAt": "2026-11-05T10:00:00Z",
              "reportedAt": "2026-11-05T10:01:00Z"
            }
            """.formatted(APP_KEY, UUID.randomUUID(), runJson, digestInReference, digestJson, mode, status, keyJson)
                .replace(",\n              \n", "\n");
    }

    private String ingestPipelineRunWithDigest(String digest) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/integrations/pipeline-runs")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "applicationKey": "%s",
                      "provider": "GITHUB_ACTIONS",
                      "externalRunId": "digest-test-%s",
                      "workflowName": "CI",
                      "repositoryUrl": "https://github.com/test/repo",
                      "branchName": "main",
                      "commitSha": "0123456789abcdef0123456789abcdef01234567",
                      "status": "SUCCESS",
                      "startedAt": "2026-11-05T10:00:00Z",
                      "completedAt": "2026-11-05T10:05:00Z",
                      "artifactDigest": "%s"
                    }
                    """.formatted(APP_KEY, UUID.randomUUID(), digest)))
            .andExpect(status().isCreated())
            .andReturn();
        @SuppressWarnings("unchecked")
        Map<String, Object> map = objectMapper.readValue(
                result.getResponse().getContentAsString(), Map.class);
        return (String) map.get("id");
    }
}
