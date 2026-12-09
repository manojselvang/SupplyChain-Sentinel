package com.supplychainsentinel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.supplychainsentinel.entity.InventoryApplication;
import com.supplychainsentinel.repository.ApplicationRepository;
import com.supplychainsentinel.repository.ArtifactVerificationRepository;
import com.supplychainsentinel.service.ArtifactVerificationTransactionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for V13 artifact verification idempotency.
 *
 * <p>NOT @Transactional: ingestion commits server-side, and the concurrency
 * tests run from multiple threads. Each test cleans the database via
 * TestDatabaseCleaner.
 *
 * <p>Concurrency tests use {@link MockitoSpyBean} on
 * {@link ArtifactVerificationTransactionService} to inject a deterministic
 * barrier ensuring both requests pass the idempotency pre-check before either
 * attempts the database insert — proving the unique-index recovery path is
 * genuinely exercised.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ArtifactVerificationIdempotencyIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ApplicationRepository applicationRepository;
    @Autowired private ArtifactVerificationRepository verificationRepository;

    /**
     * Spy on the real transactional service so concurrency tests can coordinate
     * the idempotency lookup and the insert without any production mechanism.
     * All calls delegate to the real bean unless a test stubs a specific method.
     */
    @MockitoSpyBean
    ArtifactVerificationTransactionService avTxSpy;

    private static final String INGESTION_KEY = "test-ingestion-key-for-ci-pipeline-integration";
    private static final String INGESTION_HEADER = "X-CI-INGESTION-KEY";
    private static final String APP_KEY = "av-idem-app";

    private static final String D1 =
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2";

    private String runId;

    @BeforeEach
    void setUp() throws Exception {
        cleanDatabase();

        InventoryApplication app = new InventoryApplication();
        app.setApplicationKey(APP_KEY);
        app.setName("AV Idempotency Test App");
        app.setCriticality("HIGH");
        app.setLifecycleStatus("ACTIVE");
        app.setDataClassification("INTERNAL");
        app.setHostingEnvironment("AWS");
        applicationRepository.saveAndFlush(app);

        runId = ingestPipelineRunWithDigest(D1);
    }

    @AfterEach
    void cleanUpAfterTest() {
        cleanDatabase();
    }

    private void cleanDatabase() {
        TestDatabaseCleaner.clean(jdbcTemplate);
    }

    // ── 1. New externalVerificationId → 201 ───────────────────

    @Test
    void newExternalVerificationIdReturns201() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("av-" + UUID.randomUUID(), D1, "VERIFIED", "KEYLESS",
                        runId, "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"))
            .andExpect(jsonPath("$.artifactDigest").value(D1));
    }

    // ── 2. Same ID + identical evidence → 200 with original record ──

    @Test
    void sameIdAndIdenticalEvidenceReturns200WithOriginalRecord() throws Exception {
        String externalId = "av-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "VERIFIED", "KEYLESS",
                        runId, "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated())
            .andReturn();

        MvcResult second = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "VERIFIED", "KEYLESS",
                        runId, "2026-11-05T10:07:00Z")))
            .andExpect(status().isOk())
            .andReturn();

        String id1 = recordId(first);
        String id2 = recordId(second);
        assertEquals(id1, id2, "Identical retry must return the original record");
        assertEquals(1, verificationRepository.count(),
                "Identical retry must not create a second record");
    }

    // ── 3. Same ID + different evidence → 409 ──────────────────

    @Test
    void sameIdAndDifferentEvidenceReturns409() throws Exception {
        String externalId = "av-" + UUID.randomUUID();

        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "VERIFIED", "KEYLESS",
                        runId, "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "FAILED", "KEYLESS",
                        runId, "2026-11-05T10:02:00Z")))
            .andExpect(status().isConflict());

        assertEquals(1, verificationRepository.count(),
                "Conflicting resubmission must not create a second record");
    }

    // ── 4/5. New ID for a legitimate re-verification → new record ──

    @Test
    void failedThenVerifiedWithNewIdsKeepsBothRecords() throws Exception {
        MvcResult failed = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("av-" + UUID.randomUUID(), D1, "FAILED", "KEYLESS",
                        runId, "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationStatus").value("FAILED"))
            .andReturn();

        MvcResult verified = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("av-" + UUID.randomUUID(), D1, "VERIFIED", "KEYLESS",
                        runId, "2026-11-05T11:01:00Z")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"))
            .andReturn();

        assertNotEquals(recordId(failed), recordId(verified),
                "A re-verification with a new ID must be a separate record");
        assertEquals(2, verificationRepository.count(),
                "FAILED followed by VERIFIED with new IDs must retain both records");
    }

    // ── 6. Concurrent identical submissions → one record ───────
    //
    // The spy stubs findExistingVerification so both requests return
    // Optional.empty() on calls 1 and 2, then delegates to the real method
    // for call 3+ (the loser's recovery re-query). createVerification is
    // stubbed to await a barrier that fires only after BOTH requests have
    // passed the pre-check, guaranteeing genuinely overlapping inserts.

    @Test
    void concurrentIdenticalSubmissionsProduceOneRecord() throws Exception {
        String externalId = "av-" + UUID.randomUUID();
        String payload1 = payload(externalId, D1, "VERIFIED", "KEYLESS", runId, "2026-11-05T10:01:00Z");
        String payload2 = payload(externalId, D1, "VERIFIED", "KEYLESS", runId, "2026-11-05T10:07:00Z");

        CountDownLatch bothPassedLookup = new CountDownLatch(2);
        AtomicInteger lookupCalls = new AtomicInteger(0);
        doAnswer(inv -> {
            int n = lookupCalls.incrementAndGet();
            bothPassedLookup.countDown();
            if (n <= 2) return Optional.empty();
            return inv.callRealMethod();
        }).when(avTxSpy).findExistingVerification(any(), any(), any());

        doAnswer(inv -> {
            awaitOrFail(bothPassedLookup, "both-passed-lookup");
            return inv.callRealMethod();
        }).when(avTxSpy).createVerification(any(), any(), any(), any(), any());

        try {
            int[] statuses = new int[2];
            String[] bodies   = new String[2];
            Throwable[] errors = new Throwable[2];
            submitConcurrently(payload1, payload2, statuses, bodies, errors);
            assertNoErrors(errors);

            long count201 = java.util.Arrays.stream(statuses).filter(s -> s == 201).count();
            long count200 = java.util.Arrays.stream(statuses).filter(s -> s == 200).count();
            assertEquals(1, count201, "Exactly one 201, got " + java.util.Arrays.toString(statuses));
            assertEquals(1, count200, "Exactly one 200, got " + java.util.Arrays.toString(statuses));

            // Recovery path proof: 2 stubbed lookups + 1 real re-query = 3
            assertEquals(3, lookupCalls.get(),
                    "Loser must have exercised the recovery re-query (3rd lookup call)");

            String id0 = objectMapper.readValue(bodies[0], Map.class).get("id").toString();
            String id1 = objectMapper.readValue(bodies[1], Map.class).get("id").toString();
            assertEquals(id0, id1, "Both responses must reference the same record");
            assertEquals(1, verificationRepository.count(),
                    "Exactly one record must be persisted");
        } finally {
            reset(avTxSpy);
        }
    }

    // ── 7. Concurrent conflicting submissions → one record + 409 ──
    //
    // Same barrier design. Two requests with the same (app, run, externalId)
    // but DIFFERENT evidence fingerprints both pass the pre-check, then race
    // to insert. The loser trips the unique index, recovers, compares
    // fingerprints, and returns 409.

    @Test
    void concurrentConflictingSubmissionsProduceOneRecordAndOne409() throws Exception {
        String externalId = "av-" + UUID.randomUUID();
        String payload1 = payload(externalId, D1, "VERIFIED", "KEYLESS", runId, "2026-11-05T10:01:00Z");
        String payload2 = payload(externalId, D1, "FAILED",   "KEYLESS", runId, "2026-11-05T10:01:00Z");

        CountDownLatch bothPassedLookup = new CountDownLatch(2);
        AtomicInteger lookupCalls = new AtomicInteger(0);
        doAnswer(inv -> {
            int n = lookupCalls.incrementAndGet();
            bothPassedLookup.countDown();
            if (n <= 2) return Optional.empty();
            return inv.callRealMethod();
        }).when(avTxSpy).findExistingVerification(any(), any(), any());

        doAnswer(inv -> {
            awaitOrFail(bothPassedLookup, "both-passed-lookup");
            return inv.callRealMethod();
        }).when(avTxSpy).createVerification(any(), any(), any(), any(), any());

        try {
            int[] statuses = new int[2];
            Throwable[] errors = new Throwable[2];
            submitConcurrently(payload1, payload2, statuses, new String[2], errors);
            assertNoErrors(errors);

            long count201 = java.util.Arrays.stream(statuses).filter(s -> s == 201).count();
            long count409 = java.util.Arrays.stream(statuses).filter(s -> s == 409).count();
            assertEquals(1, count201, "Exactly one 201, got " + java.util.Arrays.toString(statuses));
            assertEquals(1, count409, "Exactly one 409, got " + java.util.Arrays.toString(statuses));

            // Recovery path proof: 2 stubbed lookups + 1 real re-query = 3
            assertEquals(3, lookupCalls.get(),
                    "Loser must have exercised the recovery re-query (3rd lookup call)");
            assertEquals(1, verificationRepository.count(),
                    "Exactly one record must be persisted");
        } finally {
            reset(avTxSpy);
        }
    }

    // ── Run-less submissions: COALESCE sentinel collision ──────

    @Test
    void runLessDuplicateSubmissionsCollideOnSentinel() throws Exception {
        String externalId = "av-" + UUID.randomUUID();

        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "VERIFIED", "KEYLESS", null,
                        "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated());

        MvcResult second = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(externalId, D1, "VERIFIED", "KEYLESS", null,
                        "2026-11-05T10:05:00Z")))
            .andExpect(status().isOk())
            .andReturn();

        assertEquals(1, verificationRepository.count(),
                "Run-less duplicate with the same ID must not bypass idempotency");
        assertNotNull(second.getResponse().getContentAsString());
    }

    // ── Digest validation preserved ──────────────────────────────

    @Test
    void digestValidationStillEnforced() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("av-" + UUID.randomUUID(),
                        D1.substring(0, 63), "VERIFIED", "KEYLESS", runId,
                        "2026-11-05T10:01:00Z")))
            .andExpect(status().isBadRequest());
    }

    // ── KEY and KEYLESS behavior preserved ───────────────────────

    @Test
    void keyModeVerificationSucceeds() throws Exception {
        mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("av-" + UUID.randomUUID(), D1, "VERIFIED", "KEY",
                        runId, "2026-11-05T10:01:00Z")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.verificationMode").value("KEY"))
            .andExpect(jsonPath("$.verificationStatus").value("VERIFIED"));
    }

    // ── Helpers ───────────────────────────────────────────────

    private void submitConcurrently(String p1, String p2, int[] statuses,
                                     String[] bodies, Throwable[] errors) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done  = new CountDownLatch(2);
        new Thread(() -> submit(p1, start, done, statuses, bodies, errors, 0)).start();
        new Thread(() -> submit(p2, start, done, statuses, bodies, errors, 1)).start();
        start.countDown();
        if (!done.await(60, TimeUnit.SECONDS)) {
            fail("Both submissions did not complete within 60 s");
        }
    }

    private void submit(String payload, CountDownLatch start, CountDownLatch done,
                        int[] statuses, String[] bodies, Throwable[] errors, int slot) {
        try {
            if (!start.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Start barrier not reached for slot " + slot);
            }
            MvcResult r = mockMvc.perform(post("/api/v1/integrations/artifact-verifications")
                    .header(INGESTION_HEADER, INGESTION_KEY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
                .andReturn();
            statuses[slot] = r.getResponse().getStatus();
            if (bodies != null) bodies[slot] = r.getResponse().getContentAsString();
        } catch (Throwable t) {
            errors[slot] = t;
            statuses[slot] = -1;
        } finally {
            done.countDown();
        }
    }

    private static void awaitOrFail(CountDownLatch latch, String who) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Barrier '" + who + "' not reached in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted at barrier '" + who + "'", e);
        }
    }

    private static void assertNoErrors(Throwable[] errors) {
        for (int i = 0; i < errors.length; i++) {
            if (errors[i] != null) {
                fail("Worker thread " + i + " failed: " + errors[i].getMessage(), errors[i]);
            }
        }
    }

    private String recordId(MvcResult result) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = objectMapper.readValue(
                result.getResponse().getContentAsString(), Map.class);
        return String.valueOf(map.get("id"));
    }

    private String payload(String externalId, String digestInReference,
                            String status, String mode, String pipelineRunId,
                            String reportedAt) {
        String runJson = pipelineRunId != null
                ? "\"pipelineRunId\":\"%s\",".formatted(pipelineRunId)
                : "";
        String keyJson = "KEY".equals(mode)
                ? "\"publicKeyFingerprint\":\"" + D1 + "\","
                : "\"oidcIssuer\":\"https://token.actions.githubusercontent.com\",";
        return """
            {
              "applicationKey": "%s",
              "externalVerificationId": "%s",
              %s
              "artifactReference": "docker.io/example/app@sha256:%s",
              "verificationMode": "%s",
              "verificationStatus": "%s",
              "signerIdentity": "https://github.com/actions/runner",
              %s
              "cosignVersion": "v2.2.4",
              "verifiedAt": "2026-11-05T10:00:00Z",
              "reportedAt": "%s"
            }
            """.formatted(APP_KEY, externalId, runJson, digestInReference,
                    mode, status, keyJson, reportedAt);
    }

    private String ingestPipelineRunWithDigest(String digest) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/integrations/pipeline-runs")
                .header(INGESTION_HEADER, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "applicationKey": "%s",
                      "provider": "GITHUB_ACTIONS",
                      "externalRunId": "av-idem-run-%s",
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
        return map.get("id").toString();
    }
}
