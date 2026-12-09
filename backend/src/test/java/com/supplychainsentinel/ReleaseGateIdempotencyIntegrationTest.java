package com.supplychainsentinel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.supplychainsentinel.entity.*;
import com.supplychainsentinel.repository.*;
import com.supplychainsentinel.service.ReleaseGateTransactionService;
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

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for V14 release gate idempotency.
 *
 * <p>NOT @Transactional: the gate orchestrator commits its own transactions,
 * and concurrency tests submit from extra threads that must see committed data.
 * Each test cleans the database before and after via TestDatabaseCleaner.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReleaseGateIdempotencyIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private javax.sql.DataSource dataSource;
    @Autowired private ApplicationRepository applicationRepository;
    @Autowired private PipelineRunRepository pipelineRunRepository;
    @Autowired private SecurityScanRepository scanRepository;
    @Autowired private SbomDocumentRepository sbomRepository;
    @Autowired private ArtifactVerificationRepository verificationRepository;
    @Autowired private ReleaseAssessmentRepository assessmentRepository;

    /**
     * Spy on the real transactional service so tests can deterministically
     * coordinate the idempotency lookup and the insert without any
     * production synchronization mechanism. The spy delegates to the real
     * bean (callRealMethod) unless a test stubs a specific interaction.
     */
    @MockitoSpyBean
    ReleaseGateTransactionService gateTxSpy;

    private static final String INGESTION_KEY  = "test-ingestion-key-for-ci-pipeline-integration";
    private static final String INGESTION_HDR  = "X-CI-INGESTION-KEY";
    private static final String APP_KEY        = "gate-idem-app";
    private static final String APP_KEY_2      = "gate-idem-app-2";
    private static final String DIGEST         =
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2";
    private static final String DIGEST_2       =
            "b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3";

    private String runId;   // internal pipeline run UUID for APP_KEY
    private String run2Id;  // internal pipeline run UUID for APP_KEY_2

    @BeforeEach
    void setUp() throws Exception {
        cleanDatabase();
        seedApp(APP_KEY, "Gate Idempotency App 1");
        seedApp(APP_KEY_2, "Gate Idempotency App 2");
        runId  = ingestRun(APP_KEY,  DIGEST);
        run2Id = ingestRun(APP_KEY_2, DIGEST);
    }

    @AfterEach
    void tearDown() { cleanDatabase(); }

    // ── 1. First evaluation → 201 ─────────────────────────────

    @Test
    void firstEvaluationReturns201() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.assessmentId").isNotEmpty())
            .andExpect(jsonPath("$.decision").value("PASS"));

        assertEquals(1, assessmentRepository.count());
    }

    // ── 2. Identical retry → 200 and same assessment UUID ─────

    @Test
    void identicalRetryReturns200WithSameAssessmentId() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isCreated())
            .andReturn();

        MvcResult second = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isOk())
            .andReturn();

        String id1 = responseId(first);
        String id2 = responseId(second);
        assertEquals(id1, id2, "Identical retry must return the same assessmentId");
        assertEquals(1, assessmentRepository.count(), "No duplicate assessment must be created");
    }

    // ── 3. Identical retry does not change evidence snapshot ──

    @Test
    void identicalRetryDoesNotAlterOriginalSnapshot() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isCreated())
            .andReturn();
        String firstId = responseId(first);

        // Full snapshot of the persisted record before the retry
        var before = assessmentRepository.findById(UUID.fromString(firstId)).orElseThrow();

        // Retry with identical evidence
        mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isOk());

        // Full comparison: nothing may change
        var after = assessmentRepository.findById(UUID.fromString(firstId)).orElseThrow();
        assertAssessmentUnchanged(before, after);
    }

    // ── 4. Same ID with changed evidence → 409 ───────────────

    @Test
    void sameEvalIdChangedEvidenceReturns409() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-" + UUID.randomUUID();

        // First evaluation with full evidence
        mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isCreated());

        // Add a CRITICAL finding to change the evidence
        seedCriticalFinding(APP_KEY);

        // Same evalId, different evidence → 409
        mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isConflict());

        assertEquals(1, assessmentRepository.count(), "Conflicting retry must not create a second assessment");
    }

    // ── 5. Conflict does not mutate the original assessment ───

    @Test
    void conflictingRetryDoesNotMutateOriginalAssessment() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isCreated())
            .andReturn();
        String firstId = responseId(first);

        // Snapshot the persisted record before the conflict
        var before = assessmentRepository.findById(UUID.fromString(firstId)).orElseThrow();

        // Change evidence after the first evaluation
        seedCriticalFinding(APP_KEY);

        // 409 — the original must remain completely unchanged
        mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId)))
            .andExpect(status().isConflict());

        var after = assessmentRepository.findById(UUID.fromString(firstId)).orElseThrow();
        assertAssessmentUnchanged(before, after);
    }

    // ── 6. New evalId after evidence change → new assessment ──

    @Test
    void newEvalIdAfterEvidenceChangeCreatesSecondAssessment() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId1 = "gate-" + UUID.randomUUID();
        String evalId2 = "gate-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId1)))
            .andExpect(status().isCreated())
            .andReturn();

        seedCriticalFinding(APP_KEY);

        MvcResult second = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId2)))
            .andExpect(status().isCreated())
            .andReturn();

        assertNotEquals(responseId(first), responseId(second),
                "Different evalIds must produce separate assessments");
        assertEquals(2, assessmentRepository.count(),
                "Changed evidence with a new evalId must create a second assessment");
    }

    // ── 7. Different evalIds for same run → independent assessments

    @Test
    void differentEvalIdsForSameRunAreIndependent() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);

        MvcResult r1 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, "gate-A-" + UUID.randomUUID())))
            .andExpect(status().isCreated()).andReturn();

        MvcResult r2 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, "gate-B-" + UUID.randomUUID())))
            .andExpect(status().isCreated()).andReturn();

        assertNotEquals(responseId(r1), responseId(r2));
        assertEquals(2, assessmentRepository.count());
    }

    // ── 8. Same evalId across different apps is independent ───

    @Test
    void sameEvalIdAcrossDifferentAppsIsIndependent() throws Exception {
        seedPassEvidence(APP_KEY,   runId,  DIGEST);
        seedPassEvidence(APP_KEY_2, run2Id, DIGEST);
        String evalId = "shared-eval-" + UUID.randomUUID();

        MvcResult r1 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY,   runId,  evalId)))
            .andExpect(status().isCreated()).andReturn();

        MvcResult r2 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY_2, run2Id, evalId)))
            .andExpect(status().isCreated()).andReturn();

        assertNotEquals(responseId(r1), responseId(r2),
                "Same evalId for different apps must produce independent assessments");
        assertEquals(2, assessmentRepository.count());
    }

    // ── 9. Concurrent identical → one assessment ──────────────

    @Test
    void concurrentIdenticalSubmissionsProduceOneAssessment() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-conc-" + UUID.randomUUID();
        String payload = gateBody(APP_KEY, runId, evalId);

        // Both threads must pass the idempotency lookup before either
        // inserts. Lookup calls 1 and 2 (one per request) return empty;
        // call 3+ (the recovery re-query) delegates to the real method.
        CountDownLatch bothPassedLookup = new CountDownLatch(2);
        AtomicInteger lookupCalls = new AtomicInteger(0);
        doAnswer(invocation -> {
            int n = lookupCalls.incrementAndGet();
            bothPassedLookup.countDown();
            if (n <= 2) {
                return Optional.<com.supplychainsentinel.entity.ReleaseAssessment>empty();
            }
            return invocation.callRealMethod();
        }).when(gateTxSpy).findExisting(any(), any(), any());

        // createAssessment waits until BOTH threads have passed the lookup,
        // so the two inserts are genuinely overlapping — the await result
        // is asserted, never silently ignored
        doAnswer(invocation -> {
            awaitOrThrow(bothPassedLookup, "identical-create-barrier");
            return invocation.callRealMethod();
        }).when(gateTxSpy).createAssessment(any(), any(), any());

        try {
            int[] statuses = new int[2];
            String[] bodies = new String[2];
            Throwable[] errors = new Throwable[2];
            submitConcurrently(payload, payload, statuses, bodies, errors);
            assertNoWorkerErrors(errors);

            long count201 = Arrays.stream(statuses).filter(s -> s == 201).count();
            long count200 = Arrays.stream(statuses).filter(s -> s == 200).count();
            assertEquals(1, count201, "Exactly one 201 expected, got " + Arrays.toString(statuses));
            assertEquals(1, count200, "Exactly one 200 expected, got " + Arrays.toString(statuses));

            // Proof of the unique-index recovery path: both requests created
            // (2), the loser re-queried after the violation (3rd lookup)
            assertEquals(3, lookupCalls.get(),
                    "Recovery path must have run: 2 pre-checks + exactly 1 post-violation re-query");

            String id0 = objectMapper.readValue(bodies[0], Map.class).get("assessmentId").toString();
            String id1 = objectMapper.readValue(bodies[1], Map.class).get("assessmentId").toString();
            assertEquals(id0, id1, "Both responses must reference the same assessmentId");
            assertEquals(1, assessmentRepository.count(),
                    "Exactly one assessment must be persisted");
        } finally {
            reset(gateTxSpy);
        }
    }

    // ── 10. Concurrent conflicting → one assessment + 409 ─────

    @Test
    void concurrentConflictingSubmissionsProduceOneAssessmentAnd409() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId = "gate-conf-" + UUID.randomUUID();
        String payload = gateBody(APP_KEY, runId, evalId);

        // Same identity, but the second thread evaluates against CHANGED
        // evidence (a CRITICAL finding inserted after the first insert), so
        // its fingerprint differs from the winner's.
        CountDownLatch firstInsertDone = new CountDownLatch(1);
        CountDownLatch bothPassedLookup = new CountDownLatch(2);

        AtomicInteger lookupCalls = new AtomicInteger(0);
        doAnswer(invocation -> {
            int n = lookupCalls.incrementAndGet();
            bothPassedLookup.countDown();
            // Both threads must see "not found" so both proceed to create
            if (n <= 2) {
                return Optional.<com.supplychainsentinel.entity.ReleaseAssessment>empty();
            }
            return invocation.callRealMethod();
        }).when(gateTxSpy).findExisting(any(), any(), any());

        AtomicInteger createCalls = new AtomicInteger(0);
        doAnswer(invocation -> {
            int n = createCalls.incrementAndGet();
            if (n == 1) {
                // Winner: WAIT until BOTH requests have passed the initial
                // idempotency lookup before inserting — neither request may
                // proceed to creation ahead of the other's pre-check.
                awaitOrThrow(bothPassedLookup, "winner");
                Object result = invocation.callRealMethod();
                firstInsertDone.countDown();
                return result;
            }
            // Loser: wait for the winner's insert to commit, then mutate the
            // evidence with a CRITICAL finding committed on a RAW auto-commit
            // JDBC connection. A plain JdbcTemplate would join this thread's
            // active transaction (the TX interceptor wraps the spy), and
            // the insert would be rolled back with the loser's failed
            // insert — the conflict would silently vanish.
            awaitOrThrow(bothPassedLookup, "loser-pre-insert");
            awaitOrThrow(firstInsertDone, "loser-after-winner-insert");
            insertCriticalFindingOnDedicatedConnection();
            return invocation.callRealMethod();
        }).when(gateTxSpy).createAssessment(any(), any(), any());

        try {
            int[] statuses = new int[2];
            String[] bodies = new String[2];
            Throwable[] errors = new Throwable[2];
            submitConcurrently(payload, payload, statuses, bodies, errors);
            assertNoWorkerErrors(errors);

            long count201 = Arrays.stream(statuses).filter(s -> s == 201).count();
            long count409 = Arrays.stream(statuses).filter(s -> s == 409).count();
            assertEquals(1, count201, "Exactly one 201 expected, got " + Arrays.toString(statuses));
            assertEquals(1, count409, "Exactly one 409 expected, got " + Arrays.toString(statuses));

            // Proof of the unique-index recovery path:
            //  - createCalls == 2: BOTH requests attempted the insert (both
            //    passed the pre-check; neither was turned away early)
            //  - lookupCalls == 3: two stubbed pre-checks + exactly ONE real
            //    re-query — the loser's post-DIVE recovery lookup
            //  - one persisted row: the loser's insert tripped
            //    uq_release_assessment_evaluation_id and was rolled back
            assertEquals(2, createCalls.get(),
                    "Both requests must have attempted assessment creation");
            assertEquals(3, lookupCalls.get(),
                    "Recovery path must have run: 2 pre-checks + exactly 1 post-violation re-query");
            assertEquals(1, assessmentRepository.count(),
                    "Exactly one assessment must be persisted");

            // The winner's record must be intact and reflect the pre-conflict evidence
            var winner = assessmentRepository.findAll().get(0);
            assertEquals("PASS", winner.getDecision(),
                    "Winner's decision must be the pre-conflict PASS");
            assertNotNull(winner.getEvidenceFingerprint());
            assertTrue(winner.getEvidenceSnapshot().contains("\"activeFindingsCount\":0")
                            || winner.getEvidenceSnapshot().contains("\"activeFindingsCount\": 0"),
                    "Winner's snapshot must show the pre-conflict finding count: "
                            + winner.getEvidenceSnapshot());
        } finally {
            reset(gateTxSpy);
        }
    }

    // ── 11. SBOM selection is deterministic ───────────────────

    @Test
    void sbomSelectionIsDeterministicWithMultipleDocuments() throws Exception {
        // Insert two SBOMs with different component counts and ingestion
        // timestamps; the later-ingested one (count 20) must be selected
        String earlierHash = fixed64("e1");
        String laterHash   = fixed64("e2");
        var earlier = seedSbomWithCount(APP_KEY, runId, DIGEST, earlierHash, 10, Instant.now().minusSeconds(120));
        var later   = seedSbomWithCount(APP_KEY, runId, DIGEST, laterHash,   20, Instant.now());
        seedScan(APP_KEY, runId, DIGEST);
        seedVerification(APP_KEY, DIGEST);
        updateRunDigest(runId, DIGEST);

        String evalId1 = "gate-sbom1-" + UUID.randomUUID();
        String evalId2 = "gate-sbom2-" + UUID.randomUUID();

        MvcResult r1 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId1)))
            .andExpect(status().isCreated()).andReturn();

        // Second independent evaluation of unchanged evidence — same fingerprint
        MvcResult r2 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId2)))
            .andExpect(status().isCreated()).andReturn();

        var a1 = assessmentRepository.findById(UUID.fromString(responseId(r1))).orElseThrow();
        var a2 = assessmentRepository.findById(UUID.fromString(responseId(r2))).orElseThrow();
        assertEquals(a1.getEvidenceFingerprint(), a2.getEvidenceFingerprint(),
                "SBOM selection must be deterministic — both evaluations must produce the same fingerprint");

        // Snapshot must record the SELECTED (later) document's identity and count
        Map<String, Object> snapshot = objectMapper.readValue(a1.getEvidenceSnapshot(), Map.class);
        assertEquals(later.getId().toString(), snapshot.get("sbomSelectedDocumentId"),
                "The later-ingested document must be selected");
        assertEquals(laterHash, snapshot.get("sbomSelectedDocumentSha256"),
                "The selected document's SHA-256 must be recorded");
        assertEquals(20, ((Number) snapshot.get("sbomComponentCount")).intValue(),
                "The selected document's component count (20) must be authoritative");
        assertEquals(2, ((Number) snapshot.get("sbomDocumentCount")).intValue(),
                "Both matching documents must be counted");
        List<?> hashes = (List<?>) snapshot.get("sbomDocumentHashes");
        assertEquals(List.of(earlierHash, laterHash).stream().sorted().toList(),
                hashes,
                "All matching document hashes must be present, sorted");
    }

    // ── 12. Findings ordering does not change fingerprint ─────

    @Test
    void findingsOrderingDoesNotChangeFingerprint() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        // Seed two findings with different severities; JPA returns them in heap order
        seedFinding(APP_KEY, "HIGH",   "OPEN");
        seedFinding(APP_KEY, "MEDIUM", "OPEN");

        String evalId1 = "gate-ord1-" + UUID.randomUUID();
        String evalId2 = "gate-ord2-" + UUID.randomUUID();

        MvcResult r1 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId1)))
            .andExpect(status().isCreated()).andReturn();

        MvcResult r2 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId2)))
            .andExpect(status().isCreated()).andReturn();

        var a1 = assessmentRepository.findById(UUID.fromString(responseId(r1))).orElseThrow();
        var a2 = assessmentRepository.findById(UUID.fromString(responseId(r2))).orElseThrow();
        assertEquals(a1.getEvidenceFingerprint(), a2.getEvidenceFingerprint(),
                "Independent evaluations of the same evidence must produce identical fingerprints");
    }

    // ── 13. Changed artifactDigest changes fingerprint ────────

    @Test
    void changedArtifactDigestChangesFingerprint() throws Exception {
        seedPassEvidence(APP_KEY, runId, DIGEST);
        String evalId1 = "gate-dig1-" + UUID.randomUUID();

        MvcResult r1 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId1)))
            .andExpect(status().isCreated()).andReturn();

        // Update the pipeline run's artifactDigest
        updateRunDigest(runId, DIGEST_2);
        seedPassEvidence(APP_KEY, runId, DIGEST_2);

        String evalId2 = "gate-dig2-" + UUID.randomUUID();
        MvcResult r2 = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(gateBody(APP_KEY, runId, evalId2)))
            .andExpect(status().isCreated()).andReturn();

        var a1 = assessmentRepository.findById(UUID.fromString(responseId(r1))).orElseThrow();
        var a2 = assessmentRepository.findById(UUID.fromString(responseId(r2))).orElseThrow();
        assertNotEquals(a1.getEvidenceFingerprint(), a2.getEvidenceFingerprint(),
                "A changed artifactDigest must produce a different fingerprint");
    }

    // ── 14. Historical NULL assessments remain readable ───────

    @Test
    void historicalAssessmentWithNullEvalIdIsReadable() throws Exception {
        // Insert a historical assessment directly (no evalId, as pre-V14)
        var app = applicationRepository.findByApplicationKey(APP_KEY).orElseThrow();
        var run = pipelineRunRepository.findById(UUID.fromString(runId)).orElseThrow();
        ReleaseAssessment hist = new ReleaseAssessment();
        hist.setApplication(app);
        hist.setPipelineRun(run);
        hist.setArtifactDigest(DIGEST);
        hist.setRiskScore(0);
        hist.setDecision("PASS");
        hist.setPolicyVersion("SCS-RELEASE-POLICY-V1");
        hist.setAssessmentStatus("PENDING_APPROVAL");
        hist.setRequestedBy("old-ci");
        hist.setAssessedAt(Instant.now());
        hist.setHardBlockReasons("[]");
        hist.setScoreBreakdown("{}");
        hist.setEvidenceSnapshot("{}");
        // externalEvaluationId and evidenceFingerprint remain null
        assessmentRepository.saveAndFlush(hist);

        // Obtain a JWT for the read endpoint
        String token = createAdminAndGetToken();

        mockMvc.perform(get("/api/v1/release-assessments/" + hist.getId())
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(hist.getId().toString()));
    }

    private void seedApp(String key, String name) {
        if (applicationRepository.findByApplicationKey(key).isEmpty()) {
            InventoryApplication app = new InventoryApplication();
            app.setApplicationKey(key);
            app.setName(name);
            app.setCriticality("HIGH");
            app.setLifecycleStatus("ACTIVE");
            app.setDataClassification("INTERNAL");
            app.setHostingEnvironment("AWS");
            applicationRepository.saveAndFlush(app);
        }
    }

    private String ingestRun(String appKey, String digest) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/integrations/pipeline-runs")
                .header(INGESTION_HDR, INGESTION_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"applicationKey":"%s","provider":"GITHUB_ACTIONS","externalRunId":"run-%s",
                     "workflowName":"CI","repositoryUrl":"https://github.com/test/repo",
                     "branchName":"main","commitSha":"abc","status":"SUCCESS",
                     "startedAt":"2026-11-05T10:00:00Z","completedAt":"2026-11-05T10:05:00Z",
                     "artifactDigest":"%s"}
                    """.formatted(appKey, UUID.randomUUID(), digest)))
            .andReturn();
        @SuppressWarnings("unchecked")
        Map<String, Object> m = objectMapper.readValue(r.getResponse().getContentAsString(), Map.class);
        return m.get("id").toString();
    }

    private void seedPassEvidence(String appKey, String runId, String digest) {
        seedScan(appKey, runId, digest);
        seedSbom(appKey, runId, digest);
        seedVerification(appKey, digest);
        updateRunDigest(runId, digest);
    }

    private void seedScan(String appKey, String runId, String digest) {
        var app = applicationRepository.findByApplicationKey(appKey).orElseThrow();
        var run = pipelineRunRepository.findById(UUID.fromString(runId)).orElseThrow();
        SecurityScan scan = new SecurityScan();
        scan.setApplication(app);
        scan.setPipelineRun(run);
        scan.setScanner("trivy");
        scan.setReportFormat("TRIVY_JSON");
        scan.setArtifactDigest(digest);
        scan.setScanStatus("SUCCEEDED");
        scan.setScanTimestamp(Instant.now());
        scanRepository.saveAndFlush(scan);
    }

    private void seedSbom(String appKey, String runId, String digest) {
        seedSbomWithCount(appKey, runId, digest,
                "sha-" + UUID.randomUUID().toString().replace("-", "").substring(0, 32),
                10, Instant.now());
    }

    private SbomDocument seedSbomWithCount(String appKey, String runId, String digest,
                                    String docHash, int componentCount, Instant ingestedAt) {
        var app = applicationRepository.findByApplicationKey(appKey).orElseThrow();
        var run = pipelineRunRepository.findById(UUID.fromString(runId)).orElseThrow();
        SbomDocument sbom = new SbomDocument();
        sbom.setApplication(app);
        sbom.setPipelineRun(run);
        sbom.setArtifactDigest(digest);
        sbom.setFormat("CYCLONEDX_JSON");
        sbom.setSpecVersion("1.7");
        sbom.setDocumentSha256(docHash);
        sbom.setComponentCount(componentCount);
        sbom.setIngestedAt(ingestedAt);
        return sbomRepository.saveAndFlush(sbom);
    }

    /** Builds a deterministic 64-char hex string from a short seed. */
    private static String fixed64(String seed) {
        StringBuilder sb = new StringBuilder(seed);
        while (sb.length() < 64) {
            sb.append('0');
        }
        return sb.substring(0, 64);
    }

    private void seedVerification(String appKey, String digest) {
        var app = applicationRepository.findByApplicationKey(appKey).orElseThrow();
        ArtifactVerification av = new ArtifactVerification();
        av.setApplication(app);
        av.setArtifactReference("docker.io/test/app@sha256:" + digest);
        av.setArtifactDigest(digest);
        av.setVerificationTool("COSIGN");
        av.setVerificationMode("KEYLESS");
        av.setVerificationStatus("VERIFIED");
        av.setSignerIdentity("https://github.com/test");
        av.setOidcIssuer("https://token.actions.githubusercontent.com");
        av.setReportedAt(Instant.now());
        verificationRepository.saveAndFlush(av);
    }

    private void seedCriticalFinding(String appKey) {
        seedFinding(appKey, "CRITICAL", "OPEN");
    }

    private void seedFinding(String appKey, String severity, String status) {
        var app = applicationRepository.findByApplicationKey(appKey).orElseThrow();
        SecurityFinding f = new SecurityFinding();
        f.setApplication(app);
        f.setFingerprint("fp-" + UUID.randomUUID());
        f.setScanner("trivy");
        f.setTitle("Finding " + severity);
        f.setSeverity(severity);
        f.setStatus(status);
        f.setFirstSeen(Instant.now());
        f.setLastSeen(Instant.now());
        // Repository saved through JPA directly (test-only path)
        applicationRepository.flush(); // ensure app is committed
        jdbcTemplate.update(
            "INSERT INTO security_findings "
            + "(id,application_id,fingerprint,scanner,title,severity,status,first_seen,last_seen) "
            + "VALUES (gen_random_uuid(),?,?,?,?,?,?,now(),now())",
            app.getId(), f.getFingerprint(), f.getScanner(),
            f.getTitle(), f.getSeverity(), f.getStatus());
    }

    private void updateRunDigest(String runId, String digest) {
        jdbcTemplate.update("UPDATE pipeline_runs SET artifact_digest=? WHERE id=?::uuid",
                digest, runId);
    }

    private String gateBody(String appKey, String runId, String evalId) {
        return """
            {"applicationKey":"%s","pipelineRunId":"%s","externalEvaluationId":"%s"}
            """.formatted(appKey, runId, evalId).trim();
    }

    private String responseId(MvcResult result) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = objectMapper.readValue(result.getResponse().getContentAsString(), Map.class);
        return m.get("assessmentId").toString();
    }

    /**
     * Submits two gate-evaluation requests concurrently. Both worker threads
     * await {@code startLatch}, issue their POST, and record status + body.
     * Worker-thread exceptions are captured and re-thrown on the test thread
     * by {@link #assertNoWorkerErrors} so a swallowed failure cannot masquerade
     * as a default status.
     */
    private void submitConcurrently(String p1, String p2, int[] statuses,
                                     String[] bodies, Throwable[] errors) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done  = new CountDownLatch(2);
        Thread t1 = new Thread(() -> runSubmission(p1, start, done, statuses, bodies, 0, errors));
        Thread t2 = new Thread(() -> runSubmission(p2, start, done, statuses, bodies, 1, errors));
        t1.start();
        t2.start();
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "Both submissions must complete");
    }

    private void runSubmission(String payload, CountDownLatch start,
                               CountDownLatch done, int[] statuses, String[] bodies,
                               int slot, Throwable[] errors) {
        try {
            if (!start.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Start barrier not reached for slot " + slot);
            }
            MvcResult r = mockMvc.perform(post("/api/v1/integrations/release-gates/evaluate")
                    .header(INGESTION_HDR, INGESTION_KEY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
                .andReturn();
            statuses[slot] = r.getResponse().getStatus();
            bodies[slot] = r.getResponse().getContentAsString();
        } catch (Throwable t) {
            errors[slot] = t;   // captured, asserted by the test thread
            statuses[slot] = -1;
        } finally {
            done.countDown();
        }
    }

    /**
     * Inserts a CRITICAL finding on a dedicated raw JDBC connection with
     * auto-commit, fully independent of any Spring-managed transaction.
     * Used by the concurrent-conflict test to mutate the evidence between
     * the winner's and the loser's evaluations: the TX interceptor wraps
     * the spy, so a JdbcTemplate insert inside the spy's Answer would join
     * the loser's transaction and be rolled back with it.
     */
    private void insertCriticalFindingOnDedicatedConnection() throws Exception {
        // Obtain a raw connection from the Spring-configured DataSource so it
        // targets the same database as the integration test, but is fully
        // independent of any Spring-managed transaction (auto-commit explicit).
        // DriverManager with environment-variable coordinates is NOT used:
        // the DataSource already carries the correct JDBC URL, credentials,
        // and driver class. The finding commits even when the loser's TX rolls
        // back — that is the entire purpose of this helper.
        try (java.sql.Connection c = dataSource.getConnection()) {
            c.setAutoCommit(true);
            try (java.sql.PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO security_findings " +
                    "(id,application_id,fingerprint,scanner,title,severity,status,first_seen,last_seen) " +
                    "VALUES (gen_random_uuid(), " +
                    "(SELECT id FROM applications WHERE application_key=?), " +
                    "?,'trivy','Concurrent conflict finding','CRITICAL','OPEN',now(),now())")) {
                ps.setString(1, APP_KEY);
                ps.setString(2, "conflict-fp-" + UUID.randomUUID());
                ps.executeUpdate();
            }
        }
    }

    /** Fails the test if any worker thread captured a throwable. */
    private void assertNoWorkerErrors(Throwable[] errors) {
        for (int i = 0; i < errors.length; i++) {
            if (errors[i] != null) {
                fail("Worker thread " + i + " failed: " + errors[i].getMessage(), errors[i]);
            }
        }
    }

    /**
     * Awaits the latch and THROWS (surfaced as a worker error / test failure)
     * if it does not complete in time — the boolean from await() is never
     * silently ignored.
     */
    private static void awaitOrThrow(CountDownLatch latch, String who) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Synchronization barrier not reached in time: " + who);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting: " + who, e);
        }
    }

    /**
     * Asserts that a persisted assessment is byte-for-byte identical across
     * every field that matters: ID, decision, risk score, assessment status,
     * evidence snapshot, score breakdown, evidence fingerprint, and assessedAt.
     */
    private void assertAssessmentUnchanged(
            com.supplychainsentinel.entity.ReleaseAssessment before,
            com.supplychainsentinel.entity.ReleaseAssessment after) {
        assertEquals(before.getId(),                  after.getId(),                  "ID must not change");
        assertEquals(before.getDecision(),            after.getDecision(),            "Decision must not change");
        assertEquals(before.getRiskScore(),           after.getRiskScore(),           "Risk score must not change");
        assertEquals(before.getAssessmentStatus(),    after.getAssessmentStatus(),    "Assessment status must not change");
        assertEquals(before.getEvidenceSnapshot(),     after.getEvidenceSnapshot(),     "Evidence snapshot must not change");
        assertEquals(before.getScoreBreakdown(),      after.getScoreBreakdown(),      "Score breakdown must not change");
        assertEquals(before.getEvidenceFingerprint(),  after.getEvidenceFingerprint(), "Evidence fingerprint must not change");
        assertEquals(before.getAssessedAt(),           after.getAssessedAt(),           "AssessedAt must not change");
        assertEquals(before.getHardBlockReasons(),     after.getHardBlockReasons(),     "Hard-block reasons must not change");
    }

    @Autowired private SecurityFindingRepository findingRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private static final String TEST_PASSWORD = "TestPass123!";

    /**
     * Creates an ADMIN user via the Spring-managed JPA/PasswordEncoder path,
     * matching the pattern used by every other authenticated integration test
     * (e.g. ReleaseAssessmentIntegrationTest.createUser L726-737).
     * Never hardcodes a BCrypt hash.
     */
    private String createAdminAndGetToken() throws Exception {
        Role adminRole = roleRepository.findByName("ADMIN").orElseThrow();
        User admin = new User();
        admin.setUsername("gate-admin-" + UUID.randomUUID()); // unique per test
        admin.setEmail(admin.getUsername() + "@test.local");
        admin.setPasswordHash(passwordEncoder.encode(TEST_PASSWORD));
        admin.setDisplayName("Gate Admin");
        admin.setEnabled(true);
        admin.setAccountLocked(false);
        admin.setFailedLoginAttempts(0);
        admin.getRoles().add(adminRole);
        userRepository.saveAndFlush(admin);

        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                        .formatted(admin.getUsername(), TEST_PASSWORD)))
            .andReturn();
        @SuppressWarnings("unchecked")
        Map<String, Object> resp = objectMapper.readValue(
                login.getResponse().getContentAsString(), Map.class);
        return (String) resp.get("accessToken");
    }

    private void cleanDatabase() { TestDatabaseCleaner.clean(jdbcTemplate); }
}
