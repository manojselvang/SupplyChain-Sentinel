package com.supplychainsentinel.service;

import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the exact-constraint classification used by the V12
 * duplicate-recovery path in SecurityFindingService.ingestScan.
 *
 * Recovery must trigger ONLY when the PostgreSQL driver's structured server
 * error names the idempotency constraint (uq_security_scan_external_id).
 * Unrelated constraint names, absent constraint names, and generic
 * "duplicate key"/"unique constraint" message text must all be rejected.
 */
class IdempotencyConflictDetectionTest {

    private static final String IDEMPOTENCY = "uq_security_scan_external_id";

    /** Builds a real PSQLException carrying a mocked structured server error. */
    private static PSQLException psqlWithConstraint(String constraint, String messageText) {
        ServerErrorMessage serverError = mock(ServerErrorMessage.class);
        when(serverError.getConstraint()).thenReturn(constraint);
        when(serverError.getMessage()).thenReturn(messageText);
        return new PSQLException(serverError);
    }

    @Test
    void exactIdempotencyConstraintTriggersRecovery() {
        DataIntegrityViolationException e = new DataIntegrityViolationException(
                "could not execute statement",
                psqlWithConstraint(IDEMPOTENCY,
                        "duplicate key value violates unique constraint \"uq_security_scan_external_id\""));
        assertTrue(SecurityFindingService.isIdempotencyConflict(e),
                "Exact idempotency constraint name must trigger recovery");
    }

    @Test
    void psqlExceptionFoundThroughNestedCauseChain() {
        // Mirrors the real chain: DIVE -> Hibernate ConstraintViolationException -> PSQLException
        PSQLException psql = psqlWithConstraint(IDEMPOTENCY, "duplicate key");
        RuntimeException hibernateStyle = new RuntimeException(
                "could not execute statement", psql);
        DataIntegrityViolationException e = new DataIntegrityViolationException(
                "constraint violation", hibernateStyle);
        assertTrue(SecurityFindingService.isIdempotencyConflict(e),
                "The PSQLException must be found through the full cause chain");
    }

    @Test
    void unrelatedUniqueConstraintIsRejected() {
        // e.g. the applications.application_key or junction uq_scan_finding constraint
        DataIntegrityViolationException e = new DataIntegrityViolationException(
                "could not execute statement",
                psqlWithConstraint("applications_application_key_key",
                        "duplicate key value violates unique constraint \"applications_application_key_key\""));
        assertFalse(SecurityFindingService.isIdempotencyConflict(e),
                "A different unique constraint must NOT be treated as an idempotency collision");
    }

    @Test
    void genericMessageTextWithoutStructuredConstraintIsRejected() {
        // The message text names the idempotency constraint, but the driver's
        // structured field carries no constraint name: no guessing allowed.
        DataIntegrityViolationException e = new DataIntegrityViolationException(
                "could not execute statement",
                psqlWithConstraint(null,
                        "duplicate key value violates unique constraint \"uq_security_scan_external_id\""));
        assertFalse(SecurityFindingService.isIdempotencyConflict(e),
                "Constraint name unavailable must mean: not an idempotency conflict, even if the text mentions it");
    }

    @Test
    void nonPostgreSqlCauseIsRejected() {
        // Message text mimics a duplicate key error but there is no PSQLException
        DataIntegrityViolationException e = new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uq_security_scan_external_id\"",
                new RuntimeException("duplicate key value violates unique constraint"));
        assertFalse(SecurityFindingService.isIdempotencyConflict(e),
                "Without a PostgreSQL server error, classification must fail closed");
    }

    @Test
    void nullServerErrorMessageIsRejected() {
        PSQLException psql = new PSQLException("connection issue", null);
        DataIntegrityViolationException e = new DataIntegrityViolationException("wrap", psql);
        assertFalse(SecurityFindingService.isIdempotencyConflict(e),
                "PSQLException without a server error must not trigger recovery");
    }
}
